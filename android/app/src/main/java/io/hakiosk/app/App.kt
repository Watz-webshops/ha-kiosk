package io.hakiosk.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Kiosk-verbinding", NotificationManager.IMPORTANCE_MIN)
        )
        Kiosk.applyDeviceOwnerPolicies(this)
    }

    companion object {
        const val CHANNEL = "kiosk"
    }
}
