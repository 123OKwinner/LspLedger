package com.lspledger.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.lspledger.app.data.AppLogStore
import com.lspledger.app.data.AppPreferences
import com.lspledger.app.sync.WebDavAutoSync

/**
 * Restores pending background sync jobs and wakes app state cleanly after device reboot.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            action != "android.intent.action.QUICKBOOT_POWERON"
        ) {
            return
        }
        val prefs = AppPreferences(context)
        if (!prefs.isBootAutoStartEnabled()) return
        AppLogStore.log(context, "BOOT", "Boot auto-start initialized ($action)")
        WebDavAutoSync.checkPeriodicSync(context)
    }
}
