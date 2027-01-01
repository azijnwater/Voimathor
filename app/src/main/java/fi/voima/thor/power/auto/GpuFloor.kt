package fi.voima.thor.power.auto

/**
 * When to keep the GPU from slowing down below AYN's Performance floor. The kernel picks a clock at which the GPU is about 75 %
 * busy, also in a game that is late: each frame then waits longer for its picture, at the same power. A game that keeps its own rate looks as
 * short of its target, so the floor goes again when the GPU turns out to be mostly idle at it. Stepped once per second.
 */
internal class GpuFloor {
    var on = false
        private set
    private var tick = 0L
    private var short = 0
    private var fine = 0
    private var idle = 0
    private var fails = 0
    private var waitUntil = 0L

    /** [mayHold] is false while something else, such as heat or the power limit, needs the GPU slow. */
    fun step(isShort: Boolean, gpuBusy: Int, mayHold: Boolean) {
        tick++
        if (!mayHold) return reset()
        short = if (isShort) short + 1 else 0
        fine = if (isShort) 0 else fine + 1
        if (!on) {
            on = short >= SHORT_TICKS && tick >= waitUntil
            idle = 0
            return
        }
        idle = if (gpuBusy < BUSY) idle + 1 else 0
        if (idle >= IDLE_TICKS) {
            waitUntil = tick + SpeedTry.pause(++fails)
            reset()
        } else if (fine >= FINE_TICKS) {
            fails = 0
            reset()
        }
    }

    private fun reset() {
        on = false
        short = 0
        fine = 0
        idle = 0
    }

    companion object {
        const val SHORT_TICKS = 5
        const val FINE_TICKS = 30
        const val IDLE_TICKS = 5
        const val BUSY = 50
    }
}
