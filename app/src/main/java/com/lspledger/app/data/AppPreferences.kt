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

data class AiConfig(
    val baseUrl: String = "https://api.deepseek.com/v1",
    val model: String = "deepseek-chat",
    val apiKey: String = ""
) {
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && model.isNotBlank() && apiKey.isNotBlank()
}

class AppPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("lspledger_prefs", Context.MODE_PRIVATE)

    private val _silentAutoRecord = MutableStateFlow(prefs.getBoolean(KEY_SILENT_AUTO, true))
    val silentAutoRecord: StateFlow<Boolean> = _silentAutoRecord.asStateFlow()

    private val _aiConfig = MutableStateFlow(loadAiConfig())
    val aiConfig: StateFlow<AiConfig> = _aiConfig.asStateFlow()

    fun setSilentAutoRecord(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SILENT_AUTO, enabled).apply()
        _silentAutoRecord.value = enabled
    }

    fun isSilentAutoRecordEnabled(): Boolean = prefs.getBoolean(KEY_SILENT_AUTO, true)

    fun saveAiConfig(baseUrl: String, model: String, apiKey: String) {
        val cleanedUrl = baseUrl.trim().trimEnd('/')
        val cleanedModel = model.trim()
        val cleanedKey = apiKey.trim()
        prefs.edit()
            .putString(KEY_AI_BASE_URL, cleanedUrl)
            .putString(KEY_AI_MODEL, cleanedModel)
            .putString(KEY_AI_API_KEY, cleanedKey)
            .apply()
        _aiConfig.value = AiConfig(cleanedUrl, cleanedModel, cleanedKey)
    }

    private fun loadAiConfig(): AiConfig = AiConfig(
        baseUrl = prefs.getString(KEY_AI_BASE_URL, "https://api.deepseek.com/v1") ?: "https://api.deepseek.com/v1",
        model = prefs.getString(KEY_AI_MODEL, "deepseek-chat") ?: "deepseek-chat",
        apiKey = prefs.getString(KEY_AI_API_KEY, "") ?: ""
    )

    companion object {
        private const val KEY_SILENT_AUTO = "silent_auto_record"
        private const val KEY_AI_BASE_URL = "ai_base_url"
        private const val KEY_AI_MODEL = "ai_model"
        private const val KEY_AI_API_KEY = "ai_api_key"
        const val HIGH_CONFIDENCE_THRESHOLD = 0.85f
    }
}
