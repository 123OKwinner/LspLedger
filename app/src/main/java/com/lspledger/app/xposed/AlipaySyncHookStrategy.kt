package com.lspledger.app.xposed

import android.app.Application
import android.net.Uri
import android.os.Bundle
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.util.concurrent.Executors

/**
 * Alipay SyncMessage hook strategy.
 * Forwards the complete raw JSON sync message directly to `BillIngestProvider`.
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
                        val formatted = formatAlipaySyncIfBill(data)
                        if (formatted != null) {
                            dispatchToIngest(formatted)
                        }
                    }
                } catch (t: Throwable) {
                    module.log(Log.WARN, TAG, "event=alipay_sync_inspect_error", t)
                }
                result
            }

        module.log(Log.INFO, TAG, "event=alipay_sync_hooked class=${syncMessageClass.name}")
        return true
    }

    private fun dispatchToIngest(rawText: String) {
        val app = resolveCurrentApplication() ?: return
        executor.execute {
            try {
                val bundle = Bundle().apply {
                    putString("source", "ALIPAY_SYNC")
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

    /**
     * Parses Alipay SyncMessage JSON (e.g. [{"pl":"{\"homePageTitle\":\"你有一笔支出\",\"content\":\"...\",\"money\":\"14.90\"}"}])
     * into a clean summary + raw payload, filtering out non-bill sync noise (Ant Forest, ads, chat).
     */
    private fun formatAlipaySyncIfBill(raw: String): String? {
        val hasBillHint = raw.contains("money") ||
            raw.contains("付款") ||
            raw.contains("支出") ||
            raw.contains("收款") ||
            raw.contains("到账") ||
            raw.contains("消费") ||
            raw.contains("扣款") ||
            raw.contains("退款") ||
            raw.contains("转账")
        if (!hasBillHint) return null

        val unescaped = raw.replace("\\\"", "\"")
        val title = Regex("\"homePageTitle\"\\s*:\\s*\"([^\"]+)\"").find(unescaped)?.groupValues?.getOrNull(1).orEmpty()
        val content = Regex("\"content\"\\s*:\\s*\"([^\"]+)\"").find(unescaped)?.groupValues?.getOrNull(1).orEmpty()
        val money = Regex("\"money\"\\s*:\\s*\"?(\\d+(?:\\.\\d{1,2})?)\"?").find(unescaped)?.groupValues?.getOrNull(1).orEmpty()
        val assist = Regex("\"assistMsg1\"\\s*:\\s*\"([^\"]+)\"").find(unescaped)?.groupValues?.getOrNull(1).orEmpty()

        val summary = buildList {
            if (title.isNotEmpty()) add(title)
            if (money.isNotEmpty()) add("¥$money")
            if (content.isNotEmpty()) add(content)
            if (assist.isNotEmpty()) add("方式:$assist")
        }.joinToString(" | ")

        return buildString {
            append("[ALIPAY_SYNC]\n")
            if (summary.isNotEmpty()) {
                append(summary).append("\n")
            }
            append(raw.take(MAX_RAW_LEN))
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
        const val MAX_RAW_LEN = 1800
        val INGEST_URI: Uri = Uri.parse("content://com.lspledger.app.ingest")
    }
}
