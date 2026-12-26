package com.lspledger.app.xposed

import android.app.Application
import android.net.Uri
import android.os.Bundle
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import org.json.JSONObject
import org.luckypray.dexkit.DexKitBridge
import java.util.concurrent.Executors

/**
 * Obfuscation-proof WeChat Red Packet & Remittance hook using DexKit (inspired by AutoAccounting
 * RedPackageHooker & TransferHooker).
 *
 * Dynamically locates classes under `com.tencent.mm.plugin.luckymoney.model` and
 * `com.tencent.mm.plugin.remittance.model` that implement `onGYNetEnd(int, String, JSONObject)`
 * and extracts the exact claimed/transferred amount (in cents/yuan) directly from WeChat's
 * Tenpay JSON response.
 */
class WeChatNetSceneHookStrategy(
    private val module: XposedModule,
    private val classLoader: ClassLoader,
    private val apkPath: String
) {
    private val executor = Executors.newSingleThreadExecutor()

    fun installAsync() {
        executor.execute {
            try {
                System.loadLibrary("dexkit")
                DexKitBridge.create(apkPath).use { bridge ->
                    val luckyMethods = bridge.findMethod {
                        searchPackages("com.tencent.mm.plugin.luckymoney.model")
                        matcher {
                            name = "onGYNetEnd"
                            paramTypes("int", "java.lang.String", "org.json.JSONObject")
                        }
                    }

                    val remitMethods = bridge.findMethod {
                        searchPackages("com.tencent.mm.plugin.remittance.model")
                        matcher {
                            name = "onGYNetEnd"
                            paramTypes("int", "java.lang.String", "org.json.JSONObject")
                        }
                    }

                    var hookedLucky = 0
                    luckyMethods.forEach { methodData ->
                        runCatching {
                            val method = methodData.getMethodInstance(classLoader)
                            method.isAccessible = true
                            module.hook(method)
                                .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                                .intercept { chain ->
                                    val res = chain.proceed()
                                    val json = chain.args.getOrNull(2) as? JSONObject
                                    if (json != null) {
                                        handleLuckyMoneyJson(json)
                                    }
                                    res
                                }
                            hookedLucky++
                        }
                    }

                    var hookedRemit = 0
                    remitMethods.forEach { methodData ->
                        runCatching {
                            val method = methodData.getMethodInstance(classLoader)
                            method.isAccessible = true
                            module.hook(method)
                                .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                                .intercept { chain ->
                                    val res = chain.proceed()
                                    val json = chain.args.getOrNull(2) as? JSONObject
                                    if (json != null) {
                                        handleRemittanceJson(json)
                                    }
                                    res
                                }
                            hookedRemit++
                        }
                    }

                    module.log(
                        Log.INFO,
                        TAG,
                        "event=wechat_dexkit_hooked lucky=$hookedLucky remit=$hookedRemit"
                    )
                }
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "event=wechat_dexkit_failed", t)
            }
        }
    }

    private fun handleLuckyMoneyJson(json: JSONObject) {
        try {
            // Claimed red packet JSON contains amount/recAmount (in cents) + receiveStatus=2 or changeWording
            val retCode = json.optInt("retcode", -1)
            if (retCode != 0 && !json.has("amount") && !json.has("recAmount")) return

            val changeWording = json.optString("changeWording")
            val receiveStatus = json.optInt("receiveStatus", -1)
            val amountCents = when {
                json.optLong("amount", 0L) > 0L -> json.optLong("amount")
                json.optLong("recAmount", 0L) > 0L -> json.optLong("recAmount")
                else -> 0L
            }

            // Only dispatch when we actually received money into balance (receiveStatus==2 or changeWording present)
            if (amountCents <= 0L) return
            if (receiveStatus != 2 && changeWording.isEmpty()) return

            val wishing = json.optString("wishing").trim()
            val yuanStr = formatCents(amountCents)
            val rawText = buildString {
                append("微信收到红包到账 | 金额 ¥$yuanStr")
                if (wishing.isNotEmpty()) append(" | $wishing")
            }
            dispatchToIngest(rawText)
        } catch (t: Throwable) {
            module.log(Log.WARN, TAG, "event=lucky_json_parse_error", t)
        }
    }

    private fun handleRemittanceJson(json: JSONObject) {
        try {
            val fee = json.optDouble("fee", 0.0)
            if (fee <= 0.0) return
            val hasPayerFlag = json.has("is_payer")
            if (!hasPayerFlag) return

            val isPayer = json.optBoolean("is_payer", false)
            val desc = json.optString("desc").trim()
            val yuanStr = String.format(java.util.Locale.US, "%.2f", fee)
            val label = if (isPayer) "微信转账支付" else "微信转账收款到账"
            val rawText = buildString {
                append("$label | 金额 ¥$yuanStr")
                if (desc.isNotEmpty()) append(" | $desc")
            }
            dispatchToIngest(rawText)
        } catch (t: Throwable) {
            module.log(Log.WARN, TAG, "event=remit_json_parse_error", t)
        }
    }

    private fun formatCents(cents: Long): String {
        val yuan = cents / 100
        val fen = cents % 100
        return "$yuan.${fen.toString().padStart(2, '0')}"
    }

    private fun dispatchToIngest(rawText: String) {
        val app = resolveCurrentApplication() ?: return
        executor.execute {
            try {
                val bundle = Bundle().apply {
                    putString("source", "WECHAT")
                    putString("raw_text", rawText)
                }
                val reply = app.contentResolver.call(INGEST_URI, "ingest_bill", null, bundle)
                val status = reply?.getString("status") ?: "NO_REPLY"
                module.log(Log.INFO, TAG, "event=wechat_netscene_dispatched status=$status text=$rawText")
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "event=wechat_netscene_dispatch_failed", t)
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
    }
}
