package com.lspledger.app.data

import android.content.Context
import android.os.Build
import android.util.Log
import com.lspledger.app.BuildConfig
import com.lspledger.app.LspLedgerApp
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lightweight rolling diagnostic log store (capped at 64 KB on disk) with built-in PII redaction.
 * Captures Hook ingestion, Local AI inference, overlay popup, and WebDAV sync events while
 * automatically stripping personal identifiers, credentials, order IDs, and amounts on export.
 */
object AppLogStore {
    private const val FILENAME = "lspledger_diag.log"
    private const val MAX_BYTES = 64 * 1024L
    private val lock = Any()
    private val timeFmt = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
    }

    // Compiled redaction patterns for sensitive personal/financial identifiers
    private val wxidRegex = Regex("wxid_[a-zA-Z0-9_-]+", RegexOption.IGNORE_CASE)
    private val emailRegex = Regex("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}")
    private val phoneRegex = Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)")
    private val urlRegex = Regex("https?://[^\\s\"'<>\\]]+", RegexOption.IGNORE_CASE)
    private val secretRegex = Regex("(sk-[a-zA-Z0-9_-]{8,}|Bearer\\s+\\S+|Basic\\s+[A-Za-z0-9+/=]+)", RegexOption.IGNORE_CASE)
    private val userFieldRegex = Regex("(user=|对方[:：]?|会话[:：]?|收款方[:：]?|商户[:：]?)([^\\s|\\]\\n]+)")
    private val jsonIdRegex = Regex("\"(payer|receiver|tradeNo|transcationid|transferid|username|password)\"\\s*:\\s*\"[^\"]*\"", RegexOption.IGNORE_CASE)
    private val longNumberRegex = Regex("(?<!\\d)\\d{12,}(?!\\d)")
    private val hexTokenRegex = Regex("\\b[0-9a-fA-F]{20,}\\b")
    private val amountParamRegex = Regex("amt=\\d+")
    private val currencyAmountRegex = Regex("[¥￥]\\s*\\d+(?:[.,]\\d+)?")

    /**
     * Sanitize sensitive personal info before writing to disk or sharing with developers.
     * When [redactAmounts] is true (used for external bug-report export), also masks exact monetary values.
     */
    fun sanitize(input: String, redactAmounts: Boolean = false): String {
        var s = input
        s = secretRegex.replace(s, "***SECRET***")
        s = wxidRegex.replace(s, "wxid_***")
        s = emailRegex.replace(s, "***@***")
        s = phoneRegex.replace(s, "1**********")
        s = urlRegex.replace(s, "<URL>")
        s = jsonIdRegex.replace(s) { m -> "\"${m.groupValues[1]}\":\"***\"" }
        s = userFieldRegex.replace(s) { m -> "${m.groupValues[1]}***" }
        s = longNumberRegex.replace(s, "***ID***")
        s = hexTokenRegex.replace(s, "***HEX***")
        if (redactAmounts) {
            s = amountParamRegex.replace(s, "amt=***")
            s = currencyAmountRegex.replace(s, "¥***")
        }
        return s
    }

    fun log(context: Context?, tag: String, message: String) {
        val safeMsg = sanitize(message, redactAmounts = false)
        Log.i(tag, safeMsg)
        val appCtx = context?.applicationContext ?: return
        val ts = timeFmt.get()?.format(Date()) ?: ""
        val line = "$ts [$tag] $safeMsg\n"
        synchronized(lock) {
            try {
                val file = File(appCtx.filesDir, FILENAME)
                if (file.exists() && file.length() > MAX_BYTES) {
                    val kept = file.readLines(Charsets.UTF_8).takeLast(120).joinToString("\n") + "\n"
                    file.writeText(kept, Charsets.UTF_8)
                }
                file.appendText(line, Charsets.UTF_8)
            } catch (_: Throwable) {
                // ignore disk errors
            }
        }
    }

    fun readRecentLines(context: Context, limit: Int = 120): String {
        synchronized(lock) {
            return try {
                val file = File(context.applicationContext.filesDir, FILENAME)
                if (!file.exists()) return "暂无运行日志"
                file.readLines(Charsets.UTF_8)
                    .takeLast(limit)
                    .asReversed()
                    .joinToString("\n") { sanitize(it, redactAmounts = true) }
            } catch (_: Throwable) {
                "读取日志失败"
            }
        }
    }

    /**
     * Build a privacy-safe diagnostic report ready for users to paste/send to developers.
     * Strips all wxid, nicknames, phones, emails, order IDs, URLs, secrets, and exact amounts.
     */
    fun exportSanitizedFeedbackReport(context: Context, limit: Int = 120): String {
        val prefs = AppPreferences(context)
        val xposed = LspLedgerApp.xposedStatus.value
        val header = buildString {
            appendLine("=== LspLedger 脱敏诊断报告 ===")
            appendLine("App: v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Device: ${Build.BRAND} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("LSPosed: active=${xposed.active}, scope=${xposed.scopeCount}")
            appendLine("AI Backend: ${prefs.getLocalAiBackend().label}, autoToast=${prefs.isAutoRecordToastOnly()}")
            appendLine("WebDAV Interval: ${prefs.getWebDavSyncInterval().label} (账号与密码已隔离)")
            appendLine("Privacy: 已自动脱敏微信号/昵称/手机号/邮箱/金额/交易单号/URL/密钥")
            appendLine("--- 最近日志 ---")
        }
        return header + readRecentLines(context, limit)
    }

    fun exportSanitizedFeedbackJson(context: Context, limit: Int = 200): String {
        val prefs = AppPreferences(context)
        val xposed = LspLedgerApp.xposedStatus.value
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val lines = synchronized(lock) {
            try {
                val file = File(context.applicationContext.filesDir, FILENAME)
                if (!file.exists()) {
                    emptyList()
                } else {
                    file.readLines(Charsets.UTF_8)
                        .takeLast(limit)
                        .asReversed()
                        .map { sanitize(it, redactAmounts = true) }
                }
            } catch (_: Throwable) {
                emptyList()
            }
        }
        val arr = org.json.JSONArray()
        lines.forEach { arr.put(it) }
        val root = org.json.JSONObject().apply {
            put("exportedAt", sdf.format(Date()))
            put("appVersion", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            put("device", "${Build.BRAND} ${Build.MODEL}")
            put("androidVersion", "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            put("lsposedActive", xposed.active)
            put("lsposedScopeCount", xposed.scopeCount)
            put("aiBackend", prefs.getLocalAiBackend().label)
            put("autoRecordToastOnly", prefs.isAutoRecordToastOnly())
            put("webDavInterval", prefs.getWebDavSyncInterval().label)
            put("logCount", lines.size)
            put("logs", arr)
        }
        return root.toString(2)
    }

    fun clear(context: Context) {
        synchronized(lock) {
            runCatching { File(context.applicationContext.filesDir, FILENAME).delete() }
        }
    }
}
