package io.hakiosk.app

import android.content.Context
import android.os.Build
import java.util.UUID

/** All settings, stored in SharedPreferences. */
class Prefs(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("kiosk", Context.MODE_PRIVATE)

    var haUrl: String
        get() = p.getString("ha_url", "") ?: ""
        set(v) = p.edit().putString("ha_url", normalizeBaseUrl(v)).apply()

    /** Path (or full URL) of the dashboard shown in the kiosk, e.g. /lovelace/0 */
    var dashboardPath: String
        get() = p.getString("dashboard_path", "/") ?: "/"
        set(v) = p.edit().putString("dashboard_path", v.ifBlank { "/" }).apply()

    val deviceId: String
        get() = p.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            p.edit().putString("device_id", it).apply()
        }

    var deviceName: String
        get() = p.getString("device_name", null) ?: "${Build.MANUFACTURER} ${Build.MODEL}"
        set(v) = p.edit().putString("device_name", v).apply()

    var token: String
        get() = p.getString("token", "") ?: ""
        set(v) = p.edit().putString("token", v).apply()

    val paired: Boolean get() = haUrl.isNotBlank() && token.isNotBlank()

    var pin: String
        get() = p.getString("pin", "1234") ?: "1234"
        set(v) = p.edit().putString("pin", v).apply()

    /** Seconds without touch or motion before the screen goes off. 0 = never. */
    var screenTimeoutSec: Int
        get() = p.getInt("screen_timeout", 0)
        set(v) = p.edit().putInt("screen_timeout", v.coerceAtLeast(0)).apply()

    var motionEnabled: Boolean
        get() = p.getBoolean("motion_enabled", true)
        set(v) = p.edit().putBoolean("motion_enabled", v).apply()

    /** 1 (least sensitive) .. 10 (most sensitive) */
    var motionSensitivity: Int
        get() = p.getInt("motion_sensitivity", 5)
        set(v) = p.edit().putInt("motion_sensitivity", v.coerceIn(1, 10)).apply()

    var kioskLock: Boolean
        get() = p.getBoolean("kiosk_lock", false)
        set(v) = p.edit().putBoolean("kiosk_lock", v).apply()

    /** Brightness 0..100, or -1 to follow the system setting. */
    var brightness: Int
        get() = p.getInt("brightness", -1)
        set(v) = p.edit().putInt("brightness", v.coerceIn(-1, 100)).apply()

    fun dashboardUrl(): String {
        val path = dashboardPath
        if (path.startsWith("http://") || path.startsWith("https://")) return path
        return haUrl + (if (path.startsWith("/")) path else "/$path")
    }

    companion object {
        fun normalizeBaseUrl(raw: String): String {
            var u = raw.trim().trimEnd('/')
            if (u.isNotEmpty() && !u.startsWith("http://") && !u.startsWith("https://")) u = "http://$u"
            return u
        }
    }
}
