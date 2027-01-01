package fi.voima.thor.power.engine

import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.store.FanPoint
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Calibrated AYN Thor fan curves and thermal guard tables (from live Thor hardware profiling
 * in Idle and Ratchet & Clank: A Crack in Time ~10 W sustained load).
 */
object FanProfiles {
    /** Heavy loads: about 70 % at 94 °C (Stock Smart runs 66–67 % in RACIT), 85 % and up only past 98 °C. */
    val PERFORMANCE_CURVE: List<FanPoint> = listOf(
        FanPoint(48, 20),
        FanPoint(65, 30),
        FanPoint(78, 42),
        FanPoint(86, 55),
        FanPoint(92, 65),
        FanPoint(94, 70),
        FanPoint(98, 85),
        FanPoint(102, 95),
    )

    /**
     * Everyday portable curve: at most 45 % through 96 °C. From 45 to 50 % the fan gets 3.4 dB louder, its largest step, and under
     * full load the faster fan bought about 3 % more work.
     */
    val BALANCED_CURVE: List<FanPoint> = listOf(
        FanPoint(52, 20),
        FanPoint(68, 28),
        FanPoint(80, 36),
        FanPoint(88, 41),
        FanPoint(96, 45),
        FanPoint(98, 72),
        FanPoint(102, 92),
    )

    /**
     * Zero-RPM when cool: off at or below 52 °C, on at 58 °C (see [ZeroRpmGate]), at most 36 % up to 92 °C, 38 % at
     * 94 °C and 40 % at 96 °C, ramping higher only for real thermal safety.
     */
    val QUIET_CURVE: List<FanPoint> = listOf(
        FanPoint(52, 0),
        FanPoint(58, 20),
        FanPoint(76, 26),
        FanPoint(92, 36),
        FanPoint(96, 40),
        FanPoint(100, 70),
    )

    /** Off: 0 % at every SoC temperature; only the guards and safety floors spin the fan, until the Thor cools. */
    val OFF_CURVE: List<FanPoint> = listOf(FanPoint(0, 0))

    /** Li-Po battery guard, on in every Voima profile (Custom: when its switch is on). Activates at 40 °C. */
    val BATTERY_GUARD: List<FanPoint> = listOf(
        FanPoint(40, 30),
        FanPoint(42, 55),
        FanPoint(44, 80),
        FanPoint(46, 100),
    )

    /**
     * Board/chassis (`xo-therm`) comfort guard. Off below 70 °C; full speed at 77 °C, one degree under the board's
     * first kernel trip (78 °C). Heavy 3D play (RACIT, Axiom City) holds the board at 71–72 °C, which this keeps
     * near 50 %, about where the vendor's own Smart curve held it (69–72 °C). Starting lower made the fan much louder.
     */
    val SKIN_GUARD: List<FanPoint> = listOf(
        FanPoint(70, 40),
        FanPoint(72, 55),
        FanPoint(74, 75),
        FanPoint(76, 90),
        FanPoint(77, 100),
    )

    fun curveFor(tier: AutoTier): List<FanPoint> = when (tier) {
        AutoTier.QUIET -> QUIET_CURVE
        AutoTier.BALANCED -> BALANCED_CURVE
        AutoTier.PERFORMANCE -> PERFORMANCE_CURVE
    }

    /** The fixed curve of a preset; null for Auto (picks a tier live), Custom (the owner's), Off and Thor stock. */
    fun curveFor(mode: FanMode): List<FanPoint>? = when (mode) {
        FanMode.PERFORMANCE -> PERFORMANCE_CURVE
        FanMode.BALANCED -> BALANCED_CURVE
        FanMode.QUIET -> QUIET_CURVE
        else -> null
    }

    fun batteryGuardFor(mode: FanMode, customEnabled: Boolean = true): List<FanPoint> = when {
        !mode.voimaDriven -> emptyList()
        mode == FanMode.CUSTOM && !customEnabled -> emptyList()
        else -> BATTERY_GUARD
    }

    fun skinGuardFor(mode: FanMode): List<FanPoint> = if (mode.voimaDriven) SKIN_GUARD else emptyList()
}

/** The preset curve Auto runs right now. */
enum class AutoTier { QUIET, BALANCED, PERFORMANCE }

/** What Auto reads each second to judge the workload. */
data class AutoSignals(
    /** A game is in front on the top screen. */
    val gaming: Boolean,
    /** Battery draw in watts; null while charging or unknown. */
    val drawW: Double?,
    /** GPU busy %, or null. */
    val gpuBusy: Int?,
    /** Filtered SoC temperature. */
    val socC: Double?,
    /** An external display is connected. */
    val docked: Boolean,
    /** [drawW] is only the battery's part, on a charger too weak for the load. */
    val drawIsPart: Boolean = false,
)

/**
 * Picks Auto's tier with hysteresis so it never flaps: each tier has an enter threshold and a lower stay threshold.
 * A higher tier must be called for [RISE_S] seconds in a row before Auto moves up; the current tier must miss its stay
 * thresholds for [FALL_S] seconds in a row before Auto drops to the highest tier whose stay thresholds still hold.
 * The draw is smoothed with an EMA so a loading-screen spike does not count.
 */
class AutoTierPicker {
    private var tier: AutoTier? = null
    private var drawEma: Double? = null
    private var rising = 0
    private var falling = 0

    val current: AutoTier? get() = tier

    fun reset() {
        tier = null
        drawEma = null
        rising = 0
        falling = 0
    }

    fun update(s: AutoSignals): AutoTier {
        val draw = s.drawW?.let { w -> (drawEma?.let { it + DRAW_ALPHA * (w - it) } ?: w).also { drawEma = it } }
        if (s.drawW == null) drawEma = null
        val now = s.copy(drawW = draw)
        val cur = tier ?: return enter(now).also { tier = it }
        val up = enter(now)
        if (up > cur) {
            falling = 0
            if (++rising >= RISE_S) return set(up)
            return cur
        }
        rising = 0
        val held = stay(now)
        if (held < cur) {
            if (++falling >= FALL_S) return set(held)
        } else {
            falling = 0
        }
        return cur
    }

    private fun set(t: AutoTier): AutoTier {
        tier = t
        rising = 0
        falling = 0
        return t
    }

    companion object {
        const val RISE_S = 10
        const val FALL_S = 30
        const val DRAW_ALPHA = 0.3

        /** Handheld RACIT draws 10–11 W; Performance is for docked play and real thermal soak above that. */
        const val PERF_ENTER_W = 13.0
        const val PERF_STAY_W = 11.0
        const val PERF_ENTER_C = 97.0
        const val PERF_STAY_C = 92.0

        const val BAL_ENTER_W = 5.5
        const val BAL_STAY_W = 4.2
        const val BAL_ENTER_C = 68.0
        const val BAL_STAY_C = 60.0
        const val BAL_ENTER_GPU = 60
        const val BAL_STAY_GPU = 42

        fun enter(s: AutoSignals): AutoTier = when {
            s.docked || s.over(PERF_ENTER_W, PERF_ENTER_C) -> AutoTier.PERFORMANCE
            s.over(BAL_ENTER_W, BAL_ENTER_C, BAL_ENTER_GPU) || (s.gaming && s.drawW == null) -> AutoTier.BALANCED
            else -> AutoTier.QUIET
        }

        fun stay(s: AutoSignals): AutoTier = when {
            s.docked || s.over(PERF_STAY_W, PERF_STAY_C) -> AutoTier.PERFORMANCE
            s.over(BAL_STAY_W, BAL_STAY_C, BAL_STAY_GPU) || (s.gaming && s.drawW == null) -> AutoTier.BALANCED
            else -> AutoTier.QUIET
        }

        /** A busy GPU raises the tier to Balanced only: heavy handheld games peg it without needing Performance. */
        private fun AutoSignals.over(w: Double, c: Double, gpu: Int? = null) =
            (drawW ?: 0.0) >= w || (socC ?: 0.0) >= c || (gpu != null && (gpuBusy ?: 0) >= gpu)
    }
}

/**
 * Auto's tier, also on a charger too weak for the load. The battery's part of the draw can make a heavy game look light,
 * so there a second picker goes without a power reading and the higher pick runs. The part still counts in the first
 * one: the draw is at least that much, so leaving it out could slow the fan down.
 */
class AutoTierChoice {
    private val asRead = AutoTierPicker()
    private val withoutPart = AutoTierPicker()

    var current: AutoTier? = null
        private set

    fun reset() {
        asRead.reset()
        withoutPart.reset()
        current = null
    }

    fun update(s: AutoSignals): AutoTier =
        maxOf(asRead.update(s), withoutPart.update(if (s.drawIsPart) s.copy(drawW = null) else s)).also { current = it }
}

/**
 * Zero-RPM hysteresis for a curve with 0 % points: the fan stops where the curve is 0 and starts at the temperature of
 * a point that spins it; between two such points it keeps doing what it did, so it never clicks on and off. That holds
 * on both sides of a 0 % point. A curve without one passes through and only records whether the fan spins, so a switch
 * onto a zero-RPM curve mid-band keeps a spinning fan spinning.
 */
class ZeroRpmGate {
    private var spinning = true

    fun reset() {
        spinning = true
    }

    fun apply(points: List<FanPoint>, tempC: Double, percent: Int): Int {
        val p = FanSpeed.sortedByTemp(points)
        if (p.none { it.percent == 0 }) {
            spinning = percent > 0
            return percent
        }
        // Outside the curve its end point counts for both sides.
        val below = p.lastOrNull { it.tempC <= tempC } ?: p.first()
        val above = p.firstOrNull { it.tempC >= tempC } ?: p.last()
        spinning = when {
            percent == 0 || p.none { it.percent > 0 } -> false
            below.percent > 0 && above.percent > 0 -> true
            else -> spinning
        }
        return if (spinning) maxOf(percent, FanSpeed.MIN) else 0
    }
}

/**
 * Zero-RPM hysteresis for the guards. Once a guard or safety floor alone spins the fan (the curve asks for 0, as in
 * Off or Quiet's cool band), the fan keeps at least [FanSpeed.MIN] until every guarded reading is [RELEASE_C] under
 * where its guard starts, so a board hovering at 70 °C never clicks the fan on and off.
 */
class GuardHold {
    private var held = false

    fun reset() {
        held = false
    }

    fun apply(fused: FusionResult, want: FanWant.Driven, rawSocC: Int?, batteryC: Double?, skinC: Double?, thermalStatus: Int): Int {
        if (fused.percent > 0) {
            held = fused.socDuty == 0
            return fused.percent
        }
        val batteryStart = want.batteryGuard.minOfOrNull { it.tempC }?.toDouble() ?: FanSpeed.BATT_WARN_C
        val near = thermalStatus >= FanSpeed.SEVERE ||
            (rawSocC ?: 0) >= FanSpeed.WARM_FLOOR_C - RELEASE_C ||
            (batteryC ?: 0.0) >= batteryStart - RELEASE_C ||
            want.skinGuard.minOfOrNull { it.tempC }?.let { (skinC ?: 0.0) >= it - RELEASE_C } == true
        held = held && near
        return if (held) FanSpeed.MIN else 0
    }

    companion object {
        const val RELEASE_C = 2
    }
}

/** Output of [ThermalFilter.update] for one 1 Hz telemetry sample. */
data class FilteredThermal(
    val rawSocC: Int?,
    val socEmaC: Double?,
    val effectiveSocC: Double?,
    val batteryEmaC: Double?,
    val skinEmaC: Double?,
)

/**
 * Signal conditioning for multi-sensor fan control:
 * - Asymmetric EMA on SoC temperature: fast rise ([socAlphaUp]) catches real load in 2–3 s,
 *   slow fall ([socAlphaDown]) bridges brief loading-screen dips.
 * - Downward backlash hysteresis ([hysteresisC]): [effectiveSocC] tracks peaks immediately and only
 *   descends once the filtered temperature drops more than [hysteresisC] below it, eliminating hunting.
 * - Slow EMA ([auxAlpha]) on battery and skin thermistors.
 */
class ThermalFilter(
    private val socAlphaUp: Double = SOC_ALPHA_UP,
    private val socAlphaDown: Double = SOC_ALPHA_DOWN,
    private val hysteresisC: Double = HYSTERESIS_C,
    private val auxAlpha: Double = AUX_ALPHA,
) {
    private var socEma: Double? = null
    private var effectiveSoc: Double? = null
    private var battEma: Double? = null
    private var skinEma: Double? = null

    fun reset() {
        socEma = null
        effectiveSoc = null
        battEma = null
        skinEma = null
    }

    fun update(r: Readings): FilteredThermal {
        val rawSoc = r.hotterC
        if (rawSoc != null) {
            val prev = socEma
            val next = if (prev == null) {
                rawSoc.toDouble()
            } else {
                val alpha = if (rawSoc > prev) socAlphaUp else socAlphaDown
                prev + alpha * (rawSoc - prev)
            }
            socEma = next
            val eff = effectiveSoc
            effectiveSoc = when {
                eff == null -> next
                next >= eff -> next
                next < eff - hysteresisC -> next + hysteresisC
                else -> eff
            }
        }
        r.batteryC?.let { b ->
            battEma = battEma?.let { it + auxAlpha * (b - it) } ?: b
        }
        r.skinC?.let { sk ->
            skinEma = skinEma?.let { it + auxAlpha * (sk - it) } ?: sk
        }
        return FilteredThermal(rawSoc, socEma, effectiveSoc, battEma, skinEma)
    }

    companion object {
        const val SOC_ALPHA_UP = 0.45
        const val SOC_ALPHA_DOWN = 0.20
        const val HYSTERESIS_C = 2.5
        const val AUX_ALPHA = 0.25
    }
}

/** Result of multi-sensor fan duty fusion. */
data class FusionResult(
    val percent: Int,
    val socDuty: Int,
    val batteryDuty: Int,
    val skinDuty: Int,
    val boostedByBattery: Boolean,
    val boostedBySkin: Boolean,
)

/** Fan speed curve evaluation, multi-sensor fusion, and safety floors. */
object FanSpeed {
    const val MIN = 20
    const val MAX = 100
    const val WARM_FLOOR_C = 98
    const val WARM_FLOOR_PCT = 80
    const val HOT_C = 102
    const val BATT_WARN_C = 43.0
    const val BATT_WARN_PCT = 80
    const val BATT_HOT_C = 45.0
    const val SEVERE = 3
    const val CRITICAL = 4
    const val SEVERE_FLOOR = 70

    internal fun sortedByTemp(points: List<FanPoint>): List<FanPoint> {
        for (i in 1 until points.size) {
            if (points[i].tempC < points[i - 1].tempC) return points.sortedBy { it.tempC }
        }
        return points
    }

    /** A point at Off comes after one that spins the fan. */
    fun stopsWhileWarming(points: List<FanPoint>): Boolean {
        val p = sortedByTemp(points)
        return (1 until p.size).any { p[it].percent == 0 && p[it - 1].percent > 0 }
    }

    /**
     * Straight lines between the points, flat outside them, then [shift], clamped to 20..100. At a 0 % point, between
     * two of them and past one at either end the curve is 0 (fan off, no shift); see [ZeroRpmGate] for the on/off hysteresis.
     */
    fun curve(points: List<FanPoint>, tempC: Double, shift: Int): Int {
        if (points.isEmpty() || !tempC.isFinite()) return MIN
        val p = sortedByTemp(points)
        val raw = when {
            tempC <= p.first().tempC -> p.first().percent.toDouble()
            tempC >= p.last().tempC -> p.last().percent.toDouble()
            else -> {
                val hi = p.indexOfFirst { it.tempC >= tempC }
                val a = p[hi - 1]
                val b = p[hi]
                if (b.tempC == a.tempC) b.percent.toDouble()
                else a.percent + (b.percent - a.percent) * (tempC - a.tempC) / (b.tempC - a.tempC)
            }
        }
        if (raw <= 0.0) return 0
        return (raw + shift).roundToInt().coerceIn(MIN, MAX)
    }

    /**
     * Evaluates a guard curve that returns 0 below its activation threshold (first point's temperature),
     * then linearly interpolates across its points.
     */
    fun guardCurve(points: List<FanPoint>, tempC: Double?): Int {
        if (tempC == null || !tempC.isFinite() || points.isEmpty()) return 0
        val p = sortedByTemp(points)
        if (tempC < p.first().tempC) return 0
        return curve(p, tempC, 0)
    }

    /**
     * Emergency-only safety floors that always win:
     * - 100 % at SoC >= 102 °C, Battery >= 45 °C, or Android CRITICAL (4+)
     * - >= 80 % at SoC >= 98 °C or Battery >= 43 °C
     * - >= 70 % at Android SEVERE (3)
     * - Never between 0 and 20 %: 0 (Zero-RPM) stays 0 when no floor applies.
     */
    fun floors(percent: Int, tempC: Int?, thermalStatus: Int, batteryC: Double? = null): Int {
        var out = percent
        if (thermalStatus == SEVERE) out = maxOf(out, SEVERE_FLOOR)
        if ((tempC ?: 0) >= WARM_FLOOR_C) out = maxOf(out, WARM_FLOOR_PCT)
        if ((batteryC ?: 0.0) >= BATT_WARN_C) out = maxOf(out, BATT_WARN_PCT)
        if ((tempC ?: 0) >= HOT_C || (batteryC ?: 0.0) >= BATT_HOT_C || thermalStatus >= CRITICAL) out = MAX
        return if (out <= 0) 0 else out.coerceIn(MIN, MAX)
    }

    /**
     * Fuses SoC curve/hold output with Battery Guard, Skin/Board Guard, and hard safety floors:
     * `max(socDuty, batteryGuard, skinGuard, safetyFloors)`.
     */
    fun fuse(
        socDuty: Int,
        batteryC: Double?,
        skinC: Double?,
        rawSocC: Int?,
        thermalStatus: Int,
        batteryGuard: List<FanPoint>,
        skinGuard: List<FanPoint>,
    ): FusionResult {
        val battDuty = guardCurve(batteryGuard, batteryC)
        val skinDuty = guardCurve(skinGuard, skinC)
        val combined = maxOf(socDuty, battDuty, skinDuty)
        val finalPct = floors(combined, rawSocC, thermalStatus, batteryC)
        return FusionResult(
            percent = finalPct,
            socDuty = socDuty,
            batteryDuty = battDuty,
            skinDuty = skinDuty,
            boostedByBattery = battDuty > socDuty && battDuty >= skinDuty,
            boostedBySkin = skinDuty > socDuty && skinDuty > battDuty,
        )
    }
}

/**
 * Hold a temperature with a ±[DEADBAND_C] deadband so the fan settles quietly instead of hunting.
 * Starts from the current fan duty (or [DEFAULT_BASE]) rather than jumping to 50 %. One [step] per second.
 */
class FanHold {
    private var base: Double? = null
    private var correction = 0.0

    fun reset() {
        base = null
        correction = 0.0
    }

    fun step(tempC: Int, targetC: Int, currentPercent: Int? = null): Int =
        step(tempC.toDouble(), targetC, currentPercent)

    fun step(tempC: Double, targetC: Int, currentPercent: Int? = null): Int {
        val b = base ?: (currentPercent?.toDouble() ?: DEFAULT_BASE).also { base = it }
        if (!tempC.isFinite()) return (b + correction).roundToInt().coerceIn(FanSpeed.MIN, FanSpeed.MAX)
        val error = tempC - targetC
        val effError = if (abs(error) <= DEADBAND_C) 0.0 else error - sign(error) * DEADBAND_C
        // More than the fan can do would have to be worked off before it reacts to the next change.
        correction = (correction + SLOW * effError).coerceIn(maxOf(-BOUND, FanSpeed.MIN - b), minOf(BOUND, FanSpeed.MAX - b))
        return (b + GAIN * effError + correction).roundToInt().coerceIn(FanSpeed.MIN, FanSpeed.MAX)
    }

    companion object {
        const val DEFAULT_BASE = 35.0
        const val DEADBAND_C = 1.5
        const val GAIN = 3.0
        const val SLOW = 0.12
        const val BOUND = 45.0
    }
}
