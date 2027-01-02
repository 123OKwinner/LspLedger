package com.lspledger.app.xposed

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.net.Uri
import android.os.Bundle
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Independent SMS bank-transaction hook strategy inside the system SMS app
 * (`com.android.mms`, Google Messages, Samsung Messages).
 *
 * Completely isolated from WeChat/Alipay processes (zero risk-control surface on WeChat).
 * - Strictly drops OTP codes, ads, and non-transaction notices before waking local AI.
 * - Strips account balance fragments ("余额12345.67元") so the LLM never confuses balance with amount.
 */
class SmsHookStrategy(
    private val module: XposedModule
) {
    private val executor = Executors.newSingleThreadExecutor()
    private val recentSms = ConcurrentHashMap<Int, Long>()

    fun install() {
        val methods = listOfNotNull(
            runCatching {
                NotificationManager::class.java.getDeclaredMethod(
                    "notify",
                    String::class.java,
                    Int::class.javaPrimitiveType,
                    Notification::class.java
                )
            }.getOrNull(),
            runCatching {
                NotificationManager::class.java.getDeclaredMethod(
                    "notify",
                    Int::class.javaPrimitiveType,
                    Notification::class.java
                )
            }.getOrNull()
        )

        methods.forEach { method ->
            method.isAccessible = true
            module.hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                .intercept { chain ->
                    try {
                        val notification = chain.args.lastOrNull() as? Notification
                        if (notification != null) {
                            inspectAndDispatch(notification)
                        }
                    } catch (t: Throwable) {
                        module.log(Log.WARN, TAG, "event=sms_inspect_failed", t)
                    }
                    chain.proceed()
                }
        }
        module.log(Log.INFO, TAG, "event=sms_hook_installed hooks=${methods.size}")
    }

    private fun inspectAndDispatch(notification: Notification) {
        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val body = bigText.ifEmpty { text }.trim()
        if (body.length < 8) return

        // 1. Strict OTP / spam / non-bill rejection
        if (REJECT_KEYWORDS.any { body.contains(it, ignoreCase = true) }) return

        // 2. Must contain at least one bank/transaction cue
        if (!BANK_TX_KEYWORDS.any { body.contains(it, ignoreCase = true) }) return

        // 3. Strip balance fragments ("余额12345.67元" / "可用余额:¥888.00") BEFORE amount detection
        val cleanedBody = BALANCE_PATTERN.replace(body, "").replace(Regex("\\s+"), " ").trim()

        // 4. Must still contain a real transaction amount after stripping balance
        val amountMatch = TX_AMOUNT_PATTERN.find(cleanedBody) ?: return
        val amountNum = amountMatch.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
            ?.replace(",", "")
            ?: return
        val amountDouble = amountNum.toDoubleOrNull() ?: return
        if (amountDouble <= 0.0 || amountDouble > 1_000_000.0) return

        // 5. Deduplicate rapid duplicate notifications for the same SMS
        val now = System.currentTimeMillis()
        val key = cleanedBody.hashCode()
        val prev = recentSms.put(key, now)
        if (prev != null && now - prev < DEDUP_WINDOW_MS) return
        if (recentSms.size > 64) {
            recentSms.entries.removeIf { now - it.value > DEDUP_WINDOW_MS }
        }

        val bankTag = BANK_BRACKET_PATTERN.find(body)?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: title.take(12)

        val maskedBody = LONG_DIGITS_PATTERN.replace(cleanedBody) { m ->
            val v = m.value
            if (v.length <= 6) v else "****${v.takeLast(4)}"
        }

        val amountStr = String.format(java.util.Locale.US, "%.2f", amountDouble)
        val payload = buildString {
            append("[SMS_BANK]")
            if (bankTag.isNotEmpty()) append(" ").append(bankTag)
            append(" | ¥").append(amountStr)
            append(" | ").append(maskedBody)
        }

        val appContext = resolveCurrentApplication() ?: return
        executor.execute {
            BillIngestDispatcher.dispatch(module, appContext, "SMS_BANK", payload, "sms_bill_dispatched")
        }
    }

    private fun resolveCurrentApplication(): Application? {
        return try {
            val activityThread = Class.forName("android.app.ActivityThread")
            val method = activityThread.getDeclaredMethod("currentApplication")
            method.isAccessible = true
            method.invoke(null) as? Application
        } catch (_: Throwable) {
            null
        }
    }

    private companion object {
        const val TAG = "LspLedgerXposed"
        const val DEDUP_WINDOW_MS = 10_000L
        val INGEST_URI: Uri = Uri.parse("content://com.lspledger.app.ingest")

        // Keep reject list strictly to unambiguous OTP / unsubscribe / failed-tx notices
        // (avoid rejecting words like "积分"/"优惠"/"账单" that often appear in real bank SMS footers!)
        val REJECT_KEYWORDS = listOf(
            "验证码", "校验码", "动态码", "确认码", "安全码", "动态密码", "一次性密码",
            "回T退订", "回复TD", "余额不足", "交易失败", "扣款失败"
        )

        val BANK_TX_KEYWORDS = listOf(
            "借记卡", "储蓄卡", "信用卡", "尾号", "账户", "支出", "消费", "扣款", "扣费",
            "刷卡", "转出", "存入", "转入", "入账", "收入", "工资", "代发", "退款",
            "代扣", "快捷支付", "银联", "POS", "ATM", "银行", "付款", "收款", "交易", "支付"
        )

        val BALANCE_PATTERN = Regex(
            "(?:可用|当前|账户|活期|卡内|账面|交易后)?余额[：:\\s]*(?:为)?(?:人民币|RMB|CNY|¥|￥)?\\s*[\\d,]+(?:\\.\\d{1,2})?\\s*元?",
            RegexOption.IGNORE_CASE
        )

        val TX_AMOUNT_PATTERN = Regex(
            "(?:(?:人民币|RMB|CNY|¥|￥|支出|消费|扣款|转出|转入|存入|入账|收入|退款|付款|收款)[：:\\s]*([\\d,]+(?:\\.\\d{1,2})?)|([\\d,]+(?:\\.\\d{1,2})?)\\s*元)",
            RegexOption.IGNORE_CASE
        )

        val BANK_BRACKET_PATTERN = Regex("[【\\[]([^】\\]]{2,12})[】\\]]")
        val LONG_DIGITS_PATTERN = Regex("\\d{8,}")
    }
}
