package com.lspledger.app.xposed

import android.app.Application
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.webkit.ValueCallback
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Shared in-memory runtime cache for WeChat payment context (inspired by AutoAccounting's
 * PayToolsHooker + WechatUserModel). Thread-safe and TTL-bounded.
 */
object WeChatRuntimeCache {
    private const val PAY_TTL_MS = 120_000L

    @Volatile
    private var payTools: String = ""
    @Volatile
    private var payToolsTs: Long = 0L

    @Volatile
    private var payMoney: String = ""
    @Volatile
    private var payMoneyTs: Long = 0L

    @Volatile
    private var payShop: String = ""
    @Volatile
    private var payShopTs: Long = 0L

    @Volatile
    private var lastChatUser: String = ""

    private val userMap = ConcurrentHashMap<String, String>()

    fun putPayTools(value: String) {
        payTools = value
        payToolsTs = System.currentTimeMillis()
    }

    fun putPayMoney(value: String) {
        payMoney = value
        payMoneyTs = System.currentTimeMillis()
    }

    fun putPayShop(value: String) {
        payShop = value
        payShopTs = System.currentTimeMillis()
    }

    fun getPayTools(): String =
        if (System.currentTimeMillis() - payToolsTs <= PAY_TTL_MS) payTools else ""

    fun getPayMoney(): String =
        if (System.currentTimeMillis() - payMoneyTs <= PAY_TTL_MS) payMoney else ""

    fun getPayShop(): String =
        if (System.currentTimeMillis() - payShopTs <= PAY_TTL_MS) payShop else ""

    fun putUser(username: String?, nickname: String?, remark: String?) {
        val display = remark?.takeIf { it.isNotBlank() }
            ?: nickname?.takeIf { it.isNotBlank() }
            ?: return
        if (!username.isNullOrBlank()) {
            userMap[username] = display
        }
        if (!nickname.isNullOrBlank()) {
            userMap[nickname] = display
        }
        lastChatUser = display
    }

    fun resolveUser(wxIdOrName: String?): String {
        if (wxIdOrName.isNullOrBlank()) return lastChatUser
        return userMap[wxIdOrName] ?: wxIdOrName
    }
}

/**
 * Captures WeChat Kinda payment UI context (payment method, amount, target) and
 * XWeb `nativeWXPayCgiTunnel:ok` bill/transfer detail callbacks.
 */
class WeChatPayContextHookStrategy(
    private val module: XposedModule,
    private val classLoader: ClassLoader,
    private val application: Application?
) {
    private val executor = Executors.newSingleThreadExecutor()
    private val recentWebViewHashes = ConcurrentHashMap<Int, Long>()

    fun install(): Pair<Boolean, Boolean> {
        val payToolsOk = installPayToolsHook()
        val webViewOk = installWebViewHook()
        module.log(
            Log.INFO,
            TAG,
            "event=wechat_context_hooks_ready payTools=$payToolsOk webView=$webViewOk"
        )
        return payToolsOk to webViewOk
    }

    private fun installPayToolsHook(): Boolean {
        val clazz = runCatching {
            classLoader.loadClass("com.tencent.kinda.framework.widget.base.MMKRichText")
        }.getOrNull() ?: return false

        val method = runCatching {
            clazz.getDeclaredMethod("appendText", String::class.java)
        }.getOrNull() ?: return false

        method.isAccessible = true
        module.hook(method)
            .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
            .intercept { chain ->
                val result = chain.proceed()
                try {
                    val text = (chain.args.getOrNull(0) as? String)?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        when {
                            PAY_TOOLS_REGEX.containsMatchIn(text) -> WeChatRuntimeCache.putPayTools(text)
                            PAY_MONEY_REGEX.containsMatchIn(text) -> WeChatRuntimeCache.putPayMoney(text)
                            PAY_SHOP_REGEX.containsMatchIn(text) -> WeChatRuntimeCache.putPayShop(text)
                        }
                    }
                } catch (_: Throwable) {
                }
                result
            }
        return true
    }

    private fun installWebViewHook(): Boolean {
        val clazz = runCatching {
            classLoader.loadClass("com.tencent.xweb.WebView")
        }.getOrNull() ?: return false

        val method = runCatching {
            clazz.getDeclaredMethod(
                "evaluateJavascript",
                String::class.java,
                ValueCallback::class.java
            )
        }.getOrNull() ?: return false

        method.isAccessible = true
        module.hook(method)
            .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
            .intercept { chain ->
                val result = chain.proceed()
                try {
                    val script = chain.args.getOrNull(0) as? String
                    if (script != null && script.contains(TUNNEL_OK_MARKER)) {
                        handleWebViewCallback(script)
                    }
                } catch (t: Throwable) {
                    module.log(Log.WARN, TAG, "event=wechat_webview_inspect_error", t)
                }
                result
            }
        return true
    }

    private fun handleWebViewCallback(script: String) {
        val start = script.indexOf(JS_PREFIX)
        if (start < 0 || !script.endsWith(")")) return
        val jsonStr = script.substring(start + JS_PREFIX.length, script.length - 1)
        val root = runCatching { JSONObject(jsonStr) }.getOrNull() ?: return
        val respBuf = root.optJSONObject("__json_message")
            ?.optJSONObject("__params")
            ?.optString("respbuf")
            ?.takeIf { it.isNotBlank() }
            ?: return

        val payload = runCatching { JSONObject(respBuf) }.getOrNull() ?: return
        payload.remove("entrances")
        payload.remove("service_module")

        val normalized = payload.toString()
        val now = System.currentTimeMillis()
        val hash = normalized.hashCode()
        val prev = recentWebViewHashes.put(hash, now)
        if (prev != null && now - prev < DEDUP_WINDOW_MS) return
        if (recentWebViewHashes.size > 100) {
            recentWebViewHashes.entries.removeIf { now - it.value > DEDUP_WINDOW_MS }
        }

        val header = payload.optJSONObject("header")
        val nickname = header?.optString("nickname").orEmpty()
        val fee = header?.optString("fee").orEmpty()
        val summary = buildString {
            append("[WECHAT_WEBVIEW")
            if (nickname.isNotEmpty()) append(" title=$nickname")
            if (fee.isNotEmpty()) append(" fee=$fee")
            append("]\n")
            if (nickname.isNotEmpty() || fee.isNotEmpty()) {
                append("$nickname ¥${fee.removePrefix("+").removePrefix("-")}\n")
            }
            append(normalized.take(MAX_RAW_LEN))
        }
        module.log(Log.INFO, TAG, "event=wechat_webview_hit title=$nickname fee=$fee len=${normalized.length}")
        dispatchToIngest(summary)
    }

    private fun dispatchToIngest(rawText: String) {
        val app = application ?: resolveCurrentApplication() ?: return
        executor.execute {
            try {
                val bundle = Bundle().apply {
                    putString("source", "WECHAT_WEBVIEW")
                    putString("raw_text", rawText)
                }
                val reply = app.contentResolver.call(INGEST_URI, "ingest_bill", null, bundle)
                val status = reply?.getString("status") ?: "NO_REPLY"
                module.log(Log.INFO, TAG, "event=wechat_webview_dispatched status=$status")
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "event=wechat_webview_dispatch_failed", t)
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
        const val MAX_RAW_LEN = 6000
        const val DEDUP_WINDOW_MS = 10_000L
        const val TUNNEL_OK_MARKER = "nativeWXPayCgiTunnel:ok"
        const val JS_PREFIX = "javascript:WeixinJSBridge._handleMessageFromWeixin("
        val INGEST_URI: Uri = Uri.parse("content://com.lspledger.app.ingest")

        val PAY_TOOLS_REGEX = Regex("(卡|零钱|经营账户|亲属卡|分付)")
        val PAY_MONEY_REGEX = Regex("[￥¥$]\\s*\\d")
        val PAY_SHOP_REGEX = Regex("(转账|红包|付款给|收款)")
    }
}
