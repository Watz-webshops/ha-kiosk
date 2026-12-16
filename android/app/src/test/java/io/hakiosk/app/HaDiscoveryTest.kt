package io.hakiosk.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HaDiscoveryTest {
    private val home = HaDiscovery.Found("192.168.1.10", 8123, "uuid-home", "http://homeassistant.local:8123", null)
    private val other = HaDiscovery.Found("192.168.1.20", 8123, "uuid-other", "http://other.local:8123", null)

    @Test fun matchesByUuidFirst() {
        assertEquals(other, HaDiscovery.choose(listOf(home, other), "homeassistant.local", "uuid-other"))
    }

    @Test fun matchesByHostName() {
        assertEquals(home, HaDiscovery.choose(listOf(other, home), "homeassistant.local", null))
        assertEquals(home, HaDiscovery.choose(listOf(other, home), "HomeAssistant.local", "unknown-uuid"))
    }

    @Test fun singleInstanceIsUsed() {
        val noUrls = HaDiscovery.Found("10.0.0.2", 8123, null, null, null)
        assertEquals(noUrls, HaDiscovery.choose(listOf(noUrls), "homeassistant.local", null))
    }

    @Test fun severalWithoutMatchGiveNothing() {
        assertNull(HaDiscovery.choose(listOf(home, other), "kiosk.local", null))
        assertNull(HaDiscovery.choose(emptyList(), "homeassistant.local", null))
    }

    @Test fun hostAndIp() {
        assertEquals("homeassistant.local", HaDiscovery.hostOf("http://homeassistant.local:8123"))
        assertEquals(true, HaDiscovery.isIp("192.168.1.10"))
        assertEquals(false, HaDiscovery.isIp("homeassistant.local"))
    }
}
