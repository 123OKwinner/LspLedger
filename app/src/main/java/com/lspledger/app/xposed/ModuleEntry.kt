package com.lspledger.app.xposed

import android.app.Application
import android.app.Instrumentation
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Modern Xposed API (libxposed API 102) entrypoint for LspLedger.
 *
 * Routes each supported payment app to its dedicated core payment hook strategy:
 * - WeChat: waits for `Instrumentation.callApplicationOnCreate` so Tinker finishes swapping
 *   `Application.classLoader`, then hooks WCDB + PayTools/WebView + DexKit NetScenes, plus
 *   immediate Notification fallback.
 * - Alipay: SyncMessage.getData() long-link message box + Notification fallback
 * - UnionPay: NotificationHookStrategy
 */
class ModuleEntry : XposedModule() {

    private val installedPackages = ConcurrentHashMap.newKeySet<String>()
    private val wechatRuntimeInstalled = AtomicBoolean(false)

    @Volatile
    private var loadedProcess: String? = null

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        loadedProcess = param.processName
        log(
            Log.INFO,
            TAG,
            "event=module_loaded process=${param.processName} api=${getApiVersion()} framework=${getFrameworkName()}"
        )
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        val pkg = param.packageName
        val proc = loadedProcess ?: return
        val sourceTag = SUPPORTED_PACKAGES[pkg] ?: return

        if (pkg != proc) {
            log(Log.DEBUG, TAG, "event=skip_sub_process package=$pkg process=$proc")
            return
        }
        if (!installedPackages.add(pkg)) {
            log(Log.INFO, TAG, "event=install_skipped package=$pkg reason=already_installed")
            return
        }

        try {
            when (pkg) {
                PKG_WECHAT -> {
                    NotificationHookStrategy(this, sourceTag).install()
                    val apkPath = param.applicationInfo.sourceDir.orEmpty()
                    installWeChatAfterTinker(param.classLoader, apkPath)
                }
                PKG_ALIPAY -> {
                    val syncOk = AlipaySyncHookStrategy(this, param.classLoader).install()
                    NotificationHookStrategy(this, sourceTag).install()
                    log(Log.INFO, TAG, "event=alipay_hooks_ready syncMessage=$syncOk")
                }
                PKG_SMS_MMS, PKG_SMS_GOOGLE, PKG_SMS_SAMSUNG -> {
                    SmsHookStrategy(this).install()
                    log(Log.INFO, TAG, "event=sms_hooks_ready package=$pkg")
                }
                else -> {
                    NotificationHookStrategy(this, sourceTag).install()
                    log(Log.INFO, TAG, "event=generic_hooks_ready package=$pkg source=$sourceTag")
                }
            }
        } catch (t: Throwable) {
            installedPackages.remove(pkg)
            log(Log.ERROR, TAG, "event=install_failed package=$pkg process=$proc", t)
        }
    }

    /**
     * WeChat uses Tencent Tinker (`TinkerApplication`), which replaces `LoadedApk.mClassLoader`
     * with a Tinker ClassLoader backed by `tinker_classN.apk` during `attachBaseContext`.
     * Hooking `Instrumentation.callApplicationOnCreate` ensures all WeChat hooks bind to the
     * active post-Tinker runtime ClassLoader instead of the stale pre-Tinker base ClassLoader.
     */
    private fun installWeChatAfterTinker(baseClassLoader: ClassLoader, apkPath: String) {
        val callAppOnCreate = runCatching {
            Instrumentation::class.java.getDeclaredMethod(
                "callApplicationOnCreate",
                Application::class.java
            )
        }.getOrNull()

        if (callAppOnCreate != null) {
            callAppOnCreate.isAccessible = true
            hook(callAppOnCreate)
                .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                .intercept { chain ->
                    val res = chain.proceed()
                    val app = chain.args.getOrNull(0) as? Application
                    if (app != null) {
                        installWeChatRuntimeHooks(app, baseClassLoader, apkPath)
                    }
                    res
                }
            log(Log.INFO, TAG, "event=wechat_tinker_gate_installed")
        }

        // Fallback if Application was already created before onPackageReady
        val existingApp = resolveCurrentApplication()
        if (existingApp != null) {
            installWeChatRuntimeHooks(existingApp, baseClassLoader, apkPath)
        } else if (callAppOnCreate == null) {
            installWeChatRuntimeHooks(null, baseClassLoader, apkPath)
        }
    }

    private fun installWeChatRuntimeHooks(
        app: Application?,
        baseClassLoader: ClassLoader,
        apkPath: String
    ) {
        if (!wechatRuntimeInstalled.compareAndSet(false, true)) return

        val runtimeClassLoader = app?.classLoader ?: baseClassLoader
        val swapped = runtimeClassLoader !== baseClassLoader
        log(
            Log.INFO,
            TAG,
            "event=wechat_runtime_cl_ready app=${app?.javaClass?.name} cl=${runtimeClassLoader.javaClass.name} swapped=$swapped"
        )

        val wcdbOk = WeChatDatabaseHookStrategy(this, runtimeClassLoader, app).install()
        val (payToolsOk, webViewOk) = WeChatPayContextHookStrategy(this, runtimeClassLoader, app).install()
        if (apkPath.isNotBlank()) {
            WeChatNetSceneHookStrategy(this, runtimeClassLoader, app, apkPath).installAsync()
        }
        log(
            Log.INFO,
            TAG,
            "event=wechat_hooks_ready wcdb=$wcdbOk payTools=$payToolsOk webView=$webViewOk swapped=$swapped"
        )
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
        const val PKG_WECHAT = "com.tencent.mm"
        const val PKG_ALIPAY = "com.eg.android.AlipayGphone"
        const val PKG_SMS_MMS = "com.android.mms"
        const val PKG_SMS_GOOGLE = "com.google.android.apps.messaging"
        const val PKG_SMS_SAMSUNG = "com.samsung.android.messaging"
        val SUPPORTED_PACKAGES = mapOf(
            PKG_WECHAT to "WECHAT",
            PKG_ALIPAY to "ALIPAY",
            "com.unionpay" to "UNIONPAY",
            PKG_SMS_MMS to "SMS",
            PKG_SMS_GOOGLE to "SMS",
            PKG_SMS_SAMSUNG to "SMS"
        )
    }
}
