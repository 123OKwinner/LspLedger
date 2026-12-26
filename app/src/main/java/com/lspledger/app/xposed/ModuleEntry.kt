package com.lspledger.app.xposed

import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.util.concurrent.ConcurrentHashMap

/**
 * Modern Xposed API (libxposed API 102) entrypoint for LspLedger.
 *
 * Routes each supported payment app to its dedicated core payment hook strategy:
 * - WeChat: WCDB SQLiteDatabase.insertWithOnConflict (message & AppMessage tables) + Notification fallback
 * - Alipay: SyncMessage.getData() long-link message box + Notification fallback
 * - UnionPay: NotificationHookStrategy
 */
class ModuleEntry : XposedModule() {

    private val installedPackages = ConcurrentHashMap.newKeySet<String>()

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
                    val wcdbOk = WeChatDatabaseHookStrategy(this, param.classLoader).install()
                    val apkPath = param.applicationInfo.sourceDir
                    if (!apkPath.isNullOrBlank()) {
                        WeChatNetSceneHookStrategy(this, param.classLoader, apkPath).installAsync()
                    }
                    NotificationHookStrategy(this, sourceTag).install()
                    log(Log.INFO, TAG, "event=wechat_hooks_ready wcdb=$wcdbOk")
                }
                PKG_ALIPAY -> {
                    val syncOk = AlipaySyncHookStrategy(this, param.classLoader).install()
                    NotificationHookStrategy(this, sourceTag).install()
                    log(Log.INFO, TAG, "event=alipay_hooks_ready syncMessage=$syncOk")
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

    private companion object {
        const val TAG = "LspLedgerXposed"
        const val PKG_WECHAT = "com.tencent.mm"
        const val PKG_ALIPAY = "com.eg.android.AlipayGphone"
        val SUPPORTED_PACKAGES = mapOf(
            PKG_WECHAT to "WECHAT",
            PKG_ALIPAY to "ALIPAY",
            "com.unionpay" to "UNIONPAY"
        )
    }
}
