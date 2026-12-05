package com.mellowtel.sdk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.mellowtel.sdk.consent.ConsentManager
import com.mellowtel.sdk.constants.Constants
import com.mellowtel.sdk.storage.StorageHelper
import com.mellowtel.sdk.util.Logger

/**
 * Brings the node back after a reboot or an app update, both of which kill the service.
 *
 * Only restarts a node the user opted in to and the app left running (start() without a later
 * stop()), so it never turns the node on by itself.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (!shouldRestart(context)) return

        try {
            ContextCompat.startForegroundService(context, Intent(context, MellowtelService::class.java))
            Logger.log("Restarting MellowtelService after $action")
        } catch (e: Exception) {
            // Android 15+ refuses some foreground service types from BOOT_COMPLETED for apps that
            // target it. The node then comes back the next time the app calls start().
            Logger.warn("Could not restart MellowtelService after $action: ${e.message}")
        }
    }

    companion object {
        internal fun shouldRestart(context: Context): Boolean {
            val storage = StorageHelper(context)
            return ConsentManager.isOptedIn(context) &&
                storage.getBoolean(Constants.PREF_SERVICE_ENABLED, false) &&
                storage.getString(Constants.PREF_CONFIG_KEY, "").isNotEmpty()
        }
    }
}
