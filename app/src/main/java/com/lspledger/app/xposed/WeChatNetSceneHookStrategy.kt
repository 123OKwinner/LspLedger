package com.lspledger.app.xposed

import android.app.Application
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import org.json.JSONObject
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.util.concurrent.Executors

/**
 * Obfuscation-proof WeChat Red Packet, Remittance, and Contact Resolver hook using DexKit.
 *
 * Scans the active post-Tinker runtime ClassLoader (with Tinker APK & base APK fallbacks)
 * so hooks bind to the real classes executed by WeChat even when Tinker hot-patches are active.
 */
class WeChatNetSceneHookStrategy(
    private val module: XposedModule,
    private val classLoader: ClassLoader,
    private val application: Application?,
    private val apkPath: String
) {
    private val executor = Executors.newSingleThreadExecutor()
    private val seenLuckySendIds = LinkedHashSet<String>()

    fun installAsync() {
        executor.execute {
            try {
                System.loadLibrary("dexkit")
                openBridge().use { bridge ->
                    val hookedLucky = hookLuckyMoney(bridge)
                    val hookedRemit = hookRemittance(bridge)
                    val hookedUser = hookWechatUser(bridge)

                    module.log(
                        Log.INFO,
                        TAG,
                        "event=wechat_dexkit_hooked lucky=$hookedLucky remit=$hookedRemit user=$hookedUser dexNum=${bridge.getDexNum()}"
                    )
                }
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "event=wechat_dexkit_failed", t)
            }
        }
    }

    private fun openBridge(): DexKitBridge {
        runCatching {
            val bridge = DexKitBridge.create(classLoader, true)
            module.log(Log.INFO, TAG, "event=dexkit_opened mode=classloader_mem dexNum=${bridge.getDexNum()}")
            return bridge
        }.onFailure {
            module.log(Log.WARN, TAG, "event=dexkit_classloader_mem_failed msg=${it.message}")
        }

        runCatching {
            val bridge = DexKitBridge.create(classLoader, false)
            module.log(Log.INFO, TAG, "event=dexkit_opened mode=classloader_path dexNum=${bridge.getDexNum()}")
            return bridge
        }.onFailure {
            module.log(Log.WARN, TAG, "event=dexkit_classloader_path_failed msg=${it.message}")
        }

        val tinkerDex = findActiveTinkerDexPath()
        if (tinkerDex != null) {
            runCatching {
                val bridge = DexKitBridge.create(tinkerDex)
                module.log(Log.INFO, TAG, "event=dexkit_opened mode=tinker_dex path=$tinkerDex dexNum=${bridge.getDexNum()}")
                return bridge
            }.onFailure {
                module.log(Log.WARN, TAG, "event=dexkit_tinker_dex_failed msg=${it.message}")
            }
        }

        val bridge = DexKitBridge.create(apkPath)
        module.log(Log.INFO, TAG, "event=dexkit_opened mode=base_apk dexNum=${bridge.getDexNum()}")
        return bridge
    }

    private fun findActiveTinkerDexPath(): String? {
        val dataDir = application?.dataDir ?: return null
        val tinkerDir = File(dataDir, "tinker")
        if (!tinkerDir.isDirectory) return null
        return tinkerDir.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("patch-") }
            ?.sortedByDescending { it.lastModified() }
            ?.map { File(it, "dex/tinker_classN.apk") }
            ?.firstOrNull { it.isFile && it.canRead() }
            ?.absolutePath
    }

    private fun hookLuckyMoney(bridge: DexKitBridge): Int {
        val luckyMethods = bridge.findMethod {
            searchPackages("com.tencent.mm.plugin.luckymoney.model")
            matcher {
                name = "onGYNetEnd"
                paramTypes("int", "java.lang.String", "org.json.JSONObject")
            }
        }

        var count = 0
        luckyMethods.forEach { methodData ->
            runCatching {
                val method = methodData.getMethodInstance(classLoader)
                method.isAccessible = true
                module.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        try {
                            val json = chain.args.getOrNull(2) as? JSONObject
                            if (json != null && json.length() > 0) {
                                val cls = method.declaringClass.simpleName
                                val raw = formatLuckyPayload(cls, json)
                                if (raw != null) {
                                    module.log(Log.INFO, TAG, "event=wechat_lucky_hit cls=$cls len=${raw.length}")
                                    dispatchToIngest("WECHAT_LUCKY", raw)
                                }
                            }
                        } catch (t: Throwable) {
                            module.log(Log.WARN, TAG, "event=wechat_lucky_inspect_error", t)
                        }
                        chain.proceed()
                    }
                count++
            }
        }
        return count
    }

    private fun hookRemittance(bridge: DexKitBridge): Int {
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

        var count = 0
        remitMethods.forEach { methodData ->
            runCatching {
                val method = methodData.getMethodInstance(classLoader)
                method.isAccessible = true
                module.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        try {
                            val json = chain.args.getOrNull(2) as? JSONObject
                            if (json != null && json.length() > 0) {
                                val cls = method.declaringClass.simpleName
                                val raw = formatRemitPayload(cls, json)
                                if (raw != null) {
                                    module.log(Log.INFO, TAG, "event=wechat_remit_hit cls=$cls len=${raw.length}")
                                    dispatchToIngest("WECHAT_REMIT", raw)
                                }
                            }
                        } catch (t: Throwable) {
                            module.log(Log.WARN, TAG, "event=wechat_remit_inspect_error", t)
                        }
                        chain.proceed()
                    }
                count++
            }
        }
        return count
    }

    private fun hookWechatUser(bridge: DexKitBridge): Int {
        val userClasses = bridge.findClass {
            matcher {
                fields {
                    add {
                        name = "field_conRemark"
                        type = "java.lang.String"
                    }
                    add {
                        name = "field_nickname"
                        type = "java.lang.String"
                    }
                    add {
                        name = "field_username"
                        type = "java.lang.String"
                    }
                }
                methods {
                    add {
                        name = "convertFrom"
                        paramTypes("android.database.Cursor")
                    }
                }
            }
        }

        var count = 0
        userClasses.forEach { classData ->
            runCatching {
                val clazz = classData.getInstance(classLoader)
                val method = clazz.getDeclaredMethod("convertFrom", Cursor::class.java)
                val remarkField = findFieldHierarchy(clazz, "field_conRemark")
                val nicknameField = findFieldHierarchy(clazz, "field_nickname")
                val usernameField = findFieldHierarchy(clazz, "field_username")
                method.isAccessible = true

                module.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val res = chain.proceed()
                        try {
                            val obj = chain.thisObject
                            if (obj != null) {
                                val remark = remarkField?.get(obj) as? String
                                val nickname = nicknameField?.get(obj) as? String
                                val username = usernameField?.get(obj) as? String
                                WeChatRuntimeCache.putUser(username, nickname, remark)
                            }
                        } catch (_: Throwable) {
                        }
                        res
                    }
                count++
            }
        }
        return count
    }

    private fun formatLuckyPayload(cls: String, json: JSONObject): String? {
        if (json.optInt("retcode", 0) != 0) return null

        // Only trigger on genuinely claimed red packets (receiveStatus == 2) with positive exact cents.
        // Pre-open preview responses (receiveStatus == 0, e.g. "发了一个红包，金额随机") have NO amount;
        // letting them through caused sendId digits (1000039901...) to be misparsed as ¥10,000.00!
        val receiveStatus = json.optInt("receiveStatus", -1)
        val amountCents = json.optLong("amount", 0L)
        if (receiveStatus != 2 || amountCents <= 0L) {
            return null
        }

        // Deduplicate by sendId so re-opening a red packet detail page later never triggers a 2nd popup
        val sendId = json.optString("sendId").trim()
        if (sendId.isNotEmpty()) {
            synchronized(seenLuckySendIds) {
                if (seenLuckySendIds.contains(sendId)) return null
                seenLuckySendIds.add(sendId)
                if (seenLuckySendIds.size > 256) {
                    val it = seenLuckySendIds.iterator()
                    if (it.hasNext()) {
                        it.next()
                        it.remove()
                    }
                }
            }
        }

        val sendUser = WeChatRuntimeCache.resolveUser(json.optString("sendUserName"))
        val wishing = json.optString("wishing").trim()
        val yuanStr = String.format(java.util.Locale.US, "%.2f", amountCents / 100.0)

        // Emit clean structured text with exact ¥amount and NO raw sendId / totalAmount / record[] noise
        return buildString {
            append("[WECHAT_LUCKY $cls")
            if (sendUser.isNotEmpty()) append(" user=$sendUser")
            append("]\n")
            append("收到红包 已存入零钱 | ¥").append(yuanStr)
            if (sendUser.isNotEmpty()) append(" | 来自:").append(sendUser)
            if (wishing.isNotEmpty()) append(" | ").append(wishing)
        }
    }

    private fun formatRemitPayload(cls: String, json: JSONObject): String? {
        // 1. Ignore pre-payment order creation CGI (contains req_key) that fires BEFORE password/fingerprint completes
        if (json.has("req_key")) {
            return null
        }

        // 2. Ignore pre-payment QR code scan queries where fee is 0 and no transaction status exists
        val feeRaw = json.opt("fee")?.toString()?.trim().orEmpty()
        val feeCents: Long = when {
            feeRaw.isEmpty() -> 0L
            feeRaw.contains('.') -> ((feeRaw.toDoubleOrNull() ?: 0.0) * 100.0).toLong()
            else -> feeRaw.toLongOrNull() ?: 0L
        }
        val transStatus = json.optInt("trans_status", -1)
        if (feeCents <= 0L && transStatus < 0) {
            return null
        }

        val hasIsPayer = json.has("is_payer")
        val isPayer = json.optBoolean("is_payer", false)
        val statusName = json.optString("trans_status_name").ifBlank { json.optString("status_desc") }
        val isPending = transStatus == 2000 || statusName.contains("待")
        // 3. Do NOT pop up on unaccepted incoming transfer detail queries ("待你收款")
        if (isPending) {
            return null
        }

        val isAcceptConfirm = !hasIsPayer && json.has("payer") && json.has("receiver") && feeCents > 0L
        val rawName = if (isPayer) json.optString("receiver_name") else json.optString("payer_name")
        val chatUser = WeChatRuntimeCache.resolveUser(rawName)
        val payTools = WeChatRuntimeCache.getPayTools()
        val direction = when {
            isAcceptConfirm -> "微信转账已收款"
            !hasIsPayer -> "微信转账"
            isPayer -> "微信转账转出"
            else -> "微信转账已收款"
        }
        val amountStr = if (feeCents > 0L) {
            String.format(java.util.Locale.US, "¥%.2f", feeCents / 100.0)
        } else {
            ""
        }
        return buildString {
            append("[WECHAT_REMIT $cls")
            if (chatUser.isNotEmpty()) append(" user=$chatUser")
            if (payTools.isNotEmpty()) append(" payTools=$payTools")
            append("]\n")
            append(direction)
            if (amountStr.isNotEmpty()) append(" | $amountStr")
            if (statusName.isNotEmpty()) append(" | $statusName")
            if (chatUser.isNotEmpty()) append(" | 对方:$chatUser")
            if (payTools.isNotEmpty()) append(" | 方式:$payTools")
            append("\n")
            append(json.toString().take(MAX_RAW_LEN))
        }
    }

    private fun findFieldHierarchy(clazz: Class<*>, fieldName: String): java.lang.reflect.Field? {
        var cur: Class<*>? = clazz
        while (cur != null && cur != Any::class.java) {
            val field = runCatching { cur.getDeclaredField(fieldName) }.getOrNull()
            if (field != null) {
                field.isAccessible = true
                return field
            }
            cur = cur.superclass
        }
        return null
    }

    private fun dispatchToIngest(source: String, rawText: String) {
        val app = application ?: resolveCurrentApplication() ?: return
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
        const val MAX_RAW_LEN = 6000
        val INGEST_URI: Uri = Uri.parse("content://com.lspledger.app.ingest")
    }
}
