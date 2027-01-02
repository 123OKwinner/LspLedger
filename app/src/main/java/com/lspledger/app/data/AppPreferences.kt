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
    PLAN_A_BGE(0, "轻量语义"),
    PLAN_B_QWEN_1_5B(1, "1.5B"),
    PLAN_C_QWEN_3B(2, "3B"),
    PLAN_D_LEDGER_0_5B(3, "特化 0.5B");

    companion object {
        fun fromCode(code: Int): LocalAiBackend =
            entries.firstOrNull { it.code == code } ?: PLAN_A_BGE
    }
}

enum class WebDavSyncInterval(val code: Int, val label: String) {
    MANUAL(0, "仅手动"),
    ON_CHANGE(1, "记账即同步");

    companion object {
        fun fromCode(code: Int): WebDavSyncInterval =
            if (code == 0) MANUAL else ON_CHANGE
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

    private val _overlayOpaque = MutableStateFlow(prefs.getBoolean(KEY_OVERLAY_OPAQUE, true))
    val overlayOpaque: StateFlow<Boolean> = _overlayOpaque.asStateFlow()

    private val _localSlmEnabled = MutableStateFlow(prefs.getBoolean(KEY_LOCAL_SLM_ENABLED, true))
    val localSlmEnabled: StateFlow<Boolean> = _localSlmEnabled.asStateFlow()

    private val _localAiBackend = MutableStateFlow(
        LocalAiBackend.fromCode(prefs.getInt(KEY_LOCAL_AI_BACKEND, LocalAiBackend.PLAN_A_BGE.code))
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

    private val _onboardingCompleted = MutableStateFlow(prefs.getBoolean(KEY_ONBOARDING_DONE, false))
    val onboardingCompleted: StateFlow<Boolean> = _onboardingCompleted.asStateFlow()

    private val _autoRecordToastOnly = MutableStateFlow(prefs.getBoolean(KEY_AUTO_RECORD_TOAST_ONLY, false))
    val autoRecordToastOnly: StateFlow<Boolean> = _autoRecordToastOnly.asStateFlow()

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

    fun setLocalAiBackend(backend: LocalAiBackend) {
        prefs.edit().putInt(KEY_LOCAL_AI_BACKEND, backend.code).apply()
        _localAiBackend.value = backend
    }

    fun getLocalAiBackend(): LocalAiBackend =
        LocalAiBackend.fromCode(prefs.getInt(KEY_LOCAL_AI_BACKEND, LocalAiBackend.PLAN_A_BGE.code))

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

    fun setOnboardingCompleted(done: Boolean) {
        prefs.edit().putBoolean(KEY_ONBOARDING_DONE, done).apply()
        _onboardingCompleted.value = done
    }

    fun setAutoRecordToastOnly(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_RECORD_TOAST_ONLY, enabled).apply()
        _autoRecordToastOnly.value = enabled
    }

    fun isAutoRecordToastOnly(): Boolean = prefs.getBoolean(KEY_AUTO_RECORD_TOAST_ONLY, false)

    fun isBootAutoStartEnabled(): Boolean = prefs.getBoolean(KEY_BOOT_AUTO_START, true)

    fun setBootAutoStartEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BOOT_AUTO_START, enabled).apply()
    }

    fun isRootSetupGranted(): Boolean = prefs.getBoolean(KEY_ROOT_SETUP_GRANTED, false)

    fun setRootSetupGranted(granted: Boolean) {
        prefs.edit().putBoolean(KEY_ROOT_SETUP_GRANTED, granted).apply()
    }

    fun isAutoCheckUpdateEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_CHECK_UPDATE, true)

    fun setAutoCheckUpdateEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_CHECK_UPDATE, enabled).apply()
    }

    fun getLastUpdateCheckAt(): Long = prefs.getLong(KEY_LAST_UPDATE_CHECK_AT, 0L)

    fun setLastUpdateCheckAt(timestampMs: Long) {
        prefs.edit().putLong(KEY_LAST_UPDATE_CHECK_AT, timestampMs).apply()
    }

    fun getInstalledModel05bUpdatedAt(): String = prefs.getString(KEY_MODEL_05B_UPDATED_AT, "") ?: ""

    fun setInstalledModel05bUpdatedAt(updatedAt: String) {
        prefs.edit().putString(KEY_MODEL_05B_UPDATED_AT, updatedAt).apply()
    }

    companion object {
        private const val KEY_OVERLAY_OPAQUE = "overlay_opaque"
        private const val KEY_LOCAL_SLM_ENABLED = "local_slm_enabled"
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
        private const val KEY_ONBOARDING_DONE = "onboarding_done"
        private const val KEY_AUTO_RECORD_TOAST_ONLY = "auto_record_toast_only"
        private const val KEY_BOOT_AUTO_START = "boot_auto_start_enabled"
        private const val KEY_ROOT_SETUP_GRANTED = "root_setup_granted"
        private const val KEY_AUTO_CHECK_UPDATE = "auto_check_update"
        private const val KEY_LAST_UPDATE_CHECK_AT = "last_update_check_at"
        private const val KEY_MODEL_05B_UPDATED_AT = "ledger_0_5b_updated_at"
    }
}
