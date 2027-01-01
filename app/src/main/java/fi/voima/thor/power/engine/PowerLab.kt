package fi.voima.thor.power.engine

import fi.voima.thor.power.device.CustomGovernor
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.ModeCaps
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.device.PowerPlans
import fi.voima.thor.power.store.FanPoint

/**
 * What a measurement holds instead of the player's fan, limits and governor, until [untilMs]. Nothing of it is stored: when the
 * time is up, the app restarts or the screen goes off, the player's own settings count again.
 */
data class PowerLab(val fan: FanWant?, val limits: Limits?, val untilMs: Long, val governor: CustomGovernor? = null) {
    fun over(want: Desired, tables: Tables): Desired {
        val tuning = want.tuning
        return want.copy(
            fan = fan ?: want.fan,
            tuning = if (tuning !is Tuning.Tuned) tuning else {
                val caps = limits?.let { ModeCaps.of(PowerMode.CUSTOM, tables.policies, tables.gpu, it) }
                tuning.copy(
                    cpuKhz = caps?.cpuKhz ?: tuning.cpuKhz,
                    gpuLevel = if (caps != null) caps.gpuLevel else tuning.gpuLevel,
                    governors = governor?.let { PowerPlans.governors(PowerMode.CUSTOM, tables.policies, it) } ?: tuning.governors,
                )
            },
        )
    }

    companion object {
        const val MAX_S = 3_600

        /**
         * The fan for [text]: a mode's name, `UNMANAGED`, `FIXED <percent>` (Quiet where that is faster), or a curve as
         * `48:20,65:30`. Null when it can't be read or is anywhere slower than Quiet. The guards always count on top.
         */
        fun fan(text: String, gaming: Boolean): FanWant? {
            val words = text.trim().uppercase().split(' ')
            if (words.size == 2 && words[0] == "FIXED") return words[1].toIntOrNull()?.takeIf { it in FanSpeed.MIN..FanSpeed.MAX }?.let { driven(fixed(it)) }
            if (words.size != 1) return null
            if (words[0] == "UNMANAGED") return FanWant.Unmanaged
            when (val mode = FanMode.entries.firstOrNull { it.name == words[0] }) {
                null -> Unit
                FanMode.STOCK -> return FanWant.Stock
                FanMode.AUTO -> return FanWant.Auto(gaming)
                else -> return FanProfiles.curveFor(mode)?.let(::driven)
            }
            val points = words[0].split(',').map { p ->
                val (t, percent) = p.split(':').map { it.toIntOrNull() }.takeIf { it.size == 2 } ?: return null
                FanPoint(t ?: return null, percent?.takeIf { it in 0..FanSpeed.MAX } ?: return null)
            }
            return points.takeIf(::atLeastQuiet)?.let(::driven)
        }

        private fun driven(curve: List<FanPoint>) =
            FanWant.Custom(curve, shift = 0, holdC = null, FanProfiles.BATTERY_GUARD, FanProfiles.SKIN_GUARD)

        internal fun fixed(percent: Int): List<FanPoint> {
            val quiet = FanProfiles.QUIET_CURVE
            val until = COOLEST_C.rangeTo(HOTTEST_C).lastOrNull { FanSpeed.curve(quiet, it.toDouble(), 0) < percent } ?: COOLEST_C
            return listOf(FanPoint(COOLEST_C, percent), FanPoint(until, percent)) + quiet.filter { it.percent > percent && it.tempC > until }
        }

        internal fun atLeastQuiet(points: List<FanPoint>): Boolean = (COOLEST_C..HOTTEST_C).all {
            FanSpeed.curve(points, it.toDouble(), 0) >= FanSpeed.curve(FanProfiles.QUIET_CURVE, it.toDouble(), 0)
        }

        private const val COOLEST_C = 20
        private const val HOTTEST_C = 105
    }
}
