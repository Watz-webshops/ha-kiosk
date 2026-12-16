package io.hakiosk.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Kiosk-verbinding", NotificationManager.IMPORTANCE_MIN))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_LAUNCH, "Kiosk openen", NotificationManager.IMPORTANCE_HIGH))
        Kiosk.applyDeviceOwnerPolicies(this)
        Foreground.register(this)
    }

    companion object {
        const val CHANNEL = "kiosk"
        const val CHANNEL_LAUNCH = "kiosk_launch"
    }
}
