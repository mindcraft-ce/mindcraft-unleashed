package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StayAfloatTest {
    @Test
    fun neverEngagesWhileControlled() {
        assertFalse(StayAfloat.needed(inWater = true, onGround = false, pathing = true))
        assertTrue(StayAfloat.needed(inWater = true, onGround = false, pathing = false))
        assertFalse(StayAfloat.needed(inWater = true, onGround = true, pathing = false))
        val s = StayAfloat()
        assertEquals(true, s.tick(inWater = true, onGround = false, pathing = false, nowMs = 0))
        assertNull(s.tick(inWater = true, onGround = false, pathing = true, nowMs = 50))
    }

    @Test
    fun waitsThroughPostControlSettleWindow() {
        val settle = StayAfloat.DEFAULT_POST_CONTROL_SETTLE_MS
        assertFalse(StayAfloat.needed(inWater = true, onGround = false, pathing = false, nowMs = 1_000, lastControlledMs = 1_000))
        assertFalse(StayAfloat.needed(inWater = true, onGround = false, pathing = false, nowMs = 1_000 + settle - 1, lastControlledMs = 1_000))
        assertTrue(StayAfloat.needed(inWater = true, onGround = false, pathing = false, nowMs = 1_000 + settle, lastControlledMs = 1_000))

        val s = StayAfloat(postControlSettleMs = settle)
        assertNull(s.tick(inWater = true, onGround = false, pathing = false, nowMs = 1_200, lastControlledMs = 1_000))
        assertEquals(true, s.tick(inWater = true, onGround = false, pathing = false, nowMs = 1_000 + settle, lastControlledMs = 1_000))
    }

    @Test
    fun drowningOverridesControlAndSettle() {
        assertFalse(StayAfloat.isDrowning(underWater = false, airSupply = 0, maxAirSupply = 300))
        assertFalse(StayAfloat.isDrowning(underWater = true, airSupply = 150, maxAirSupply = 300))
        assertTrue(StayAfloat.isDrowning(underWater = true, airSupply = 100, maxAirSupply = 300))
        assertTrue(StayAfloat.needed(inWater = true, onGround = false, pathing = true, drowning = true, nowMs = 1_100, lastControlledMs = 1_000))

        val s = StayAfloat()
        assertEquals(true, s.tick(inWater = true, onGround = false, pathing = true, nowMs = 1_100, drowning = true, lastControlledMs = 1_000))
        // yields immediately once no longer drowning
        assertNull(s.tick(inWater = true, onGround = false, pathing = true, nowMs = 1_150, drowning = false, lastControlledMs = 1_000))
    }

    @Test
    fun bobbingOutOfWater() {
        val s = StayAfloat(graceMs = 1_000)
        var t = 0L
        repeat(200) {
            val inWater = (it / 4) % 2 == 0
            val hold = s.tick(inWater, onGround = false, pathing = false, nowMs = t)
            assertEquals(inWater, hold, "tick $it")
            t += 50
        }
    }

    @Test
    fun endsOnceOutOfWater() {
        val s = StayAfloat(graceMs = 1_000)
        assertEquals(true, s.tick(true, false, false, 0))
        assertEquals(false, s.tick(false, false, false, 100))
        assertEquals(false, s.tick(false, false, false, 1_050))
        assertNull(s.tick(false, false, false, 1_100))
        assertNull(StayAfloat().tick(inWater = true, onGround = true, pathing = false, nowMs = 0))
    }
}
