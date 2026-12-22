package io.hakiosk.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ForegroundTest {
    @Test fun offOrNotWatchingResets() {
        assertEquals(null to false, Foreground.tick(5_000, 1_000, 0, true))
        assertEquals(null to false, Foreground.tick(5_000, 1_000, 10, false))
    }

    @Test fun startsCountingThenReopensAfterDelay() {
        assertEquals(1_000L to false, Foreground.tick(1_000, null, 10, true))
        assertEquals(1_000L to false, Foreground.tick(10_999, 1_000, 10, true))
        // Reopen, and count again from now so it retries after another delay if it did not work.
        assertEquals(11_000L to true, Foreground.tick(11_000, 1_000, 10, true))
    }

    @Test fun coveredKioskKeepsScreenAwakeThenComesBack() {
        assertEquals(Foreground.Away.NONE, Foreground.awayAction(null, 120, false))
        assertEquals(Foreground.Away.KEEP_AWAKE, Foreground.awayAction(119_000, 120, false))
        assertEquals(Foreground.Away.BRING_BACK, Foreground.awayAction(120_000, 120, false))
        // At least 60 s to answer a prompt, never during an update, never back when the screen never goes off.
        assertEquals(Foreground.Away.KEEP_AWAKE, Foreground.awayAction(30_000, 10, false))
        assertEquals(Foreground.Away.BRING_BACK, Foreground.awayAction(60_000, 10, false))
        assertEquals(Foreground.Away.KEEP_AWAKE, Foreground.awayAction(600_000, 120, true))
        assertEquals(Foreground.Away.KEEP_AWAKE, Foreground.awayAction(600_000, 0, false))
    }
}
