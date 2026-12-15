package io.hakiosk.app

import org.json.JSONObject

/** Messages exchanged with the ha_kiosk integration over /api/ha_kiosk/ws. */
object Protocol {
    fun auth(deviceId: String, token: String): String =
        JSONObject().put("type", "auth").put("device_id", deviceId).put("token", token).toString()

    data class DeviceState(
        val battery: Int?,
        val charging: Boolean?,
        val screenOn: Boolean,
        val brightness: Int?,   // 0..100, null = system default
        val motion: Boolean,
        val light: Float?,
        val url: String,
        val appVersion: String,
        val versionCode: Int,
        val kioskLocked: Boolean,
        val deviceOwner: Boolean,
        val settings: KioskSettings? = null,
        /** Further flat values (screensaver, orientation, memory, media, …); null becomes JSON null. */
        val extra: Map<String, Any?> = emptyMap(),
    )

    fun state(s: DeviceState): String {
        val d = JSONObject()
            .put("battery", s.battery ?: JSONObject.NULL)
            .put("charging", s.charging ?: JSONObject.NULL)
            .put("screen_on", s.screenOn)
            .put("brightness", s.brightness ?: JSONObject.NULL)
            .put("motion", s.motion)
            .put("light", s.light?.let { Math.round(it * 10) / 10.0 } ?: JSONObject.NULL)
            .put("url", s.url)
            .put("app_version", s.appVersion)
            .put("version_code", s.versionCode)
            .put("kiosk_locked", s.kioskLocked)
            .put("device_owner", s.deviceOwner)
        s.settings?.let { d.put("settings", it.toJson()) }
        for ((k, v) in s.extra) {
            d.put(k, when (v) {
                null -> JSONObject.NULL
                is Map<*, *> -> JSONObject(v)
                else -> v
            })
        }
        return JSONObject().put("type", "state").put("data", d).toString()
    }

    fun reply(r: Reply): String = JSONObject()
        .put("type", "response")
        .put("request_id", r.requestId)
        .put("data", r.data ?: JSONObject.NULL)
        .put("error", r.error ?: JSONObject.NULL)
        .toString()

    sealed class Incoming {
        data object AuthOk : Incoming()
        data object AuthInvalid : Incoming()
        data class Command(val name: String, val params: JSONObject) : Incoming()
        data object Unknown : Incoming()
    }

    fun parse(text: String): Incoming {
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return Incoming.Unknown
        return when (o.optString("type")) {
            "auth_ok" -> Incoming.AuthOk
            "auth_invalid" -> Incoming.AuthInvalid
            "command" -> Incoming.Command(o.optString("command"), o)
            else -> Incoming.Unknown
        }
    }

    /** http(s)://host:port -> ws(s)://host:port/api/ha_kiosk/ws */
    fun wsUrl(haUrl: String): String =
        haUrl.trimEnd('/').replaceFirst(Regex("^http"), "ws") + "/api/ha_kiosk/ws"
}
