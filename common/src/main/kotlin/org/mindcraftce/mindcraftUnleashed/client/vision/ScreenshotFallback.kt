package org.mindcraftce.mindcraftUnleashed.client.vision

// Tracks GL screenshot failures so a single stall or disconnect does not turn screenshots off for the whole session.
// HeadlessMc stays on the raycaster immediately; GUI clients tolerate transient failures and retry with exponential backoff.
internal class ScreenshotFallback(
    private val headless: Boolean = false,
    private val failureThreshold: Int = DEFAULT_FAILURE_THRESHOLD,
    private val initialBackoffMs: Long = DEFAULT_INITIAL_BACKOFF_MS,
    private val maxBackoffMs: Long = DEFAULT_MAX_BACKOFF_MS,
) {
    enum class FailureOutcome {
        TRANSIENT,
        BACKOFF,
    }

    data class FailureResult(
        val outcome: FailureOutcome,
        val consecutiveFailures: Int,
        val backoffMs: Long,
    )

    private var consecutiveFailures = 0
    private var retryAtMs = 0L
    private var currentBackoffMs = 0L

    @Synchronized
    fun shouldTryScreenshot(nowMs: Long): Boolean {
        if (headless) return false
        return consecutiveFailures < failureThreshold || nowMs >= retryAtMs
    }

    @Synchronized
    fun inFallback(nowMs: Long): Boolean {
        if (headless) return true
        return consecutiveFailures >= failureThreshold && nowMs < retryAtMs
    }

    // returns true if this recovered from an active backoff fallback
    @Synchronized
    fun recordSuccess(): Boolean {
        val wasInFallback = consecutiveFailures >= failureThreshold
        consecutiveFailures = 0
        retryAtMs = 0L
        currentBackoffMs = 0L
        return wasInFallback
    }

    @Synchronized
    fun recordFailure(nowMs: Long): FailureResult {
        consecutiveFailures++
        if (consecutiveFailures < failureThreshold) {
            return FailureResult(FailureOutcome.TRANSIENT, consecutiveFailures, 0L)
        }
        val nextBackoff = if (currentBackoffMs <= 0L) {
            initialBackoffMs
        } else {
            minOf(currentBackoffMs * 2, maxBackoffMs)
        }
        currentBackoffMs = nextBackoff
        retryAtMs = nowMs + nextBackoff
        return FailureResult(FailureOutcome.BACKOFF, consecutiveFailures, nextBackoff)
    }

    @Synchronized
    fun reset() {
        consecutiveFailures = 0
        retryAtMs = 0L
        currentBackoffMs = 0L
    }

    companion object {
        const val DEFAULT_FAILURE_THRESHOLD = 3
        const val DEFAULT_INITIAL_BACKOFF_MS = 30_000L
        const val DEFAULT_MAX_BACKOFF_MS = 300_000L
    }
}
