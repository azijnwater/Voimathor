package fi.voima.thor.panel.ui

/**
 * Pure OLED burn-in protection primitives for the Thor bottom-screen panel:
 * - [OledPixelShift]: deterministic 8-point orbital pixel shift (±2 dp / ±3 dp) advancing every 60 s.
 * - [OledIdleAutoDim]: idle auto-dim timing and scrim parameters (60 s idle -> 70% dark scrim).
 */
data class OledShiftOffset(val xDp: Float, val yDp: Float)

object OledPixelShift {
    /** Interval between orbital shift steps while the panel is visible. */
    const val STEP_INTERVAL_MS: Long = 60_000L

    /** Smooth transition duration between adjacent orbital positions. */
    const val TRANSITION_DURATION_MS: Int = 900

    /** Maximum horizontal shift amplitude in dp. */
    const val MAX_OFFSET_X_DP: Float = 3f

    /** Maximum vertical shift amplitude in dp. */
    const val MAX_OFFSET_Y_DP: Float = 2f

    /**
     * Deterministic 8-point orbital path covering all quadrants within ±3 dp horizontally
     * and ±2 dp vertically, starting at neutral (0, 0) on step 0 so opening the panel
     * never jumps on frame 1.
     */
    val ORBIT: List<OledShiftOffset> = listOf(
        OledShiftOffset(0f, 0f),
        OledShiftOffset(2f, -1f),
        OledShiftOffset(3f, 0f),
        OledShiftOffset(2f, 2f),
        OledShiftOffset(0f, 2f),
        OledShiftOffset(-2f, 2f),
        OledShiftOffset(-3f, 0f),
        OledShiftOffset(-2f, -2f),
    )

    /** Returns the deterministic orbital offset for [step], wrapping cleanly for any integer index. */
    fun offsetForStep(step: Int): OledShiftOffset = ORBIT[Math.floorMod(step, ORBIT.size)]

    /** Whether pixel shift should actively run for the current panel state. */
    fun isActive(
        enabled: Boolean,
        tileEditActive: Boolean,
        setupCompanionActive: Boolean,
    ): Boolean = enabled && !tileEditActive && !setupCompanionActive
}

object OledIdleAutoDim {
    /** Idle duration without touch or key interaction before dimming engages. */
    const val IDLE_TIMEOUT_MS: Long = 60_000L

    /** Target black scrim alpha when dimmed (~70% OLED luminance reduction). */
    const val DIM_SCRIM_ALPHA: Float = 0.70f

    /** Smooth fade-in duration when entering idle dim. */
    const val DIM_FADE_IN_MS: Int = 800

    /** Snappy wake fade-out duration on any touch or key interaction. */
    const val WAKE_FADE_OUT_MS: Int = 150

    /** Whether idle auto-dim should actively run for the current panel state. */
    fun isActive(
        enabled: Boolean,
        tileEditActive: Boolean,
        setupPreviewActive: Boolean,
        setupCompanionActive: Boolean,
    ): Boolean = enabled && !tileEditActive && !setupPreviewActive && !setupCompanionActive

    /** Returns true when [nowMs] has reached or exceeded [timeoutMs] since [lastInteractionMs]. */
    fun shouldDim(
        lastInteractionMs: Long,
        nowMs: Long,
        timeoutMs: Long = IDLE_TIMEOUT_MS,
    ): Boolean = (nowMs - lastInteractionMs) >= timeoutMs

    /** Remaining milliseconds until idle dim engages (0 when already past timeout). */
    fun remainingMs(
        lastInteractionMs: Long,
        nowMs: Long,
        timeoutMs: Long = IDLE_TIMEOUT_MS,
    ): Long = (timeoutMs - (nowMs - lastInteractionMs)).coerceAtLeast(0L)
}
