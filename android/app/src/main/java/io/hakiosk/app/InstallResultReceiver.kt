package io.hakiosk.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        Log.i("Updater", "install status $status $message")
        if (status != PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Bus.pendingInstall.value = null
            Launcher.cancelUpdateConfirm(context)
        }
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // The kiosk screen shows it when it is in front (it leaves screen pinning first, else
                // Android blocks the dialog). Wake the screen and bring the kiosk to the front.
                Bus.pendingInstall.value = confirm
                Bus.updateStatus.value = "waiting_for_user"
                Bus.noteActivity("ha")
                Bus.ui.tryEmit(UiCommand.ScreenOn)
                Launcher.bringToFront(context)
                // Also a notification, so it can be confirmed when the kiosk is not in front.
                if (!Foreground.visible) Launcher.notifyUpdateConfirm(context, confirm)
                return
            }
            PackageInstaller.STATUS_SUCCESS -> Bus.updateStatus.value = "installed"
            PackageInstaller.STATUS_FAILURE_ABORTED -> Bus.updateStatus.value = "cancelled"
            PackageInstaller.STATUS_FAILURE_STORAGE -> Bus.updateStatus.value = "failed: te weinig opslagruimte"
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                Bus.updateStatus.value = "failed: conflict met de geïnstalleerde app (andere sleutel?)"
            else -> Bus.updateStatus.value = "failed: ${message ?: "status $status"}"
        }
    }
}
