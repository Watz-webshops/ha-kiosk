package io.hakiosk.app

import org.json.JSONObject

/** Settings that Home Assistant can read and change. The HA address and the PIN are not
 *  reported back (the PIN can only be set). */
data class KioskSettings(
    val dashboardPath: String,
    val screenTimeoutSec: Int,
    val motionEnabled: Boolean,
    val motionSensitivity: Int,
    val kioskLock: Boolean,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("dashboard_path", dashboardPath)
        .put("screen_timeout", screenTimeoutSec)
        .put("motion_enabled", motionEnabled)
        .put("motion_sensitivity", motionSensitivity)
        .put("kiosk_lock", kioskLock)

    /** Apply the keys present in [json]; unknown or invalid values are ignored. */
    fun merge(json: JSONObject): KioskSettings = copy(
        dashboardPath = json.optString("dashboard_path", "").trim().ifBlank { dashboardPath },
        screenTimeoutSec = if (json.has("screen_timeout")) json.optInt("screen_timeout", screenTimeoutSec).coerceIn(0, 86_400) else screenTimeoutSec,
        motionEnabled = if (json.has("motion_enabled")) json.optBoolean("motion_enabled", motionEnabled) else motionEnabled,
        motionSensitivity = if (json.has("motion_sensitivity")) json.optInt("motion_sensitivity", motionSensitivity).coerceIn(1, 10) else motionSensitivity,
        kioskLock = if (json.has("kiosk_lock")) json.optBoolean("kiosk_lock", kioskLock) else kioskLock,
    )

    companion object {
        fun from(p: Prefs) = KioskSettings(p.dashboardPath, p.screenTimeoutSec, p.motionEnabled, p.motionSensitivity, p.kioskLock)

        /** A new PIN from HA: 4-8 digits, else null. */
        fun validPin(json: JSONObject): String? =
            json.optString("pin", "").takeIf { it.matches(Regex("^[0-9]{4,8}$")) }
    }
}

fun Prefs.save(s: KioskSettings) {
    dashboardPath = s.dashboardPath
    screenTimeoutSec = s.screenTimeoutSec
    motionEnabled = s.motionEnabled
    motionSensitivity = s.motionSensitivity
    kioskLock = s.kioskLock
}
