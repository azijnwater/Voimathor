package fi.voima.thor.power.auto

/**
 * Keeps the Thor's draw under a limit by saying which GPU level is the [fastest] Auto may use. Stepped once per second.
 * It goes a level slower when the average is over the limit, and a level faster only well under it: the levels lie up to
 * a few watts apart, so without that gap it would swing between two of them.
 */
class WattLimiter {
    /** 0 when nothing is held back. */
    var fastest = 0
        private set

    private var limit = 0
    private var tick = 0L
    private val readings = ArrayDeque<Double>()
    private var settling = 0
    private var missing = 0
    private var releasedAt: Long? = null
    private var retryAt = 0L

    /** [watts] is all the Thor draws, null when that isn't known; [level] is the GPU level now. */
    fun step(watts: Double?, limit: Int, level: Int, slowest: Int) {
        tick++
        if (limit != this.limit) {
            this.limit = limit
            readings.clear()
            retryAt = 0
        }
        if (limit == 0) {
            fastest = 0
            return
        }
        if (watts == null || !watts.isFinite()) {
            if (++missing >= GAP_TICKS) {
                fastest = 0
                readings.clear()
            }
            return
        }
        missing = 0
        if (settling > 0) {
            settling--
            return
        }
        readings.addLast(watts)
        if (readings.size > RELEASE_TICKS) readings.removeFirst()

        if (readings.size >= OVER_TICKS && readings.takeLast(OVER_TICKS).average() > limit) {
            if (level >= slowest) return
            // The level just given back draws too much, so trying it again soon would only swing.
            if (level == fastest && releasedAt?.let { tick - it <= RELEASE_HURT_TICKS } == true) retryAt = tick + RETRY_TICKS
            move(level + 1)
        } else if (fastest > 0 && readings.size == RELEASE_TICKS && readings.average() < limit - MARGIN_W && tick >= retryAt) {
            move(fastest - 1)
            releasedAt = tick
        }
    }

    private fun move(to: Int) {
        fastest = to
        readings.clear()
        settling = SETTLE_TICKS
    }

    companion object {
        const val OVER_TICKS = 5
        const val RELEASE_TICKS = 10

        /** The battery's reading trails the draw, so the first ones after a move still show the old level. */
        const val SETTLE_TICKS = 2
        const val MARGIN_W = 1.5
        const val RELEASE_HURT_TICKS = 30L
        const val RETRY_TICKS = 120L
        const val GAP_TICKS = 10
    }
}
