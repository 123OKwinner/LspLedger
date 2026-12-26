package com.lspledger.app.sync

import android.util.Base64
import com.lspledger.app.data.WebDavConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

sealed class SyncResult {
    data class Success(val message: String, val bytes: ByteArray? = null) : SyncResult()
    data class Failure(val message: String) : SyncResult()
}

/**
 * Direct client-side WebDAV sync (no intermediary server).
 * Uploads and downloads AES-256-GCM encrypted snapshots (`lspledger-backup.enc`).
 */
object WebDavSyncClient {

    private const val REMOTE_FILENAME = "lspledger-backup.enc"

    suspend fun uploadBackup(config: WebDavConfig, encryptedPayload: ByteArray): SyncResult =
        withContext(Dispatchers.IO) {
            if (!config.isConfigured) {
                return@withContext SyncResult.Failure("请先填写 WebDAV 地址、账号和应用密码")
            }
            val authHeader = buildBasicAuth(config.username, config.password)
            try {
                // Best-effort MKCOL to ensure target directory exists
                runCatching {
                    val dirConn = (URL(config.url).openConnection() as HttpURLConnection).apply {
                        requestMethod = "MKCOL"
                        connectTimeout = 10_000
                        readTimeout = 15_000
                        setRequestProperty("Authorization", authHeader)
                    }
                    dirConn.responseCode
                    dirConn.disconnect()
                }

                val targetUrl = "${config.url.trimEnd('/')}/$REMOTE_FILENAME"
                val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "PUT"
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    doOutput = true
                    setRequestProperty("Authorization", authHeader)
                    setRequestProperty("Content-Type", "application/octet-stream")
                }
                conn.outputStream.use { it.write(encryptedPayload) }
                val code = conn.responseCode
                conn.disconnect()

                if (code in 200..299) {
                    SyncResult.Success("加密备份已上传到 WebDAV (${encryptedPayload.size} 字节)")
                } else {
                    SyncResult.Failure("WebDAV 上传失败：HTTP $code")
                }
            } catch (t: Throwable) {
                SyncResult.Failure("WebDAV 上传异常：${t.message ?: t.javaClass.simpleName}")
            }
        }

    suspend fun downloadBackup(config: WebDavConfig): SyncResult = withContext(Dispatchers.IO) {
        if (!config.isConfigured) {
            return@withContext SyncResult.Failure("请先填写 WebDAV 地址、账号和应用密码")
        }
        val authHeader = buildBasicAuth(config.username, config.password)
        try {
            val targetUrl = "${config.url.trimEnd('/')}/$REMOTE_FILENAME"
            val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("Authorization", authHeader)
            }
            val code = conn.responseCode
            if (code in 200..299) {
                val bytes = conn.inputStream.use { it.readBytes() }
                conn.disconnect()
                SyncResult.Success("下载成功 (${bytes.size} 字节)", bytes)
            } else {
                conn.disconnect()
                SyncResult.Failure("WebDAV 下载失败：HTTP $code")
            }
        } catch (t: Throwable) {
            SyncResult.Failure("WebDAV 下载异常：${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun buildBasicAuth(user: String, pass: String): String {
        val raw = "$user:$pass".toByteArray(Charsets.UTF_8)
        return "Basic " + Base64.encodeToString(raw, Base64.NO_WRAP)
    }
}
