package fi.voima.thor.sleep

/**
 * Turns the Thor off when the battery is nearly empty while asleep. It looks at the battery at alarms of its own, far apart
 * while there is plenty left, because a receiver for every battery change would wake the app all night.
 */
class EmptyBattery(
    private val settings: () -> SleepSettings,
    private val battery: () -> BatteryReading,
    private val timer: DelayTimer,
    private val turnOff: () -> Boolean,
) {
    private var waiting = false

    /**
     * Plans the next look. The Thor is never turned off here, so one put to sleep below the level, or on its way to the
     * charger, stays on for at least [MIN_LOOK_MS]. Nothing is planned while charging: unplugging is an event.
     */
    fun plan() {
        cancel()
        val at = settings().powerOffAt
        val now = battery()
        if (at <= 0 || now.charging) return
        waiting = true
        timer.schedule(nextLookMs((now.percent ?: at) - at), DelayKind.ALARM)
    }

    /** After a false wake: planning anew each time would put the look off for as long as something keeps waking the Thor. */
    fun planIfNone() {
        if (!waiting) plan()
    }

    /** The alarm: turns the Thor off and returns true, or plans the next look. [beforeOff] can take a moment, so the charger is looked at twice. */
    fun look(beforeOff: (percent: Int) -> Unit): Boolean {
        val percent = low()
        if (percent != null) {
            beforeOff(percent)
            if (low() != null && turnOff()) {
                cancel()
                return true
            }
        }
        plan()
        return false
    }

    /** The battery level when it is at or below the picked one, on battery. */
    private fun low(): Int? {
        val at = settings().powerOffAt
        return battery().takeIf { !it.charging }?.percent?.takeIf { it <= at }
    }

    fun cancel() {
        if (!waiting) return
        waiting = false
        timer.cancel()
    }

    companion object {
        /** Faster than a Thor drains asleep, even with a game holding it awake. */
        private const val MS_PER_PERCENT = 3 * 60_000L
        const val MIN_LOOK_MS = 15 * 60_000L

        fun nextLookMs(percentLeft: Int): Long = (percentLeft * MS_PER_PERCENT).coerceAtLeast(MIN_LOOK_MS)
    }
}
