package fi.voima.thor.power.auto

/**
 * When a fast game's load jumps, so the GPU has to stay ready for it. At 120 fps a frame has 8.3 ms, and a GPU at 220 MHz speeds up
 * too late for the first heavy frames: about two come a refresh late at every jump. AYN's Standard mode never goes under
 * 401 MHz and loses none. Two jumps within [NEAR_TICKS] count, since a new scene makes one too. Stepped once per second.
 *
 * [known]: the load of this game jumped before, so the GPU is ready from the first second.
 */
internal class JumpFloor(known: Boolean = false) {
    private var tick = 0L
    private var quiet = 0
    private var lastJump: Long? = null
    private var until = if (known) LONGEST_TICKS else 0L
    private var holds = if (known) MOST_DOUBLINGS else 0
    var on = false
        private set

    /** Whether to know this game by its jumps next time. Not any more once it went [LONGEST_TICKS] without the floor and without them. */
    var known = known
        private set

    /** [late] frames in a game on a target of [targetFps]; [mayHold] as in [GpuFloor.step]. */
    fun step(late: Long, targetFps: Double, mayHold: Boolean) {
        tick++
        if (targetFps < FAST_FPS) return reset()
        if (!mayHold) {
            on = false
            quiet = 0
            return
        }
        if (late >= LATE && quiet >= QUIET_TICKS) {
            if (tick >= until && lastJump?.let { tick - it <= NEAR_TICKS } == true) {
                until = tick + HOLD_TICKS * (1L shl holds.coerceAtMost(MOST_DOUBLINGS))
                holds++
                known = true
            }
            lastJump = tick
        }
        quiet = if (late == 0L) quiet + 1 else 0
        on = tick < until
        if (known && tick >= until + LONGEST_TICKS) {
            known = false
            holds = 0
        }
    }

    private fun reset() {
        on = false
        quiet = 0
        lastJump = null
        until = if (known) tick + LONGEST_TICKS else 0
        holds = if (known) MOST_DOUBLINGS else 0
    }

    companion object {
        const val FAST_FPS = 90
        const val LATE = 2L
        const val QUIET_TICKS = 3
        const val NEAR_TICKS = 60L
        const val HOLD_TICKS = 300L
        const val MOST_DOUBLINGS = 2
        const val LONGEST_TICKS = HOLD_TICKS * 4
    }
}
