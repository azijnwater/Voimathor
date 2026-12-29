package fi.voima.thor.power.engine

import fi.voima.thor.power.store.FanPoint

/**
 * How fast the fan must turn while the screen is off: 0, silent, until a guard or safety floor needs it, then on until every
 * reading is [RELEASE_C] below where its guard starts. No smoothing: the checks are up to a minute apart.
 *
 * On the charger it then goes on at its lowest speed for [HOLD_MS] more: the chip cools within seconds of the fan starting,
 * while the charging goes on, so without the hold the fan could start and stop every minute or two.
 */
internal class ScreenOffGuard(private val now: () -> Long) {
    private var spinning = false
    private var warmAt: Long? = null
    private var chipWarmStreak = 0

    /** A fan that turns when the screen goes off goes on until the readings are below the release point. */
    fun begin(spinning: Boolean) {
        this.spinning = spinning
        warmAt = null
        chipWarmStreak = 0
    }

    /** [justOff]: the chip is still warm from use, and cools within seconds. */
    fun percent(want: FanWant?, r: Readings, justOff: Boolean = false): Int {
        val driven = want as? FanWant.Driven
        val battery = driven?.batteryGuard ?: FanProfiles.BATTERY_GUARD
        val skin = driven?.skinGuard ?: FanProfiles.SKIN_GUARD
        val chip = if (r.plugged && !justOff) CHARGING_CHIP else emptyList()
        val rawChipDuty = FanSpeed.guardCurve(chip, r.hotterC?.toDouble())
        val chipDuty = if (rawChipDuty > 0) {
            chipWarmStreak++
            // A single background wake on the charger can briefly spike one CPU core past 65 °C while the Thor is cool.
            // Require two consecutive warm checks unless already spinning or past CHARGING_CHIP_IMMEDIATE_C.
            if (spinning || (r.hotterC ?: 0) >= CHARGING_CHIP_IMMEDIATE_C || chipWarmStreak >= CHARGING_CHIP_STREAK) {
                rawChipDuty
            } else {
                0
            }
        } else {
            chipWarmStreak = 0
            0
        }
        val batteryC = listOfNotNull(r.batteryC, r.batteryZoneC).filter { it.isFinite() }.maxOrNull()
        val fused = FanSpeed.fuse(
            socDuty = chipDuty,
            batteryC = batteryC, skinC = r.skinC, rawSocC = r.hotterC, thermalStatus = r.thermalStatus,
            batteryGuard = battery, skinGuard = skin,
        ).percent
        // Charging heats the battery. A battery nobody can read then counts as warm.
        val percent = if (batteryC == null && r.plugged) maxOf(fused, BLIND_PERCENT) else fused
        fun near(points: List<FanPoint>, otherwise: Double, c: Double?) =
            (c ?: 0.0) >= (points.minOfOrNull { it.tempC }?.toDouble() ?: otherwise) - RELEASE_C
        val warm = r.thermalStatus >= FanSpeed.SEVERE || near(battery, FanSpeed.BATT_WARN_C, batteryC) ||
            near(skin, Double.MAX_VALUE, r.skinC) || near(chip, FanSpeed.WARM_FLOOR_C.toDouble(), r.hotterC?.toDouble())
        if (percent > 0) warmAt = now()
        val held = r.plugged && warmAt?.let { now() - it < HOLD_MS } == true
        spinning = percent > 0 || (spinning && (warm || held))
        return if (spinning) maxOf(percent, FanSpeed.MIN) else 0
    }

    companion object {
        const val RELEASE_C = 2
        const val BLIND_PERCENT = 30
        const val HOLD_MS = 3 * 60_000L
        const val CHARGING_CHIP_STREAK = 2
        const val CHARGING_CHIP_IMMEDIATE_C = 80

        /** Charging chip guard while asleep: quiet below 65 °C, cools sustained warmth above 65 °C. */
        val CHARGING_CHIP: List<FanPoint> = listOf(FanPoint(65, 30), FanPoint(75, 45), FanPoint(105, 100))
    }
}
