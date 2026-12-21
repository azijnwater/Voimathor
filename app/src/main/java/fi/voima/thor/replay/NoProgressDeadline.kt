package fi.voima.thor.replay

import java.io.IOException

/**
 * Guards MediaCodec save loops against a stalled hardware codec that returns TRY_AGAIN_LATER
 * indefinitely without making forward progress.
 */
internal class NoProgressDeadline(
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private var lastProgressMs = nowMs()

    fun noteProgress() {
        lastProgressMs = nowMs()
    }

    fun check(stage: String) {
        if (nowMs() - lastProgressMs >= timeoutMs) {
            throw IOException("Replay save codec stalled in $stage after ${timeoutMs}ms")
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 15_000L
    }
}
