package com.lspledger.app.xposed

import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.util.concurrent.ConcurrentHashMap

/**
 * Modern Xposed API (libxposed API 102) entrypoint for LspLedger.
 *
 * Keeps a minimal scope (WeChat, Alipay, UnionPay), checks process names explicitly,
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
            NotificationHookStrategy(this, sourceTag).install()
            log(Log.INFO, TAG, "event=hooks_installed package=$pkg source=$sourceTag")
        } catch (t: Throwable) {
            installedPackages.remove(pkg)
            log(Log.ERROR, TAG, "event=install_failed package=$pkg process=$proc", t)
        }
    }

    private companion object {
        const val TAG = "LspLedgerXposed"
        val SUPPORTED_PACKAGES = mapOf(
            "com.tencent.mm" to "WECHAT",
            "com.eg.android.AlipayGphone" to "ALIPAY",
            "com.unionpay" to "UNIONPAY"
        )
    }
}
