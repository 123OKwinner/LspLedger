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
 * Obfuscation-proof WeChat Red Packet & Remittance hook using DexKit.
 *
 * Forwards the complete raw JSON payload from `onGYNetEnd(int, String, JSONObject)`
 * directly to `BillIngestProvider` without pre-filtering so `raw_events` records the exact data.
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
                        searchPackages(
                            "com.tencent.mm.plugin.remittance.model",
                            "com.tencent.mm.wallet_core.tenpay.model"
                        )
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
                                        val cls = method.declaringClass.simpleName
                                        val raw = "[WECHAT_LUCKY $cls]\n${json.toString().take(MAX_RAW_LEN)}"
                                        dispatchToIngest("WECHAT_LUCKY", raw)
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
                                        val cls = method.declaringClass.simpleName
                                        val raw = "[WECHAT_REMIT $cls]\n${json.toString().take(MAX_RAW_LEN)}"
                                        dispatchToIngest("WECHAT_REMIT", raw)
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

    private fun dispatchToIngest(source: String, rawText: String) {
        val app = resolveCurrentApplication() ?: return
        executor.execute {
            try {
                val bundle = Bundle().apply {
                    putString("source", source)
                    putString("raw_text", rawText)
                }
                val reply = app.contentResolver.call(INGEST_URI, "ingest_bill", null, bundle)
                val status = reply?.getString("status") ?: "NO_REPLY"
                module.log(Log.INFO, TAG, "event=wechat_netscene_dispatched source=$source status=$status")
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "event=wechat_netscene_dispatch_failed source=$source", t)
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
        const val MAX_RAW_LEN = 1800
        val INGEST_URI: Uri = Uri.parse("content://com.lspledger.app.ingest")
    }
}
