package com.lspledger.app.sync

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.util.Log
import com.lspledger.app.data.AppPreferences
import com.lspledger.app.data.WebDavSyncInterval

/**
 * Reliable background WebDAV auto-sync coordinator backed by Android JobScheduler.
 * Unlike in-memory coroutines (which HyperOS freezes as soon as FloatingConfirmService closes),
 * JobScheduler guarantees delivery with network constraints and automatic retry.
 */
object WebDavAutoSync {
    private const val TAG = "LspLedgerWebDav"
    private const val DAY_MS = 24L * 60L * 60L * 1000L
    private const val WEEK_MS = 7L * DAY_MS

    fun scheduleOnDataChanged(context: Context) {
        val appCtx = context.applicationContext
        val prefs = AppPreferences(appCtx)
        val interval = prefs.getWebDavSyncInterval()
        if (interval != WebDavSyncInterval.ON_CHANGE) return
        val cfg = prefs.webDavConfig.value
        if (!cfg.isConfigured || cfg.encryptPassword.isBlank()) return

        prefs.setPendingWebDavSync(true)
        enqueueJob(appCtx, minLatencyMs = 2_000L)
    }

    fun checkPeriodicSync(context: Context) {
        val appCtx = context.applicationContext
        val prefs = AppPreferences(appCtx)
        val cfg = prefs.webDavConfig.value
        if (!cfg.isConfigured || cfg.encryptPassword.isBlank()) return

        // Flush any interrupted upload from an earlier session
        if (prefs.hasPendingWebDavSync()) {
            enqueueJob(appCtx, minLatencyMs = 1_000L)
            return
        }

        val interval = prefs.getWebDavSyncInterval()
        val thresholdMs = when (interval) {
            WebDavSyncInterval.DAILY -> DAY_MS
            WebDavSyncInterval.WEEKLY -> WEEK_MS
            else -> return
        }
        val lastSync = prefs.getLastWebDavSyncAt()
        if (System.currentTimeMillis() - lastSync >= thresholdMs) {
            prefs.setPendingWebDavSync(true)
            enqueueJob(appCtx, minLatencyMs = 1_500L)
        }
    }

    private fun enqueueJob(context: Context, minLatencyMs: Long) {
        try {
            val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            val component = ComponentName(context, WebDavSyncJobService::class.java)
            val info = JobInfo.Builder(WebDavSyncJobService.JOB_ID, component)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(minLatencyMs)
                .setOverrideDeadline(minLatencyMs + 60_000L)
                .setBackoffCriteria(15_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build()
            scheduler.schedule(info)
            Log.i(TAG, "event=job_scheduled latencyMs=$minLatencyMs")
        } catch (t: Throwable) {
            Log.w(TAG, "event=job_schedule_err err=${t.message}")
        }
    }
}
