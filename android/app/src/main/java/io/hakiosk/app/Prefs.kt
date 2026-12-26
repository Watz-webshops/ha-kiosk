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

    /** The address with a host name (e.g. http://homeassistant.local:8123) when [haUrl] was
     *  replaced by the IP address found on the network; "" otherwise. */
    var haUrlName: String
        get() = p.getString("ha_url_name", "") ?: ""
        set(v) = p.edit().putString("ha_url_name", v).apply()

    /** Instance id of the paired Home Assistant (to find it again on the network). */
    var haUuid: String
        get() = p.getString("ha_uuid", "") ?: ""
        set(v) = p.edit().putString("ha_uuid", v).apply()

    /** Path (or full URL) of the dashboard shown in the kiosk, e.g. /lovelace/0 */
    var dashboardPath: String
        get() = p.getString("dashboard_path", "/") ?: "/"
        set(v) = p.edit().putString("dashboard_path", v.ifBlank { "/" }).apply()

    /** Random id, or the id HA hands back when it recognises this tablet from an earlier pairing. */
    var deviceId: String
        get() = p.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            p.edit().putString("device_id", it).apply()
        }
        set(v) { if (v.isNotBlank()) p.edit().putString("device_id", v).apply() }

    /** Settings.Secure.ANDROID_ID: the same after reinstalling the app (same signing key), so HA
     *  recognises a re-paired tablet instead of adding it twice. */
    val androidId: String = runCatching {
        android.provider.Settings.Secure.getString(context.contentResolver, android.provider.Settings.Secure.ANDROID_ID)
    }.getOrNull().orEmpty()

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

    /** Seconds without touch or motion before the screensaver (clock) starts. 0 = off. */
    var screensaverTimeoutSec: Int
        get() = p.getInt("screensaver_timeout", 0)
        set(v) = p.edit().putInt("screensaver_timeout", v.coerceAtLeast(0)).apply()

    /** "Always on": the screen never switches off by itself ("screen off after" is ignored);
     *  HA can still switch it off on purpose. */
    var alwaysOn: Boolean
        get() = p.getBoolean("always_on", false)
        set(v) = p.edit().putBoolean("always_on", v).apply()

    /** "Screen off after" as it applies now: 0 while "always on" is set. */
    val screenOffAfterSec: Int get() = if (alwaysOn) 0 else screenTimeoutSec

    /** With "always on": seconds without touch or motion before the dashboard dims (it stays
     *  visible). 0 = off. */
    var dimAfterSec: Int
        get() = p.getInt("dim_after", 0)
        set(v) = p.edit().putInt("dim_after", v.coerceAtLeast(0)).apply()

    /** Brightness 0..100 while the dashboard is dimmed. */
    var dimBrightness: Int
        get() = p.getInt("dim_brightness", 20)
        set(v) = p.edit().putInt("dim_brightness", v.coerceIn(0, 100)).apply()

    /** Brightness 0..100 while the screensaver shows. */
    var screensaverBrightness: Int
        get() = p.getInt("screensaver_brightness", 10)
        set(v) = p.edit().putInt("screensaver_brightness", v.coerceIn(0, 100)).apply()

    /** auto, portrait, landscape, reverse_portrait, reverse_landscape */
    var orientation: String
        get() = p.getString("orientation", "auto") ?: "auto"
        set(v) = p.edit().putString("orientation", v).apply()

    /** Maintenance mode: kiosk unlocked, no screen timeouts. */
    var maintenance: Boolean
        get() = p.getBoolean("maintenance", false)
        set(v) = p.edit().putBoolean("maintenance", v).apply()

    /** HA leads: install a newer app from HA by itself. */
    var autoUpdate: Boolean
        get() = p.getBoolean("auto_update", true)
        set(v) = p.edit().putBoolean("auto_update", v).apply()

    /** Kiosk lock pins the screen (Android asks "App is pinned" each time without device owner).
     *  Off: no pinning; the app stays full screen and reopens itself within seconds instead. */
    var pinScreen: Boolean
        get() = p.getBoolean("pin_screen", true)
        set(v) = p.edit().putBoolean("pin_screen", v).apply()

    /** Sign the dashboard in through HA (user "HA Kiosk") instead of a login screen. */
    var autoLogin: Boolean
        get() = p.getBoolean("auto_login", true)
        set(v) = p.edit().putBoolean("auto_login", v).apply()

    /** Bring the kiosk back this many seconds after it was closed or left; 0 = off. */
    var reopenAfterSec: Int
        get() = p.getInt("reopen_after", 0)
        set(v) = p.edit().putInt("reopen_after", v.coerceIn(0, 3600)).apply()

    /** Dashboard zoom in %, 50-150; 100 = normal. */
    var zoom: Int
        get() = p.getInt("zoom", 100)
        set(v) = p.edit().putInt("zoom", v.coerceIn(50, 150)).apply()

    /** Lay the dashboard out at this width (CSS px) and scale it to the screen; 0 = off. */
    var layoutWidth: Int
        get() = p.getInt("layout_width", 0)
        set(v) = p.edit().putInt("layout_width", KioskSettings.clampLayoutWidth(v)).apply()

    /** The first-start question "allow automatic updates?" was shown. */
    var autoUpdateAsked: Boolean
        get() = p.getBoolean("auto_update_asked", false)
        set(v) = p.edit().putBoolean("auto_update_asked", v).apply()

    var startupCheckDone: Boolean
        get() = p.getBoolean("startup_check_done", false)
        set(v) = p.edit().putBoolean("startup_check_done", v).apply()

    /** Path (or full URL) from HA to an absolute URL on this HA instance. */
    fun resolve(url: String): String =
        if (url.startsWith("http://") || url.startsWith("https://")) url
        else haUrl + (if (url.startsWith("/")) url else "/$url")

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
