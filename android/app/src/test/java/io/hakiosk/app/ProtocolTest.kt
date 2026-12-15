package io.hakiosk.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {
    @Test fun wsUrl() {
        assertEquals("ws://ha.local:8123/api/ha_kiosk/ws", Protocol.wsUrl("http://ha.local:8123/"))
        assertEquals("wss://x.ui.nabu.casa/api/ha_kiosk/ws", Protocol.wsUrl("https://x.ui.nabu.casa"))
    }

    @Test fun stateUsesIntegrationKeys() {
        val json = JSONObject(Protocol.state(Protocol.DeviceState(
            battery = 80, charging = true, screenOn = false, brightness = null, motion = true,
            light = 12.34f, url = "http://ha/x", appVersion = "1.0.0", versionCode = 1,
            kioskLocked = false, deviceOwner = false,
        )))
        assertEquals("state", json.getString("type"))
        val d = json.getJSONObject("data")
        assertEquals(80, d.getInt("battery"))
        assertEquals(false, d.getBoolean("screen_on"))
        assertTrue(d.isNull("brightness"))
        assertEquals(12.3, d.getDouble("light"), 0.001)
        assertEquals("1.0.0", d.getString("app_version"))
    }

    @Test fun parseCommand() {
        val msg = Protocol.parse("""{"type":"command","command":"brightness","value":40}""")
        assertTrue(msg is Protocol.Incoming.Command)
        msg as Protocol.Incoming.Command
        assertEquals("brightness", msg.name)
        assertEquals(40, msg.params.getInt("value"))
        assertEquals(Protocol.Incoming.AuthOk, Protocol.parse("""{"type":"auth_ok"}"""))
        assertEquals(Protocol.Incoming.Unknown, Protocol.parse("not json"))
    }

    @Test fun normalizeBaseUrl() {
        assertEquals("http://192.168.1.5:8123", Prefs.normalizeBaseUrl(" 192.168.1.5:8123/ "))
        assertEquals("https://ha.example.com", Prefs.normalizeBaseUrl("https://ha.example.com/"))
    }
}
