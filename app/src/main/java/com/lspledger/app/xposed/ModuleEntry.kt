package com.lspledger.app.xposed

import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.util.concurrent.ConcurrentHashMap

/**
 * Modern Xposed API (libxposed API 102) entrypoint for LspLedger.
 *
 * Keeps a minimal scope (WeChat & Alipay), checks process names explicitly,
 * and delegates target-specific hook installation with defensive fallbacks.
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
        if (pkg !in SUPPORTED_PACKAGES) return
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
                PKG_WECHAT -> log(Log.INFO, TAG, "event=ready_for_wechat_hook package=$pkg process=$proc")
                PKG_ALIPAY -> log(Log.INFO, TAG, "event=ready_for_alipay_hook package=$pkg process=$proc")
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
        val SUPPORTED_PACKAGES = setOf(PKG_WECHAT, PKG_ALIPAY)
    }
}
