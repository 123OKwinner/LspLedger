package com.lspledger.app

import android.app.Application
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class XposedStatus(
    val active: Boolean = false,
    val frameworkName: String = "未激活",
    val frameworkVersion: String = "-",
    val apiVersion: Int = 0,
    val scopeCount: Int = 0
)

class LspLedgerApp : Application(), XposedServiceHelper.OnServiceListener {

    override fun onCreate() {
        super.onCreate()
        try {
            XposedServiceHelper.registerListener(this)
        } catch (_: Throwable) {
            // Safe fallback when running outside Xposed environment
        }
    }

    override fun onServiceBind(service: XposedService) {
        xposedService = service
        val scopeSize = try {
            service.scope.size
        } catch (_: Throwable) {
            0
        }
        _xposedStatus.value = XposedStatus(
            active = true,
            frameworkName = service.frameworkName,
            frameworkVersion = "${service.frameworkVersion} (${service.frameworkVersionCode})",
            apiVersion = service.apiVersion,
            scopeCount = scopeSize
        )
    }

    override fun onServiceDied(service: XposedService) {
        xposedService = null
        _xposedStatus.value = XposedStatus()
    }

    companion object {
        @Volatile
        var xposedService: XposedService? = null
            private set

        private val _xposedStatus = MutableStateFlow(XposedStatus())
        val xposedStatus: StateFlow<XposedStatus> = _xposedStatus.asStateFlow()
    }
}
