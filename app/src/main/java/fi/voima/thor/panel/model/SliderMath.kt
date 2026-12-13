package fi.voima.thor.panel.model

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure conversion and anti-jitter math for brightness, volume, and stick-light sliders.
 */
object SliderMath {
    const val ADJUSTED_BRIGHTNESS_DELTA_THRESHOLD: Float = 0.005f

    /**
     * Maps a linear brightness value in `[min, max]` to an integer percentage in `0..100`.
     */
    fun linearToPercent(
        value: Float,
        min: Float = 0f,
        max: Float = 1f,
    ): Int {
        if (!value.isFinite() || !min.isFinite() || !max.isFinite() || max <= min) return 0
        return (((value - min) / (max - min)) * 100f).roundToInt().coerceIn(0, 100)
    }

    /**
     * Maps an integer percentage (`0..100`) to a linear brightness value in `[min, max]`,
     * clamped to `0f..1f`.
     */
    fun percentToLinear(
        percent: Int,
        min: Float = 0f,
        max: Float = 1f,
    ): Float {
        if (!min.isFinite() || !max.isFinite() || max <= min) return 0f
        val p = percent.coerceIn(0, 100)
        return (min + (p / 100f) * (max - min)).coerceIn(0f, 1f)
    }

    /**
     * Returns `true` when Android's live `adjustedBrightness` diverges from `brightness` by more
     * than `0.005f` (e.g. while the user drags Quick Settings brightness on Display 0).
     */
    fun shouldDisplayAdjustedBrightness(brightness: Float, adjustedBrightness: Float): Boolean {
        if (!brightness.isFinite() || !adjustedBrightness.isFinite()) return false
        return abs(adjustedBrightness - brightness) > ADJUSTED_BRIGHTNESS_DELTA_THRESHOLD
    }

    /** Maps a percentage (`0..100`) to a discrete integer volume step in `[minStep, maxStep]`. */
    fun percentToStep(
        percent: Int,
        minStep: Int = 0,
        maxStep: Int = 15,
    ): Int {
        if (maxStep <= minStep) return minStep
        val p = percent.coerceIn(0, 100)
        return (minStep + (p / 100f) * (maxStep - minStep)).roundToInt().coerceIn(minStep, maxStep)
    }

    /** Maps a discrete integer volume step in `[minStep, maxStep]` to a percentage (`0..100`). */
    fun stepToPercent(
        step: Int,
        minStep: Int = 0,
        maxStep: Int = 15,
    ): Int {
        if (maxStep <= minStep) return 0
        return (((step - minStep).toFloat() / (maxStep - minStep)) * 100f)
            .roundToInt()
            .coerceIn(0, 100)
    }

    /**
     * Step-rounding hysteresis for volume sliders: if [cachedPercent] already rounds to
     * [hardwareStep], keeps [cachedPercent] unchanged to avoid slider jitter.
     */
    fun reconcileStepPercent(
        cachedPercent: Int,
        hardwareStep: Int,
        minStep: Int = 0,
        maxStep: Int = 15,
    ): Int {
        val clampedCache = cachedPercent.coerceIn(0, 100)
        val clampedStep = hardwareStep.coerceIn(minStep, maxStep)
        return if (percentToStep(clampedCache, minStep, maxStep) == clampedStep) {
            clampedCache
        } else {
            stepToPercent(clampedStep, minStep, maxStep)
        }
    }

    /**
     * Percentage hysteresis (e.g. 1% for LED brightness) that suppresses rounding jitter when
     * [measuredPercent] stays within [tolerancePercent] of [cachedPercent].
     */
    fun reconcileWithHysteresis(
        cachedPercent: Int,
        measuredPercent: Int,
        tolerancePercent: Int = 1,
    ): Int {
        val cached = cachedPercent.coerceIn(0, 100)
        val measured = measuredPercent.coerceIn(0, 100)
        val tol = tolerancePercent.coerceAtLeast(0)
        return if (abs(measured - cached) <= tol) cached else measured
    }
}

/**
 * Dual-slider linkage state shared by Brightness (Top / Bottom / Dual) and Volume
 * (Primary / Secondary / Dual).
 */
data class DualSliderState(
    val primaryPercent: Int = 50,
    val secondaryPercent: Int = 50,
    val dualPercent: Int = 50,
    val isDualActive: Boolean = true,
) {
    /** User dragged or tapped the Dual slider: syncs both channels and activates dual linkage. */
    fun setDual(percent: Int): DualSliderState {
        val p = percent.coerceIn(0, 100)
        return DualSliderState(
            primaryPercent = p,
            secondaryPercent = p,
            dualPercent = p,
            isDualActive = true,
        )
    }

    /** User adjusted the primary (top) slider individually: breaks dual linkage. */
    fun setPrimary(percent: Int): DualSliderState = copy(
        primaryPercent = percent.coerceIn(0, 100),
        isDualActive = false,
    )

    /** User adjusted the secondary (bottom) slider individually: breaks dual linkage. */
    fun setSecondary(percent: Int): DualSliderState = copy(
        secondaryPercent = percent.coerceIn(0, 100),
        isDualActive = false,
    )

    /**
     * Applies an external hardware update. Breaks [isDualActive] whenever primary, secondary, and
     * dual values diverge.
     */
    fun onExternalUpdate(
        primaryPercent: Int = this.primaryPercent,
        secondaryPercent: Int = this.secondaryPercent,
        dualPercent: Int = this.dualPercent,
    ): DualSliderState {
        val pri = primaryPercent.coerceIn(0, 100)
        val sec = secondaryPercent.coerceIn(0, 100)
        val dual = dualPercent.coerceIn(0, 100)
        val diverged = pri != sec || pri != dual
        return DualSliderState(
            primaryPercent = pri,
            secondaryPercent = sec,
            dualPercent = dual,
            isDualActive = if (diverged) false else isDualActive,
        )
    }
}

/** Outcome of writing brightness to a display that may currently be OLED-blanked. */
sealed interface BrightnessWriteDecision {
    /** Display is active: apply [linearValue] to DisplayManager immediately. */
    data class ApplyNow(
        val nextState: BrightnessDeferralState,
        val linearValue: Float,
        val temporary: Boolean,
    ) : BrightnessWriteDecision

    /**
     * Display is blanked: do not write to DisplayManager; stash [linearValue] in [nextState] to
     * apply on unblank, and update the helper's saved brightness when [updateSavedBrightness] is
     * `true` (committed writes).
     */
    data class Defer(
        val nextState: BrightnessDeferralState,
        val linearValue: Float,
        val updateSavedBrightness: Boolean,
    ) : BrightnessWriteDecision
}

/**
 * Pure deferral tracker for OLED-blanked displays (Display 0 in Bottom-only mode, Display 4 in
 * Top-only mode).
 */
data class BrightnessDeferralState(
    val blankedDisplayIds: Set<Int> = emptySet(),
    val pendingLinearByDisplay: Map<Int, Float> = emptyMap(),
) {
    /** Returns `true` when brightness reads should return the cached percentage rather than `0`. */
    fun shouldUseCachedRead(displayId: Int, interactive: Boolean): Boolean =
        !interactive || displayId in blankedDisplayIds

    /** Marks [displayId] as currently OLED-blanked. */
    fun onDisplayBlanked(displayId: Int): BrightnessDeferralState =
        copy(blankedDisplayIds = blankedDisplayIds + displayId)

    /**
     * Marks [displayId] as unblanked and pops any deferred linear brightness write to flush now.
     */
    fun onDisplayUnblanked(displayId: Int): Pair<BrightnessDeferralState, Float?> {
        val pending = pendingLinearByDisplay[displayId]
        val next = copy(
            blankedDisplayIds = blankedDisplayIds - displayId,
            pendingLinearByDisplay = pendingLinearByDisplay - displayId,
        )
        return next to pending
    }

    /** Decides whether a brightness write to [displayId] should apply now or be deferred. */
    fun onWrite(
        displayId: Int,
        linearValue: Float,
        temporary: Boolean,
    ): BrightnessWriteDecision {
        val clamped = if (linearValue.isFinite()) linearValue.coerceIn(0f, 1f) else 0f
        return if (displayId in blankedDisplayIds) {
            val next = copy(pendingLinearByDisplay = pendingLinearByDisplay + (displayId to clamped))
            BrightnessWriteDecision.Defer(
                nextState = next,
                linearValue = clamped,
                updateSavedBrightness = !temporary,
            )
        } else {
            BrightnessWriteDecision.ApplyNow(
                nextState = this,
                linearValue = clamped,
                temporary = temporary,
            )
        }
    }
}
