package fi.voima.thor.power.auto

import fi.voima.thor.power.engine.Readings

/**
 * The frame rate for the overlay while Auto doesn't run. Auto reads a game's frames for itself; in every other mode
 * nothing would. Ticks on the power loop, after [AutoRunner].
 */
class OverlayFrames(
    private val host: AutoHost,
    private val io: AutoIo,
    private val autoRuns: () -> Boolean,
    /** The overlay is on screen and shows a frame rate. */
    private val wanted: () -> Boolean,
    private val screenHz: () -> Int?,
) {
    /** The game whose frames were read last. */
    @Volatile var game: String? = null
        private set

    fun attach() {
        host.onTick(::tick)
        host.onStop(::end)
    }

    private fun tick(@Suppress("UNUSED_PARAMETER") r: Readings) {
        // Auto's own session reads and stops the frames now.
        if (autoRuns()) {
            game = null
            return
        }
        val now = host.game().takeIf { wanted() } ?: return end()
        val hz = screenHz() ?: FALLBACK_HZ
        game = now
        io.frames(now, hz, hz)
    }

    private fun end() {
        if (game == null) return
        game = null
        io.framesStop()
    }

    private companion object {
        const val FALLBACK_HZ = 60
    }
}
