package com.lspledger.app.xposed

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import io.github.libxposed.api.XposedModule

/**
 * Dual-channel IPC dispatcher from hooked payment/SMS processes to LspLedger:
 * 1. Primary: direct ContentProvider.call() Binder IPC (fastest, prevents HyperOS Greeze freeze).
 * 2. Fallback: explicit Broadcast with FLAG_INCLUDE_STOPPED_PACKAGES when ContentProvider fails
 *    (e.g. HyperOS chain-start / MIUIOP 10008 temporarily blocking cold ContentProvider resolution).
 */
object BillIngestDispatcher {
    private const val TAG = "LspLedgerXposed"
    private const val TARGET_PKG = "com.lspledger.app"
    private const val TARGET_RECEIVER = "com.lspledger.app.ipc.BillIngestReceiver"
    const val ACTION_INGEST_BILL = "com.lspledger.app.ACTION_INGEST_BILL"
    private val INGEST_URI: Uri = Uri.parse("content://com.lspledger.app.ingest")

    fun dispatch(
        module: XposedModule,
        app: Application,
        source: String,
        rawText: String,
        logEvent: String = "bill_dispatched"
    ) {
        try {
            val bundle = Bundle().apply {
                putString("source", source)
                putString("raw_text", rawText)
            }
            val reply = app.contentResolver.call(INGEST_URI, "ingest_bill", null, bundle)
            val status = reply?.getString("status")
            if (status != null) {
                module.log(Log.INFO, TAG, "event=$logEvent source=$source via=provider status=$status")
                return
            }
            module.log(Log.WARN, TAG, "event=${logEvent}_null_reply source=$source falling_back_to_broadcast")
        } catch (t: Throwable) {
            module.log(Log.WARN, TAG, "event=${logEvent}_provider_failed source=$source err=${t.message} falling_back_to_broadcast")
        }

        // Fallback channel: explicit component broadcast with FLAG_INCLUDE_STOPPED_PACKAGES
        try {
            val intent = Intent(ACTION_INGEST_BILL).apply {
                setClassName(TARGET_PKG, TARGET_RECEIVER)
                addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                putExtra("source", source)
                putExtra("raw_text", rawText)
                putExtra("caller_pkg", app.packageName)
            }
            app.sendBroadcast(intent)
            module.log(Log.INFO, TAG, "event=$logEvent source=$source via=broadcast_fallback")
        } catch (t: Throwable) {
            module.log(Log.ERROR, TAG, "event=${logEvent}_all_channels_failed source=$source", t)
        }
    }
}
