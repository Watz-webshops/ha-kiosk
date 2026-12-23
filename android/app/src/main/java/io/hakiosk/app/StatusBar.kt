package io.hakiosk.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/** Kiosk lock: closes the notification shade and quick settings when someone pulls them down
 *  (no wifi, flight mode or settings gear from the kiosk). An overlay over the top edge does not
 *  work on Android 8+: the status bar always lies above other apps' overlays. */
object StatusBar {
    @SuppressLint("WrongConstant", "MissingPermission")
    fun collapse(ctx: Context) {
        val viaService = runCatching {
            val sb = ctx.getSystemService("statusbar") ?: error("no statusbar service")
            sb.javaClass.getMethod("collapsePanels").invoke(sb)
        }
        if (viaService.isFailure) Log.w("StatusBar", "collapsePanels failed", viaService.exceptionOrNull())
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 31) runCatching { ctx.sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS)) }
    }
}
