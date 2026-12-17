package io.hakiosk.app

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat

/** Bringing the kiosk to the front from the background (boot, update, HA command). */
object Launcher {
    fun overlayAllowed(ctx: Context) = Settings.canDrawOverlays(ctx)

    fun batteryUnrestricted(ctx: Context) =
        ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)

    /** The device has a PIN, pattern, password or biometric lock screen. */
    fun deviceSecure(ctx: Context) = ctx.getSystemService(android.app.KeyguardManager::class.java).isDeviceSecure

    fun isDefaultHome(ctx: Context): Boolean {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val r = ctx.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
        return r?.activityInfo?.packageName == ctx.packageName
    }

    /** Android lets a background app open a screen only in these cases. */
    fun canStartFromBackground(ctx: Context) =
        Kiosk.isDeviceOwner(ctx) || overlayAllowed(ctx) || isDefaultHome(ctx)

    fun status(ctx: Context): Map<String, Boolean> = mapOf(
        "overlay" to overlayAllowed(ctx),
        "battery_optimization_ignored" to batteryUnrestricted(ctx),
        "home_app" to isDefaultHome(ctx),
        "device_owner" to Kiosk.isDeviceOwner(ctx),
        "device_secure" to deviceSecure(ctx),
    )

    /** Autostart works when the app may open itself and Android will not put it to sleep. */
    fun autostartOk(ctx: Context) =
        canStartFromBackground(ctx) && (batteryUnrestricted(ctx) || Kiosk.isDeviceOwner(ctx))

    fun bringToFront(ctx: Context) {
        val intent = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        if (canStartFromBackground(ctx) && runCatching { ctx.startActivity(intent) }.isSuccess) return
        notifyToOpen(ctx, intent)
    }

    /** "Tap to install the update": opens the kiosk, which shows Android's confirmation (one
     *  path only, so the same install is never confirmed twice). */
    fun notifyUpdateConfirm(ctx: Context, @Suppress("UNUSED_PARAMETER") confirm: Intent) {
        val open = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val pi = PendingIntent.getActivity(ctx, 3, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, App.CHANNEL_LAUNCH)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("HA Kiosk-update")
            .setContentText("Tik om de nieuwe versie te installeren")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(UPDATE_NOTIFICATION, n)
    }

    fun cancelUpdateConfirm(ctx: Context) =
        ctx.getSystemService(NotificationManager::class.java).cancel(UPDATE_NOTIFICATION)

    private const val UPDATE_NOTIFICATION = 3

    /** Fallback: a full-screen notification (opens the app on Android 13 and older when the
     *  screen is off; otherwise a heads-up "tap to open"). */
    private fun notifyToOpen(ctx: Context, intent: Intent) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val pi = PendingIntent.getActivity(ctx, 1, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, App.CHANNEL_LAUNCH)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("HA Kiosk")
            .setContentText("Tik om de kiosk te openen")
            .setCategory(Notification.CATEGORY_ALARM)
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(2, n)
    }
}
