package io.hakiosk.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Opens the kiosk after a reboot or an app update. Android only allows this when the app is
 *  device owner, the home screen, or may draw over other apps; otherwise it is skipped. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (!Prefs(context).paired) return
        runCatching {
            context.startActivity(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
