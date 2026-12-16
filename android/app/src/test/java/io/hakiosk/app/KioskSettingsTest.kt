package io.hakiosk.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KioskSettingsTest {
    private val base = KioskSettings("/lovelace/0", 120, true, 5, false)

    @Test fun mergeOnlyChangesGivenKeys() {
        val s = base.merge(JSONObject().put("screen_timeout", 30).put("kiosk_lock", true))
        assertEquals(KioskSettings("/lovelace/0", 30, true, 5, true), s)
    }

    @Test fun mergeClampsAndIgnoresBlank() {
        val s = base.merge(JSONObject().put("dashboard_path", "  ").put("motion_sensitivity", 42).put("screen_timeout", -5))
        assertEquals("/lovelace/0", s.dashboardPath)
        assertEquals(10, s.motionSensitivity)
        assertEquals(0, s.screenTimeoutSec)
    }

    @Test fun roundTripJson() {
        assertEquals(base, base.copy(dashboardPath = "x").merge(base.toJson()))
    }

    @Test fun pinValidation() {
        assertEquals("4321", KioskSettings.validPin(JSONObject().put("pin", "4321")))
        assertNull(KioskSettings.validPin(JSONObject().put("pin", "12")))
        assertNull(KioskSettings.validPin(JSONObject().put("pin", "abcd")))
        assertNull(KioskSettings.validPin(JSONObject()))
    }

    @Test fun stateCarriesSettings() {
        val json = JSONObject(Protocol.state(Protocol.DeviceState(
            null, null, true, null, false, null, "", "1.1.0", 2, false, false, settings = base,
        )))
        assertEquals(120, json.getJSONObject("data").getJSONObject("settings").getInt("screen_timeout"))
    }

    @Test fun newSettingsMergeAndValidate() {
        val s = base.merge(JSONObject().put("screensaver_timeout", 60).put("screensaver_brightness", 150)
            .put("orientation", "landscape").put("maintenance", true))
        assertEquals(60, s.screensaverTimeoutSec)
        assertEquals(100, s.screensaverBrightness)
        assertEquals("landscape", s.orientation)
        assertEquals(true, s.maintenance)
        assertEquals("landscape", s.merge(JSONObject().put("orientation", "sideways")).orientation)
    }

    @Test fun stateCarriesExtrasAndNestedMaps() {
        val json = JSONObject(Protocol.state(Protocol.DeviceState(
            null, null, true, null, false, null, "", "1.1.1", 3, false, false,
            extra = mapOf("wake_reason" to "motion", "seconds_until_screen_off" to null, "autostart" to mapOf("overlay" to true)),
        ))).getJSONObject("data")
        assertEquals("motion", json.getString("wake_reason"))
        assertTrue(json.isNull("seconds_until_screen_off"))
        assertTrue(json.getJSONObject("autostart").getBoolean("overlay"))
    }

    @Test fun replyJson() {
        val r = JSONObject(Protocol.reply(Reply("r1", null, "camera staat uit")))
        assertEquals("response", r.getString("type"))
        assertEquals("r1", r.getString("request_id"))
        assertTrue(r.isNull("data"))
    }

    @Test fun chargeLimitSettings() {
        val s = base.merge(JSONObject().put("device_charge_limit", true).put("charge_limit_key", "global:protect_battery")
            .put("charge_limit_on", "2"))
        assertEquals("on", s.chargeLimit)
        assertEquals("global:protect_battery", s.chargeLimitKey)
        assertEquals("2", s.chargeLimitOn)
        assertEquals("off", s.merge(JSONObject().put("device_charge_limit", "off")).chargeLimit)
        // Invalid names are ignored; an empty name means "detect".
        assertEquals("global:protect_battery", s.merge(JSONObject().put("charge_limit_key", "bad key; rm")).chargeLimitKey)
        assertEquals("", s.merge(JSONObject().put("charge_limit_key", "")).chargeLimitKey)
        assertEquals("on", s.toJson().getString("device_charge_limit"))
    }

    @Test fun chargeLimitPick() {
        assertEquals("global:protect_battery", ChargeLimit.pick("", mapOf("global:protect_battery" to "0")))
        assertEquals("system:x_limit", ChargeLimit.pick("system:x_limit", emptyMap()))
        assertNull(ChargeLimit.pick("", mapOf("global:other" to "1")))
        assertEquals("1" to "0", ChargeLimit.values("global:protect_battery"))
    }

    @Test fun chargeLimitDescription() {
        assertEquals("Batterijbescherming aan, stopt bij 85 % (One UI 6.1+: 80 %) (global:protect_battery)",
            ChargeLimit.describe("global:protect_battery", "1", "1", "0", emptyMap()))
        assertEquals("Batterijbescherming aan, stopt bij 80 % (system:x)",
            ChargeLimit.describe("system:x", "1", "1", "0", mapOf("system:charge_limit_level" to "80")))
        assertEquals("Batterijbescherming uit (system:x)", ChargeLimit.describe("system:x", "0", "1", "0", emptyMap()))
        assertEquals("Geen laadbegrenzing-instelling gevonden", ChargeLimit.describe(null, null, "1", "0", emptyMap()))
    }

    @Test fun layoutWidthIsClamped() {
        assertEquals(0, base.merge(JSONObject().put("layout_width", 0)).layoutWidth)
        assertEquals(320, base.merge(JSONObject().put("layout_width", 100)).layoutWidth)
        assertEquals(3840, base.merge(JSONObject().put("layout_width", 9999)).layoutWidth)
        val s = base.merge(JSONObject().put("layout_width", 1280))
        assertEquals(1280, s.toJson().getInt("layout_width"))
        assertEquals(1280, s.merge(JSONObject().put("screen_timeout", 5)).layoutWidth)
        assertEquals(100, base.zoom)
        assertEquals(50, base.merge(JSONObject().put("zoom", 20)).zoom)
        assertEquals(150, base.merge(JSONObject().put("zoom", 400)).zoom)
        assertEquals(80, base.merge(JSONObject().put("zoom", 80)).toJson().getInt("zoom"))
        assertTrue(layoutScript(1280, "0.6250").contains("width=1280, initial-scale=0.6250"))
    }

    @Test fun autoUpdateDefaultsOn() {
        assertEquals(true, base.autoUpdate)
        assertEquals(false, base.merge(JSONObject().put("auto_update", false)).autoUpdate)
        assertEquals(true, base.toJson().getBoolean("auto_update"))
    }
}
