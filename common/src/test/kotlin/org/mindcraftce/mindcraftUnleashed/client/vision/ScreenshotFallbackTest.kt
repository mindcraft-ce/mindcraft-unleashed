package org.mindcraftce.mindcraftUnleashed.client.vision

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ScreenshotFallbackTest {

    @Test
    fun singleTransientFailureDoesNotTurnOffScreenshots() {
        val fb = ScreenshotFallback(headless = false, failureThreshold = 3, initialBackoffMs = 30_000, maxBackoffMs = 300_000)

        assertTrue(fb.shouldTryScreenshot(1_000))
        assertFalse(fb.inFallback(1_000))

        val first = fb.recordFailure(1_000)
        assertEquals(ScreenshotFallback.FailureOutcome.TRANSIENT, first.outcome)
        assertEquals(1, first.consecutiveFailures)
        assertFalse(fb.inFallback(1_000))
        assertTrue(fb.shouldTryScreenshot(1_001))

        val second = fb.recordFailure(2_000)
        assertEquals(ScreenshotFallback.FailureOutcome.TRANSIENT, second.outcome)
        assertEquals(2, second.consecutiveFailures)
        assertFalse(fb.inFallback(2_000))
        assertTrue(fb.shouldTryScreenshot(2_001))

        // Recovery before threshold resets failure streak
        assertFalse(fb.recordSuccess())
        val afterReset = fb.recordFailure(3_000)
        assertEquals(1, afterReset.consecutiveFailures)
        assertEquals(ScreenshotFallback.FailureOutcome.TRANSIENT, afterReset.outcome)
    }

    @Test
    fun repeatedFailuresEnterExponentialBackoffAndRecoverOnSuccess() {
        val fb = ScreenshotFallback(headless = false, failureThreshold = 3, initialBackoffMs = 30_000, maxBackoffMs = 120_000)

        fb.recordFailure(1_000)
        fb.recordFailure(2_000)
        val entered = fb.recordFailure(10_000)
        assertEquals(ScreenshotFallback.FailureOutcome.BACKOFF, entered.outcome)
        assertEquals(30_000L, entered.backoffMs)
        assertTrue(fb.inFallback(10_000))
        assertFalse(fb.shouldTryScreenshot(39_999))

        // Cooldown expires: allow a single probe
        assertTrue(fb.shouldTryScreenshot(40_000))
        assertFalse(fb.inFallback(40_000))

        // Failed probe doubles backoff: 30s -> 60s -> 120s (capped)
        val probe2 = fb.recordFailure(40_000)
        assertEquals(60_000L, probe2.backoffMs)
        assertFalse(fb.shouldTryScreenshot(99_999))
        assertTrue(fb.shouldTryScreenshot(100_000))

        val probe3 = fb.recordFailure(100_000)
        assertEquals(120_000L, probe3.backoffMs)
        val probe4 = fb.recordFailure(220_000)
        assertEquals(120_000L, probe4.backoffMs)

        // Probe succeeds -> recovers fully
        assertTrue(fb.recordSuccess())
        assertFalse(fb.inFallback(340_000))
        assertTrue(fb.shouldTryScreenshot(340_000))

        // Future single failure is transient again
        val singleAgain = fb.recordFailure(341_000)
        assertEquals(ScreenshotFallback.FailureOutcome.TRANSIENT, singleAgain.outcome)
        assertEquals(1, singleAgain.consecutiveFailures)
    }

    @Test
    fun resetClearsBackoffOnReconnect() {
        val fb = ScreenshotFallback(headless = false, failureThreshold = 2, initialBackoffMs = 30_000, maxBackoffMs = 300_000)
        fb.recordFailure(1_000)
        fb.recordFailure(2_000)
        assertTrue(fb.inFallback(2_000))

        fb.reset()
        assertFalse(fb.inFallback(2_000))
        assertTrue(fb.shouldTryScreenshot(2_000))
    }

    @Test
    fun headlessAlwaysUsesRaycastEvenAfterReset() {
        val fb = ScreenshotFallback(headless = true)
        assertFalse(fb.shouldTryScreenshot(0))
        assertTrue(fb.inFallback(0))

        fb.reset()
        assertFalse(fb.shouldTryScreenshot(1_000_000))
        assertTrue(fb.inFallback(1_000_000))
    }
}
