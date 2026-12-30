package fi.voima.thor.power.auto

/**
 * Finds games that Android's frame cap holds at half their speed. Some games wait for the screen themselves as well, and with
 * the cap on top they get only every second turn: 30 fps under a cap of 60. A game that makes 30 fps by itself looks the same, so the cap goes
 * away for a few seconds to tell them apart. Stepped once per second; ticks are seconds.
 */
internal class CapCheck(private val target: Int, knownToHalve: Boolean = false) {
    private enum class State { CAPPED, LOOKING, OFF }

    private var state = if (knownToHalve) State.OFF else State.CAPPED
    private var tick = 0L
    private val rates = ArrayDeque<Double>()
    private var before = 0.0
    private var fails = 0
    private var waitUntil = 0L
    private var over = 0
    private var cappedAgainAt = -HALVED_AGAIN_TICKS - 1
    private var halvedAgain = false

    /** The cap has to be off. */
    val lifted: Boolean get() = state != State.CAPPED

    /** The cap halved this game: worth knowing the next time it starts. */
    val halves: Boolean get() = state == State.OFF

    /** [canBeCap]: nothing else explains a low rate, such as a busy processor. */
    fun step(fps: Double, canBeCap: Boolean) {
        tick++
        when (state) {
            State.CAPPED -> capped(fps, canBeCap)
            State.LOOKING -> looking(fps)
            State.OFF -> off(fps)
        }
    }

    /** What was counted so far says nothing any more: the game loads, or something else changes its rate. */
    fun interrupt() {
        tick++
        rates.clear()
        over = 0
        if (state == State.LOOKING) state = State.CAPPED
    }

    private fun capped(fps: Double, canBeCap: Boolean) {
        if (!canBeCap || fps > target * AutoController.HALVED || tick < waitUntil) return rates.clear()
        rates += fps
        if (rates.size < LOW_TICKS) return
        before = rates.average()
        rates.clear()
        halvedAgain = tick - cappedAgainAt <= HALVED_AGAIN_TICKS
        state = State.LOOKING
    }

    private fun looking(fps: Double) {
        rates += fps
        if (rates.size < LOOK_TICKS) return
        val free = rates.drop(SETTLE_TICKS).average()
        rates.clear()
        if (free >= before * GAIN) {
            fails = 0
            over = 0
            state = State.OFF
        } else {
            waitUntil = tick + SpeedTry.pause(++fails)
            state = State.CAPPED
        }
    }

    /**
     * A game that goes over the target needs the cap after all, unless that halves it once more: then too fast is better
     * than half as fast.
     */
    private fun off(fps: Double) {
        over = if (fps > target + AutoRunner.CAP_MARGIN_FPS) over + 1 else 0
        if (over < OVER_TICKS || halvedAgain) return
        cappedAgainAt = tick
        state = State.CAPPED
    }

    companion object {
        const val LOW_TICKS = 8
        const val LOOK_TICKS = 6
        private const val SETTLE_TICKS = 2
        const val OVER_TICKS = 5
        private const val HALVED_AGAIN_TICKS = 20L
        private const val GAIN = 1.5
    }
}
