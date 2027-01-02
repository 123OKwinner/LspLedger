package com.lspledger.app.ipc

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import java.util.concurrent.Executors

/**
 * Fallback broadcast entrypoint for bill ingestion when HyperOS/ROM chain-start policies
 * block cross-process ContentProvider resolution while LspLedger is cold-stopped.
 */
class BillIngestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_INGEST_BILL) return
        val source = intent.getStringExtra(BillIngestProvider.KEY_SOURCE)?.ifBlank { "UNKNOWN" } ?: "UNKNOWN"
        val rawText = intent.getStringExtra(BillIngestProvider.KEY_RAW_TEXT)?.trim().orEmpty()
        val callerPkg = intent.getStringExtra("caller_pkg").orEmpty()
        if (rawText.isEmpty() || callerPkg !in ALLOWED_CALLERS) {
            Log.w(TAG, "event=broadcast_ingest_rejected caller=$callerPkg")
            return
        }

        val pending = goAsync()
        val appCtx = context.applicationContext
        executor.execute {
            try {
                val bundle = Bundle().apply {
                    putString(BillIngestProvider.KEY_SOURCE, source)
                    putString(BillIngestProvider.KEY_RAW_TEXT, rawText)
                }
                val reply = appCtx.contentResolver.call(
                    BillIngestProvider.CONTENT_URI,
                    BillIngestProvider.METHOD_INGEST_BILL,
                    null,
                    bundle
                )
                Log.i(TAG, "event=broadcast_ingest_done source=$source status=${reply?.getString(BillIngestProvider.KEY_STATUS)}")
            } catch (t: Throwable) {
                Log.w(TAG, "event=broadcast_ingest_failed source=$source", t)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "LspLedgerIngest"
        const val ACTION_INGEST_BILL = "com.lspledger.app.ACTION_INGEST_BILL"
        private val executor = Executors.newSingleThreadExecutor()
        private val ALLOWED_CALLERS = setOf(
            "com.lspledger.app",
            "com.tencent.mm",
            "com.eg.android.AlipayGphone",
            "com.unionpay",
            "com.android.mms",
            "com.google.android.apps.messaging",
            "com.samsung.android.messaging"
        )
    }
}
