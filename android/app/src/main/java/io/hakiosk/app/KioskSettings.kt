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
    val screensaverTimeoutSec: Int = 0,
    val screensaverBrightness: Int = 10,
    val orientation: String = "auto",
    val maintenance: Boolean = false,
    val chargeLimit: String = "",
    val chargeLimitKey: String = "",
    val chargeLimitOn: String = "",
    val chargeLimitOff: String = "",
    val layoutWidth: Int = 0,
    val zoom: Int = 100,
    val autoUpdate: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("dashboard_path", dashboardPath)
        .put("screen_timeout", screenTimeoutSec)
        .put("motion_enabled", motionEnabled)
        .put("motion_sensitivity", motionSensitivity)
        .put("kiosk_lock", kioskLock)
        .put("screensaver_timeout", screensaverTimeoutSec)
        .put("screensaver_brightness", screensaverBrightness)
        .put("orientation", orientation)
        .put("maintenance", maintenance)
        .put("device_charge_limit", chargeLimit)
        .put("charge_limit_key", chargeLimitKey)
        .put("charge_limit_on", chargeLimitOn)
        .put("charge_limit_off", chargeLimitOff)
        .put("layout_width", layoutWidth)
        .put("zoom", zoom)
        .put("auto_update", autoUpdate)

    /** Apply the keys present in [json]; unknown or invalid values are ignored. */
    fun merge(json: JSONObject): KioskSettings {
        fun int(key: String, current: Int, lo: Int, hi: Int) =
            if (json.has(key)) json.optInt(key, current).coerceIn(lo, hi) else current
        fun value(key: String, current: String) =
            json.optString(key, current).trim().takeIf { it.length <= 32 && it.none { c -> c.isISOControl() } } ?: current
        fun bool(key: String, current: Boolean) =
            if (json.has(key)) json.optBoolean(key, current) else current
        return copy(
            dashboardPath = json.optString("dashboard_path", "").trim().ifBlank { dashboardPath },
            screenTimeoutSec = int("screen_timeout", screenTimeoutSec, 0, 86_400),
            motionEnabled = bool("motion_enabled", motionEnabled),
            motionSensitivity = int("motion_sensitivity", motionSensitivity, 1, 10),
            kioskLock = bool("kiosk_lock", kioskLock),
            screensaverTimeoutSec = int("screensaver_timeout", screensaverTimeoutSec, 0, 86_400),
            screensaverBrightness = int("screensaver_brightness", screensaverBrightness, 0, 100),
            orientation = json.optString("orientation", "").takeIf { it in ORIENTATIONS } ?: orientation,
            maintenance = bool("maintenance", maintenance),
            chargeLimit = when (val v = json.opt("device_charge_limit")) {
                true, "on" -> "on"
                false, "off" -> "off"
                "" -> ""
                else -> chargeLimit
            },
            chargeLimitKey = json.optString("charge_limit_key", chargeLimitKey).trim()
                .takeIf { it.isEmpty() || ChargeLimit.validRef(it) } ?: chargeLimitKey,
            chargeLimitOn = value("charge_limit_on", chargeLimitOn),
            chargeLimitOff = value("charge_limit_off", chargeLimitOff),
            zoom = int("zoom", zoom, 50, 150),
            autoUpdate = bool("auto_update", autoUpdate),
            layoutWidth = if (json.has("layout_width")) clampLayoutWidth(json.optInt("layout_width", layoutWidth)) else layoutWidth,
        )
    }

    companion object {
        /** 0 = off, else 320-3840 CSS px. */
        fun clampLayoutWidth(v: Int) = if (v <= 0) 0 else v.coerceIn(320, 3840)

        val ORIENTATIONS = listOf("auto", "portrait", "landscape", "reverse_portrait", "reverse_landscape")

        fun from(p: Prefs) = KioskSettings(
            p.dashboardPath, p.screenTimeoutSec, p.motionEnabled, p.motionSensitivity, p.kioskLock,
            p.screensaverTimeoutSec, p.screensaverBrightness, p.orientation, p.maintenance,
            p.chargeLimit, p.chargeLimitKey, p.chargeLimitOn, p.chargeLimitOff, p.layoutWidth, p.zoom, p.autoUpdate,
        )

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
    screensaverTimeoutSec = s.screensaverTimeoutSec
    screensaverBrightness = s.screensaverBrightness
    orientation = s.orientation
    maintenance = s.maintenance
    chargeLimit = s.chargeLimit
    chargeLimitKey = s.chargeLimitKey
    chargeLimitOn = s.chargeLimitOn
    chargeLimitOff = s.chargeLimitOff
    layoutWidth = s.layoutWidth
    zoom = s.zoom
    autoUpdate = s.autoUpdate
}
