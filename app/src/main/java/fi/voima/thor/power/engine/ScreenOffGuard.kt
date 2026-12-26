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

    /** A fan that turns when the screen goes off goes on until the readings are below the release point. */
    fun begin(spinning: Boolean) {
        this.spinning = spinning
        warmAt = null
    }

    /** [justOff]: the chip is still warm from use, and cools within seconds. */
    fun percent(want: FanWant?, r: Readings, justOff: Boolean = false): Int {
        val driven = want as? FanWant.Driven
        val battery = driven?.batteryGuard ?: FanProfiles.BATTERY_GUARD
        val skin = driven?.skinGuard ?: FanProfiles.SKIN_GUARD
        val chip = if (r.plugged && !justOff) CHARGING_CHIP else emptyList()
        val batteryC = listOfNotNull(r.batteryC, r.batteryZoneC).filter { it.isFinite() }.maxOrNull()
        val fused = FanSpeed.fuse(
            socDuty = FanSpeed.guardCurve(chip, r.hotterC?.toDouble()),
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
        const val HOLD_MS = 10 * 60_000L

        /** AYN keeps its Smart mode running on the charger with the screen off: 45 % at 65 °C, 100 % at 105 °C. */
        val CHARGING_CHIP: List<FanPoint> = listOf(FanPoint(50, 36), FanPoint(65, 45), FanPoint(105, 100))
    }
}
