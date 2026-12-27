package com.lspledger.app.sync

import android.util.Base64
import com.lspledger.app.data.WebDavConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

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
            if (!config.url.startsWith("https://", ignoreCase = true)) {
                return@withContext SyncResult.Failure("安全拦截：为防止密码明文泄露，WebDAV 必须使用 https:// 地址")
            }
            val authHeader = buildBasicAuth(config.username, config.password)
            try {
                // Ensure target directory hierarchy exists via real HTTPS MKCOL with strict TLS hostname verification
                ensureRemoteDirectoryChain(config.url, authHeader)

                val targetUrl = "${config.url.trimEnd('/')}/$REMOTE_FILENAME"
                val conn = (URL(targetUrl).openConnection() as HttpsURLConnection).apply {
                    requestMethod = "PUT"
                    instanceFollowRedirects = false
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
                } else if (code == 409) {
                    SyncResult.Failure("WebDAV 上传失败：HTTP 409（远程目录不存在或无权创建，请确认地址包含 /dav/ 如 https://dav.jianguoyun.com/dav/LspLedger/）")
                } else if (code == 401 || code == 403) {
                    SyncResult.Failure("WebDAV 认证失败：HTTP $code（请检查坚果云账号与第三方应用密码）")
                } else {
                    SyncResult.Failure("WebDAV 上传失败：HTTP $code")
                }
            } catch (t: Throwable) {
                SyncResult.Failure("WebDAV 上传异常：${t.message ?: t.javaClass.simpleName}")
            }
        }

    /**
     * Creates each path segment in the WebDAV URL via raw HTTP/1.1 MKCOL so providers like
     * Jianguoyun (坚果云) don't return HTTP 409 Conflict on PUT to a new folder.
     */
    private fun ensureRemoteDirectoryChain(dirUrlStr: String, authHeader: String) {
        val url = URL(dirUrlStr.trimEnd('/') + "/")
        require(url.protocol.equals("https", ignoreCase = true)) { "WebDAV 仅允许 HTTPS 连接" }
        val host = url.host
        val port = if (url.port > 0) url.port else 443
        val segments = url.path.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return

        val builtPath = StringBuilder()
        for (idx in segments.indices) {
            builtPath.append('/').append(segments[idx])
            // Skip root mount point like "/dav" on Jianguoyun (already exists and rejects MKCOL)
            if (idx == 0 && segments[0].equals("dav", ignoreCase = true) && segments.size > 1) {
                continue
            }
            val candidatePath = "$builtPath/"
            runCatching {
                sendStrictTlsMkcol(host, port, candidatePath, authHeader)
            }
        }
    }

    private fun sendStrictTlsMkcol(
        host: String,
        port: Int,
        path: String,
        authHeader: String
    ): Int {
        val socket = SSLSocketFactory.getDefault().createSocket(host, port) as SSLSocket
        socket.soTimeout = 10_000
        return socket.use { s ->
            // Enforce standard HTTPS endpoint identification + explicit HostnameVerifier against MITM
            s.sslParameters = s.sslParameters.apply {
                endpointIdentificationAlgorithm = "HTTPS"
            }
            s.startHandshake()
            val verified = HttpsURLConnection.getDefaultHostnameVerifier().verify(host, s.session)
            if (!verified) {
                throw SSLPeerUnverifiedException("TLS 主机名校验失败：$host")
            }

            val hostHeader = if (port == 443) host else "$host:$port"
            val req = buildString {
                append("MKCOL ").append(path).append(" HTTP/1.1\r\n")
                append("Host: ").append(hostHeader).append("\r\n")
                append("Authorization: ").append(authHeader).append("\r\n")
                append("User-Agent: LspLedger/1.0\r\n")
                append("Content-Length: 0\r\n")
                append("Connection: close\r\n\r\n")
            }
            s.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
            s.getOutputStream().flush()
            val statusLine = BufferedReader(InputStreamReader(s.getInputStream())).readLine().orEmpty()
            statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
        }
    }

    suspend fun downloadBackup(config: WebDavConfig): SyncResult = withContext(Dispatchers.IO) {
        if (!config.isConfigured) {
            return@withContext SyncResult.Failure("请先填写 WebDAV 地址、账号和应用密码")
        }
        if (!config.url.startsWith("https://", ignoreCase = true)) {
            return@withContext SyncResult.Failure("安全拦截：为防止密码明文泄露，WebDAV 必须使用 https:// 地址")
        }
        val authHeader = buildBasicAuth(config.username, config.password)
        try {
            val targetUrl = "${config.url.trimEnd('/')}/$REMOTE_FILENAME"
            val conn = (URL(targetUrl).openConnection() as HttpsURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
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
