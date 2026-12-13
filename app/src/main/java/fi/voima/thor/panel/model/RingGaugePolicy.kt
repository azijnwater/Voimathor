package fi.voima.thor.panel.model

import java.util.Locale
import kotlin.math.abs

/** Action chosen by [RingGaugePolicy] when a ring gauge's target fraction updates. */
sealed interface RingGaugeUpdate {
    /** Delta below `0.5%` (with non-zero target): skip redraw to protect 120 Hz pacing. */
    data object Skip : RingGaugeUpdate

    /** Moderate delta (`0.5%..<5%`): snap directly to [targetFraction] in a single frame. */
    data class Snap(val targetFraction: Float) : RingGaugeUpdate

    /** Initial fill or significant delta (`>=5%`): animate over [durationMs] with quadratic ease-out. */
    data class Animate(
        val fromFraction: Float,
        val toFraction: Float,
        val durationMs: Int = RingGaugePolicy.ANIMATION_DURATION_MS,
    ) : RingGaugeUpdate
}

/**
 * Anti-jitter update policy, quadratic ease-out interpolation, and compact value formatter for
 * telemetry ring gauges.
 */
object RingGaugePolicy {
    const val SKIP_DELTA_THRESHOLD: Float = 0.005f
    const val ANIMATE_DELTA_THRESHOLD: Float = 0.05f
    private const val THRESHOLD_EPSILON: Float = 1e-5f
    const val ANIMATION_DURATION_MS: Int = 300
    const val MAX_VALUE_CHARS: Int = 5

    /**
     * Decides whether a ring gauge should skip, snap, or animate from [currentFraction] to
     * [targetFraction].
     *
     * Rules:
     * - Initial fill (`isInitial == true`): animate over `300 ms` (or snap if already `0` -> `0`).
     * - Non-initial delta `< 0.5%` when `targetFraction != 0f`: skip.
     * - Non-initial `targetFraction == 0f` when already `0f`: skip.
     * - Non-initial delta `< 5%`: snap in a single frame.
     * - Non-initial delta `>= 5%`: animate over `300 ms`.
     */
    fun decide(
        currentFraction: Float,
        targetFraction: Float,
        isInitial: Boolean,
    ): RingGaugeUpdate {
        val current = if (currentFraction.isFinite()) currentFraction.coerceIn(-1f, 1f) else 0f
        val target = if (targetFraction.isFinite()) targetFraction.coerceIn(-1f, 1f) else 0f
        val delta = abs(target - current)

        if (isInitial) {
            return if (delta == 0f) {
                RingGaugeUpdate.Snap(target)
            } else {
                RingGaugeUpdate.Animate(
                    fromFraction = current,
                    toFraction = target,
                    durationMs = ANIMATION_DURATION_MS,
                )
            }
        }

        if (target == 0f && current == 0f) {
            return RingGaugeUpdate.Skip
        }
        if (target != 0f && delta < SKIP_DELTA_THRESHOLD - THRESHOLD_EPSILON) {
            return RingGaugeUpdate.Skip
        }
        if (delta < ANIMATE_DELTA_THRESHOLD - THRESHOLD_EPSILON) {
            return RingGaugeUpdate.Snap(target)
        }
        return RingGaugeUpdate.Animate(
            fromFraction = current,
            toFraction = target,
            durationMs = ANIMATION_DURATION_MS,
        )
    }

    /** Quadratic ease-out curve: `1 - (1 - t)^2` for `t` clamped to `[0, 1]`. */
    fun easeOutQuad(t: Float): Float {
        val clamped = if (t.isFinite()) t.coerceIn(0f, 1f) else 0f
        val inv = 1f - clamped
        return 1f - inv * inv
    }

    /** Interpolates between [from] and [to] at normalized time [t] using [easeOutQuad]. */
    fun interpolate(from: Float, to: Float, t: Float): Float =
        from + (to - from) * easeOutQuad(t)

    /**
     * Formats a ring gauge reading into at most 5 characters:
     * - `0` for zero / non-finite values
     * - `%.2f` when `|v| < 10`
     * - `%.1f` when `10 <= |v| < 100`
     * - `%.0f` when `|v| >= 100`
     */
    fun formatValue(value: Float): String {
        if (!value.isFinite() || value == 0f) return "0"
        val magnitude = abs(value)
        val raw = when {
            magnitude < 10f -> String.format(Locale.US, "%.2f", value)
            magnitude < 100f -> String.format(Locale.US, "%.1f", value)
            else -> String.format(Locale.US, "%.0f", value)
        }
        return if (raw.length <= MAX_VALUE_CHARS) {
            raw
        } else {
            raw.take(MAX_VALUE_CHARS).trimEnd('.')
        }
    }
}
