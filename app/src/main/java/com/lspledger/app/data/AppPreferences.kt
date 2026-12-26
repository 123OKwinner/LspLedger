package com.lspledger.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

object LedgerEventBus {
    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val changes: SharedFlow<Unit> = _changes.asSharedFlow()

    fun notifyChanged() {
        _changes.tryEmit(Unit)
    }
}

class AppPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("lspledger_prefs", Context.MODE_PRIVATE)

    private val _silentAutoRecord = MutableStateFlow(prefs.getBoolean(KEY_SILENT_AUTO, true))
    val silentAutoRecord: StateFlow<Boolean> = _silentAutoRecord.asStateFlow()

    fun setSilentAutoRecord(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SILENT_AUTO, enabled).apply()
        _silentAutoRecord.value = enabled
    }

    fun isSilentAutoRecordEnabled(): Boolean = prefs.getBoolean(KEY_SILENT_AUTO, true)

    companion object {
        private const val KEY_SILENT_AUTO = "silent_auto_record"
        const val HIGH_CONFIDENCE_THRESHOLD = 0.85f
    }
}
