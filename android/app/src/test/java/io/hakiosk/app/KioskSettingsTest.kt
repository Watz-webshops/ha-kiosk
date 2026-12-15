package io.hakiosk.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
