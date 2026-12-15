package io.hakiosk.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** After a reboot or an app update: connect to HA right away, then open the kiosk
 *  (or show a "tap to open" notification when Android does not allow that). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            intent.action != "android.intent.action.QUICKBOOT_POWERON"
        ) return
        if (!Prefs(context).paired) return
        runCatching { KioskService.start(context) }.onFailure { Log.w("BootReceiver", "service: ${it.message}") }
        Launcher.bringToFront(context)
    }
}
