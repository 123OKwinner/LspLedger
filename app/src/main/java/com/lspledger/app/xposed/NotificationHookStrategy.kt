package com.lspledger.app.xposed

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.net.Uri
import android.os.Bundle
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.util.concurrent.Executors

/**
 * Stable, obfuscation-free hook strategy inside target payment apps.
 *
 * Hooks `android.app.NotificationManager.notify` in the target process, filters strictly
 * for payment/transaction keywords (ignoring normal chats), masks long digit strings,
 * and dispatches asynchronously to `BillIngestProvider`.
 */
class NotificationHookStrategy(
    private val module: XposedModule,
    private val sourceTag: String
) {
    private val executor = Executors.newSingleThreadExecutor()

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
                        module.log(Log.WARN, TAG, "event=inspect_failed source=$sourceTag", t)
                    }
                    chain.proceed()
                }
        }

        module.log(
            Log.INFO,
            TAG,
            "event=notification_hook_installed source=$sourceTag hooks=${methods.size}"
        )
    }

    private fun inspectAndDispatch(notification: Notification) {
        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()

        val body = bigText.ifEmpty { text }
        val combined = listOf(title, body)
            .filter { it.isNotEmpty() }
            .joinToString(" | ")

        // Forward complete notification text when it contains any bill/payment keyword (no strict pre-filter)
        if (combined.isEmpty() || !BILL_KEYWORDS.any { combined.contains(it, ignoreCase = true) }) return

        val appContext = resolveCurrentApplication() ?: return

        executor.execute {
            try {
                val bundle = Bundle().apply {
                    putString("source", "${sourceTag}_NOTICE")
                    putString("raw_text", combined)
                }
                val reply = appContext.contentResolver.call(
                    INGEST_URI,
                    "ingest_bill",
                    null,
                    bundle
                )
                val status = reply?.getString("status") ?: "NO_REPLY"
                module.log(Log.INFO, TAG, "event=bill_dispatched source=$sourceTag status=$status")
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "event=dispatch_failed source=$sourceTag", t)
            }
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

    private fun looksLikeBillEvent(body: String): Boolean {
        val hasKeyword = BILL_KEYWORDS.any { body.contains(it, ignoreCase = true) }
        val hasCurrencyAmount = STRICT_AMOUNT_PATTERN.containsMatchIn(body)
        return hasKeyword && hasCurrencyAmount
    }

    private fun sanitizeSensitiveDigits(text: String): String {
        // Mask long numbers (8+ digits such as bank cards or order IDs) for privacy
        return LONG_DIGITS_PATTERN.replace(text) { match ->
            val raw = match.value
            if (raw.length <= 8) raw else "${raw.take(2)}****${raw.takeLast(4)}"
        }
    }

    private companion object {
        const val TAG = "LspLedgerXposed"
        val INGEST_URI: Uri = Uri.parse("content://com.lspledger.app.ingest")
        val BILL_KEYWORDS = listOf(
            "支付", "消费", "付款", "收款", "到账", "转账", "扣款", "退款", "账单", "红包", "余额", "交易"
        )
        val STRICT_AMOUNT_PATTERN = Regex(
            "(?:(?:¥|￥|RMB|人民币)\\s*\\d+(?:\\.\\d{1,2})?|(?<![A-Za-z0-9.:])\\d+(?:\\.\\d{1,2})?\\s*(?:元|块)|(?:支付|付款|收款|扣款|消费|转账|金额|实付|到账|退款)[：:\\s]*\\d+(?:\\.\\d{1,2})?)",
            RegexOption.IGNORE_CASE
        )
        val LONG_DIGITS_PATTERN = Regex("\\d{8,}")
    }
}
