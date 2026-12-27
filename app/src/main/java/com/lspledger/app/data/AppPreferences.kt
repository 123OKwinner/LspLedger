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
    val apiKey: String = "",
    val customHabitPrompt: String = ""
) {
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && model.isNotBlank() && apiKey.isNotBlank()
}

enum class LocalAiBackend(val code: Int, val label: String) {
    PLAN_B_SEMANTIC(0, "方案 A · BGE"),
    PLAN_C_SLM(1, "方案 B · 0.5B"),
    PLAN_D_QWEN_1_5B(2, "方案 C · 1.5B");

    companion object {
        fun fromCode(code: Int): LocalAiBackend =
            entries.firstOrNull { it.code == code } ?: PLAN_B_SEMANTIC
    }
}

enum class WebDavSyncInterval(val code: Int, val label: String) {
    MANUAL(0, "仅手动"),
    ON_CHANGE(1, "记账即同步"),
    DAILY(2, "每天"),
    WEEKLY(3, "每周");

    companion object {
        fun fromCode(code: Int): WebDavSyncInterval =
            entries.firstOrNull { it.code == code } ?: MANUAL
    }
}

data class WebDavConfig(
    val url: String = "https://dav.jianguoyun.com/dav/LspLedger/",
    val username: String = "",
    val password: String = "",
    val encryptPassword: String = ""
) {
    val isConfigured: Boolean
        get() = url.isNotBlank() && username.isNotBlank() && password.isNotBlank()
}

class AppPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("lspledger_prefs", Context.MODE_PRIVATE)

    private val _silentAutoRecord = MutableStateFlow(prefs.getBoolean(KEY_SILENT_AUTO, true))
    val silentAutoRecord: StateFlow<Boolean> = _silentAutoRecord.asStateFlow()

    private val _overlayOpaque = MutableStateFlow(prefs.getBoolean(KEY_OVERLAY_OPAQUE, true))
    val overlayOpaque: StateFlow<Boolean> = _overlayOpaque.asStateFlow()

    private val _localSlmEnabled = MutableStateFlow(prefs.getBoolean(KEY_LOCAL_SLM_ENABLED, true))
    val localSlmEnabled: StateFlow<Boolean> = _localSlmEnabled.asStateFlow()

    private val _slmPriorityFirst = MutableStateFlow(prefs.getBoolean(KEY_SLM_PRIORITY_FIRST, true))
    val slmPriorityFirst: StateFlow<Boolean> = _slmPriorityFirst.asStateFlow()

    private val _localAiBackend = MutableStateFlow(
        LocalAiBackend.fromCode(prefs.getInt(KEY_LOCAL_AI_BACKEND, LocalAiBackend.PLAN_B_SEMANTIC.code))
    )
    val localAiBackend: StateFlow<LocalAiBackend> = _localAiBackend.asStateFlow()

    private val _aiConfig = MutableStateFlow(loadAiConfig())
    val aiConfig: StateFlow<AiConfig> = _aiConfig.asStateFlow()

    private val _webDavConfig = MutableStateFlow(loadWebDavConfig())
    val webDavConfig: StateFlow<WebDavConfig> = _webDavConfig.asStateFlow()

    private val _webDavSyncInterval = MutableStateFlow(
        WebDavSyncInterval.fromCode(prefs.getInt(KEY_WEBDAV_SYNC_INTERVAL, WebDavSyncInterval.MANUAL.code))
    )
    val webDavSyncInterval: StateFlow<WebDavSyncInterval> = _webDavSyncInterval.asStateFlow()

    private val _lastWebDavSyncAt = MutableStateFlow(prefs.getLong(KEY_LAST_WEBDAV_SYNC_AT, 0L))
    val lastWebDavSyncAt: StateFlow<Long> = _lastWebDavSyncAt.asStateFlow()

    fun setSilentAutoRecord(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SILENT_AUTO, enabled).apply()
        _silentAutoRecord.value = enabled
    }

    fun isSilentAutoRecordEnabled(): Boolean = prefs.getBoolean(KEY_SILENT_AUTO, true)

    fun setOverlayOpaque(opaque: Boolean) {
        prefs.edit().putBoolean(KEY_OVERLAY_OPAQUE, opaque).apply()
        _overlayOpaque.value = opaque
    }

    fun isOverlayOpaqueEnabled(): Boolean = prefs.getBoolean(KEY_OVERLAY_OPAQUE, true)

    fun setLocalSlmEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LOCAL_SLM_ENABLED, enabled).apply()
        _localSlmEnabled.value = enabled
    }

    fun isLocalSlmEnabled(): Boolean = prefs.getBoolean(KEY_LOCAL_SLM_ENABLED, true)

    fun setSlmPriorityFirst(slmFirst: Boolean) {
        prefs.edit().putBoolean(KEY_SLM_PRIORITY_FIRST, slmFirst).apply()
        _slmPriorityFirst.value = slmFirst
    }

    fun isSlmPriorityFirst(): Boolean = prefs.getBoolean(KEY_SLM_PRIORITY_FIRST, true)

    fun setLocalAiBackend(backend: LocalAiBackend) {
        prefs.edit().putInt(KEY_LOCAL_AI_BACKEND, backend.code).apply()
        _localAiBackend.value = backend
    }

    fun getLocalAiBackend(): LocalAiBackend =
        LocalAiBackend.fromCode(prefs.getInt(KEY_LOCAL_AI_BACKEND, LocalAiBackend.PLAN_B_SEMANTIC.code))

    fun saveAiConfig(baseUrl: String, model: String, apiKey: String, customHabitPrompt: String = "") {
        val cleanedUrl = baseUrl.trim().trimEnd('/')
        val cleanedModel = model.trim()
        val cleanedKey = apiKey.trim()
        val cleanedHabit = customHabitPrompt.trim()
        prefs.edit()
            .putString(KEY_AI_BASE_URL, cleanedUrl)
            .putString(KEY_AI_MODEL, cleanedModel)
            .putString(KEY_AI_API_KEY, KeystoreSecretBox.encrypt(cleanedKey))
            .putString(KEY_AI_HABIT_PROMPT, cleanedHabit)
            .apply()
        _aiConfig.value = AiConfig(cleanedUrl, cleanedModel, cleanedKey, cleanedHabit)
    }

    private fun loadAiConfig(): AiConfig = AiConfig(
        baseUrl = prefs.getString(KEY_AI_BASE_URL, "https://api.deepseek.com/v1") ?: "https://api.deepseek.com/v1",
        model = prefs.getString(KEY_AI_MODEL, "deepseek-chat") ?: "deepseek-chat",
        apiKey = KeystoreSecretBox.decrypt(prefs.getString(KEY_AI_API_KEY, "") ?: ""),
        customHabitPrompt = prefs.getString(KEY_AI_HABIT_PROMPT, "") ?: ""
    )

    fun saveWebDavConfig(url: String, username: String, password: String, encryptPassword: String) {
        val cleanedUrl = url.trim().let { if (it.endsWith("/")) it else "$it/" }
        val cleanedUser = username.trim()
        val cleanedPass = password.trim()
        val cleanedEncPass = encryptPassword.trim()
        prefs.edit()
            .putString(KEY_WEBDAV_URL, cleanedUrl)
            .putString(KEY_WEBDAV_USER, cleanedUser)
            .putString(KEY_WEBDAV_PASS, KeystoreSecretBox.encrypt(cleanedPass))
            .putString(KEY_BACKUP_ENC_PASS, KeystoreSecretBox.encrypt(cleanedEncPass))
            .apply()
        _webDavConfig.value = WebDavConfig(cleanedUrl, cleanedUser, cleanedPass, cleanedEncPass)
    }

    private fun loadWebDavConfig(): WebDavConfig = WebDavConfig(
        url = prefs.getString(KEY_WEBDAV_URL, "https://dav.jianguoyun.com/dav/LspLedger/") ?: "https://dav.jianguoyun.com/dav/LspLedger/",
        username = prefs.getString(KEY_WEBDAV_USER, "") ?: "",
        password = KeystoreSecretBox.decrypt(prefs.getString(KEY_WEBDAV_PASS, "") ?: ""),
        encryptPassword = KeystoreSecretBox.decrypt(prefs.getString(KEY_BACKUP_ENC_PASS, "") ?: "")
    )

    fun setWebDavSyncInterval(interval: WebDavSyncInterval) {
        prefs.edit().putInt(KEY_WEBDAV_SYNC_INTERVAL, interval.code).apply()
        _webDavSyncInterval.value = interval
    }

    fun getWebDavSyncInterval(): WebDavSyncInterval =
        WebDavSyncInterval.fromCode(prefs.getInt(KEY_WEBDAV_SYNC_INTERVAL, WebDavSyncInterval.MANUAL.code))

    fun setLastWebDavSyncAt(timestampMs: Long) {
        prefs.edit().putLong(KEY_LAST_WEBDAV_SYNC_AT, timestampMs).apply()
        _lastWebDavSyncAt.value = timestampMs
    }

    fun getLastWebDavSyncAt(): Long = prefs.getLong(KEY_LAST_WEBDAV_SYNC_AT, 0L)

    fun setPendingWebDavSync(pending: Boolean) {
        prefs.edit().putBoolean(KEY_PENDING_WEBDAV_SYNC, pending).apply()
    }

    fun hasPendingWebDavSync(): Boolean = prefs.getBoolean(KEY_PENDING_WEBDAV_SYNC, false)

    companion object {
        private const val KEY_SILENT_AUTO = "silent_auto_record"
        private const val KEY_OVERLAY_OPAQUE = "overlay_opaque"
        private const val KEY_LOCAL_SLM_ENABLED = "local_slm_enabled"
        private const val KEY_SLM_PRIORITY_FIRST = "slm_priority_first"
        private const val KEY_LOCAL_AI_BACKEND = "local_ai_backend"
        private const val KEY_AI_BASE_URL = "ai_base_url"
        private const val KEY_AI_MODEL = "ai_model"
        private const val KEY_AI_API_KEY = "ai_api_key"
        private const val KEY_AI_HABIT_PROMPT = "ai_habit_prompt"
        private const val KEY_WEBDAV_URL = "webdav_url"
        private const val KEY_WEBDAV_USER = "webdav_user"
        private const val KEY_WEBDAV_PASS = "webdav_pass"
        private const val KEY_BACKUP_ENC_PASS = "backup_enc_pass"
        private const val KEY_WEBDAV_SYNC_INTERVAL = "webdav_sync_interval"
        private const val KEY_LAST_WEBDAV_SYNC_AT = "last_webdav_sync_at"
        private const val KEY_PENDING_WEBDAV_SYNC = "pending_webdav_sync"
        const val HIGH_CONFIDENCE_THRESHOLD = 0.85f
    }
}
