package com.lspledger.app.data

import android.content.Context
import com.lspledger.app.BuildConfig
import com.lspledger.app.engine.LocalSlmEngine
import com.lspledger.app.engine.SlmVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class UpdateCheckResult(
    val ok: Boolean,
    val currentVersion: String = BuildConfig.VERSION_NAME,
    val latestTag: String = "",
    val hasAppUpdate: Boolean = false,
    val apkDownloadUrl: String = "",
    val apkMirrorUrl: String = "",
    val apkSizeMb: Double = 0.0,
    val releasePageUrl: String = AppUpdateChecker.REPO_RELEASES_URL,
    val releaseNotes: String = "",
    val localModel05bInstalled: Boolean = false,
    val hasModel05bUpdate: Boolean = false,
    val model05bDownloadUrl: String = "",
    val model05bUpdatedAt: String = "",
    val model05bSizeMb: Double = 0.0,
    val error: String? = null
) {
    val hasAnyUpdate: Boolean
        get() = hasAppUpdate || hasModel05bUpdate
}

/**
 * Checks GitHub Releases for both APK updates and specialized 0.5B GGUF model updates.
 */
object AppUpdateChecker {
    const val REPO_URL = "https://github.com/123OKwinner/LspLedger"
    const val REPO_DISPLAY = "github.com/123OKwinner/LspLedger"
    const val REPO_RELEASES_URL = "https://github.com/123OKwinner/LspLedger/releases"
    private const val LATEST_API_URL = "https://api.github.com/repos/123OKwinner/LspLedger/releases/latest"
    private const val MODEL_05B_FILENAME = "qwen2.5-0.5b-ledger-q4_0.gguf"

    suspend fun checkLatest(context: Context): UpdateCheckResult = withContext(Dispatchers.IO) {
        val prefs = AppPreferences(context)
        val currentVersion = BuildConfig.VERSION_NAME
        val local05bFile = LocalSlmEngine.getModelFile(context, SlmVariant.QWEN_0_5B_LEDGER)
        val local05bInstalled = LocalSlmEngine.isModelAvailable(context, SlmVariant.QWEN_0_5B_LEDGER)
        val saved05bStamp = prefs.getInstalledModel05bUpdatedAt()

        var conn: HttpURLConnection? = null
        try {
            conn = (URL(LATEST_API_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "LspLedger/$currentVersion")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                return@withContext UpdateCheckResult(
                    ok = false,
                    currentVersion = currentVersion,
                    error = "检查更新失败 (HTTP $code)"
                )
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val root = JSONObject(body)
            val tag = root.optString("tag_name").trim()
            val htmlUrl = root.optString("html_url").ifBlank { REPO_RELEASES_URL }
            val notes = root.optString("body").trim()
            val hasAppUpdate = compareSemver(tag, currentVersion) > 0

            var apkUrl = ""
            var apkSizeMb = 0.0
            var modelUrl = ""
            var modelUpdatedAt = ""
            var modelSizeBytes = 0L

            val assets = root.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name")
                    val url = a.optString("browser_download_url")
                    val size = a.optLong("size", 0L)
                    when {
                        name.endsWith(".apk", ignoreCase = true) && apkUrl.isEmpty() -> {
                            apkUrl = url
                            apkSizeMb = size / (1024.0 * 1024.0)
                        }
                        name.equals(MODEL_05B_FILENAME, ignoreCase = true) -> {
                            modelUrl = url
                            modelUpdatedAt = a.optString("updated_at")
                            modelSizeBytes = size
                        }
                    }
                }
            }

            // Determine whether the specialized 0.5B model has an update:
            // Compare remote asset size or updated_at stamp against local file / saved stamp.
            val remoteStamp = if (modelUpdatedAt.isNotEmpty()) "${tag}_$modelUpdatedAt" else tag
            val sizeChanged = local05bInstalled && modelSizeBytes > 0L && local05bFile.length() != modelSizeBytes
            val stampChanged = local05bInstalled &&
                saved05bStamp.isNotEmpty() &&
                remoteStamp.isNotEmpty() &&
                saved05bStamp != remoteStamp
            val hasModelUpdate = modelUrl.isNotEmpty() && (sizeChanged || stampChanged)

            prefs.setLastUpdateCheckAt(System.currentTimeMillis())

            UpdateCheckResult(
                ok = true,
                currentVersion = currentVersion,
                latestTag = tag.ifEmpty { "v$currentVersion" },
                hasAppUpdate = hasAppUpdate,
                apkDownloadUrl = apkUrl,
                apkMirrorUrl = if (apkUrl.isNotEmpty()) "https://gh-proxy.com/$apkUrl" else "",
                apkSizeMb = apkSizeMb,
                releasePageUrl = htmlUrl,
                releaseNotes = notes,
                localModel05bInstalled = local05bInstalled,
                hasModel05bUpdate = hasModelUpdate,
                model05bDownloadUrl = modelUrl,
                model05bUpdatedAt = remoteStamp,
                model05bSizeMb = modelSizeBytes / (1024.0 * 1024.0)
            )
        } catch (t: Throwable) {
            UpdateCheckResult(
                ok = false,
                currentVersion = currentVersion,
                error = "网络异常：${t.message ?: "无法连接 GitHub"}"
            )
        } finally {
            conn?.disconnect()
        }
    }

    internal fun compareSemver(remoteTag: String, localVersion: String): Int {
        fun parse(v: String): List<Int> = v.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .split('.')
            .map { it.toIntOrNull() ?: 0 }

        val r = parse(remoteTag)
        val l = parse(localVersion)
        val n = maxOf(r.size, l.size)
        for (i in 0 until n) {
            val rv = r.getOrElse(i) { 0 }
            val lv = l.getOrElse(i) { 0 }
            if (rv != lv) return rv.compareTo(lv)
        }
        return 0
    }
}
