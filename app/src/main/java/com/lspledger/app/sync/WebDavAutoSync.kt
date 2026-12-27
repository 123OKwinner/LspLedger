package com.lspledger.app.sync

import android.content.Context
import android.util.Log
import com.lspledger.app.data.AppPreferences
import com.lspledger.app.data.LedgerRepository
import com.lspledger.app.data.WebDavSyncInterval
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Lightweight debounced background WebDAV auto-sync manager.
 * Runs completely off the main thread so recording a bill never stutters.
 */
object WebDavAutoSync {
    private const val TAG = "LspLedgerWebDav"
    private const val DEBOUNCE_MS = 5_000L
    private const val DAY_MS = 24L * 60L * 60L * 1000L
    private const val WEEK_MS = 7L * DAY_MS

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var pendingJob: Job? = null

    fun scheduleOnDataChanged(context: Context) {
        val appCtx = context.applicationContext
        val prefs = AppPreferences(appCtx)
        val interval = prefs.getWebDavSyncInterval()
        if (interval != WebDavSyncInterval.ON_CHANGE) return
        val cfg = prefs.webDavConfig.value
        if (!cfg.isConfigured || cfg.encryptPassword.isBlank()) return

        pendingJob?.cancel()
        pendingJob = scope.launch {
            delay(DEBOUNCE_MS)
            performSilentUpload(appCtx, prefs)
        }
    }

    fun checkPeriodicSync(context: Context) {
        val appCtx = context.applicationContext
        val prefs = AppPreferences(appCtx)
        val interval = prefs.getWebDavSyncInterval()
        val thresholdMs = when (interval) {
            WebDavSyncInterval.DAILY -> DAY_MS
            WebDavSyncInterval.WEEKLY -> WEEK_MS
            else -> return
        }
        val cfg = prefs.webDavConfig.value
        if (!cfg.isConfigured || cfg.encryptPassword.isBlank()) return

        val lastSync = prefs.getLastWebDavSyncAt()
        if (System.currentTimeMillis() - lastSync < thresholdMs) return

        scope.launch {
            performSilentUpload(appCtx, prefs)
        }
    }

    private suspend fun performSilentUpload(appCtx: Context, prefs: AppPreferences) {
        val cfg = prefs.webDavConfig.value
        if (!cfg.isConfigured || cfg.encryptPassword.isBlank()) return
        try {
            val repo = LedgerRepository(appCtx)
            val cats = repo.queryCategoriesSync()
            val txs = repo.queryTransactionsSync()
            val rules = repo.queryCustomRulesSync()
            val json = BillTransferManager.exportFullSnapshotJson(cats, txs, rules)
            val enc = BackupCrypto.encrypt(json, cfg.encryptPassword)
            when (val res = WebDavSyncClient.uploadBackup(cfg, enc)) {
                is SyncResult.Success -> {
                    prefs.setLastWebDavSyncAt(System.currentTimeMillis())
                    Log.i(TAG, "event=auto_sync_ok bytes=${enc.size}")
                }
                is SyncResult.Failure -> {
                    Log.w(TAG, "event=auto_sync_fail msg=${res.message}")
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "event=auto_sync_err err=${t.message}")
        }
    }
}
