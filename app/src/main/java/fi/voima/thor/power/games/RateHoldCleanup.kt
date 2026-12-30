package fi.voima.thor.power.games

import kotlinx.coroutines.delay

/**
 * Releases a refresh-rate hold left behind on disk (`rate_held`) by an earlier build that was killed or updated
 * while holding a per-game refresh rate. No-op when `rate_held` is false.
 */
internal class RateHoldCleanup(
    private val marked: () -> Boolean,
    private val clear: () -> Unit,
    private val release: () -> Boolean,
    private val waitMs: suspend (Long) -> Unit = { delay(it) },
) {
    /** Tries to release once, retrying with backoff until verified or cancelled. */
    suspend fun runUntilClear(): Boolean {
        if (!marked()) return true
        var attempt = 0
        while (marked()) {
            if (release()) {
                clear()
                return true
            }
            val backoff = RETRY_BACKOFF_MS[attempt.coerceAtMost(RETRY_BACKOFF_MS.lastIndex)]
            attempt++
            waitMs(backoff)
        }
        return true
    }

    private companion object {
        val RETRY_BACKOFF_MS = longArrayOf(1_000L, 3_000L, 8_000L, 15_000L)
    }
}
