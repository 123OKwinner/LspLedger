package com.lspledger.app.sync

import android.app.job.JobParameters
import android.app.job.JobService
import android.util.Log
import com.lspledger.app.data.AppLogStore
import com.lspledger.app.data.AppPreferences
import com.lspledger.app.data.LedgerRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * System-managed JobService for WebDAV encrypted backup sync.
 * Survives process freeze/kill after FloatingConfirmService closes and automatically
 * waits for network availability with exponential backoff retry.
 */
class WebDavSyncJobService : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var runningJob: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val appCtx = applicationContext
        val prefs = AppPreferences(appCtx)
        val cfg = prefs.webDavConfig.value
        if (!cfg.isConfigured || cfg.encryptPassword.isBlank()) {
            prefs.setPendingWebDavSync(false)
            return false
        }

        runningJob = scope.launch {
            var needsReschedule = false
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
                        prefs.setPendingWebDavSync(false)
                        AppLogStore.log(appCtx, "WebDAV", "自动同步成功 (${enc.size} 字节)")
                    }
                    is SyncResult.Failure -> {
                        AppLogStore.log(appCtx, "WebDAV", "自动同步失败：${res.message}")
                        // Retry on transient network/5xx failures; don't spin on 401/403 auth errors
                        needsReschedule = !res.message.contains("401") && !res.message.contains("403")
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "event=job_sync_err err=${t.message}")
                needsReschedule = true
            } finally {
                jobFinished(params, needsReschedule)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        runningJob?.cancel()
        return true // Reschedule if system preempted us before finishing
    }

    companion object {
        private const val TAG = "LspLedgerWebDav"
        const val JOB_ID = 9042
    }
}
