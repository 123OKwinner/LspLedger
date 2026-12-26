package com.lspledger.app.xposed

import android.app.Application
import android.net.Uri
import android.os.Bundle
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Alipay core payment & message-box hook strategy (inspired by AutoAccounting MessageBoxHooker).
 *
 * Hooks `com.alipay.mobile.rome.longlinkservice.syncmodel.SyncMessage.getData()` to capture
 * Alipay's internal push/sync payloads (payments, transfers, Yu'e Bao, Huabei, refunds)
 * even when Alipay is in the foreground or system notifications are muted.
 */
class AlipaySyncHookStrategy(
    private val module: XposedModule,
    private val classLoader: ClassLoader
) {
    private val executor = Executors.newSingleThreadExecutor()

    fun install(): Boolean {
        val syncMessageClass = runCatching {
            classLoader.loadClass("com.alipay.mobile.rome.longlinkservice.syncmodel.SyncMessage")
        }.getOrNull() ?: return false

        val getDataMethod = runCatching {
            syncMessageClass.getDeclaredMethod("getData")
        }.getOrNull() ?: return false

        getDataMethod.isAccessible = true
        module.hook(getDataMethod)
            .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
            .intercept { chain ->
                val result = chain.proceed()
                try {
                    val data = result as? String
                    if (!data.isNullOrBlank()) {
                        inspectSyncPayload(data)
                    }
                } catch (t: Throwable) {
                    module.log(Log.WARN, TAG, "event=alipay_sync_inspect_error", t)
                }
                result
            }

        module.log(Log.INFO, TAG, "event=alipay_sync_hooked class=${syncMessageClass.name}")
        return true
    }

    private fun inspectSyncPayload(rawJson: String) {
        val array = runCatching { JSONArray(rawJson) }.getOrNull() ?: return
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val plRaw = item.optString("pl")
            val plObj = if (plRaw.startsWith("{")) runCatching { JSONObject(plRaw) }.getOrNull() else item
            if (plObj == null) continue

            val title = plObj.optString("title")
                .ifEmpty { plObj.optString("templateName") }
                .trim()
            val content = plObj.optString("content")
                .ifEmpty { plObj.optString("extraInfo") }
                .trim()
            val homePageTitle = plObj.optString("homePageTitle").trim()

            val combined = listOf(title, homePageTitle, content)
                .filter { it.isNotEmpty() }
                .distinct()
                .joinToString(" | ")

            if (combined.isEmpty()) continue
            val hasKeyword = BILL_KEYWORDS.any { combined.contains(it) }
            val hasAmount = AMOUNT_PATTERN.containsMatchIn(combined)
            if (!hasKeyword || !hasAmount) continue

            dispatchToIngest(sanitizeDigits("支付宝 | $combined"))
        }
    }

    private fun sanitizeDigits(text: String): String {
        return LONG_DIGITS_PATTERN.replace(text) { m ->
            val v = m.value
            if (v.length <= 8) v else "${v.take(2)}****${v.takeLast(4)}"
        }
    }

    private fun dispatchToIngest(rawText: String) {
        val app = resolveCurrentApplication() ?: return
        executor.execute {
            try {
                val bundle = Bundle().apply {
                    putString("source", "ALIPAY")
                    putString("raw_text", rawText)
                }
                val reply = app.contentResolver.call(INGEST_URI, "ingest_bill", null, bundle)
                val status = reply?.getString("status") ?: "NO_REPLY"
                module.log(Log.INFO, TAG, "event=alipay_sync_dispatched status=$status")
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "event=alipay_sync_dispatch_failed", t)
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

    private companion object {
        const val TAG = "LspLedgerXposed"
        val INGEST_URI: Uri = Uri.parse("content://com.lspledger.app.ingest")
        val BILL_KEYWORDS = listOf(
            "支出", "付款", "支付", "收款", "到账", "转账", "退款", "花呗", "余额宝", "消费", "扣款", "账单"
        )
        val AMOUNT_PATTERN = Regex("(?:¥|￥)\\s*\\d+(?:\\.\\d{1,2})?|\\d+(?:\\.\\d{1,2})?\\s*元")
        val LONG_DIGITS_PATTERN = Regex("\\d{8,}")
    }
}
