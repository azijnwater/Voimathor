package fi.voima.thor.power.auto

import kotlin.math.min

/**
 * What the frame target asks of a game with frame generation. The target means the game's own frames, as far as the screen
 * can show them with the generated ones: 40 with 3x is 120 shown, and 60 with 3x on 120 Hz is 40 of its own.
 *
 * Only 60 with 2x on 120 Hz can be meant either way: a game of 60 shown as 120, or one of 30 shown as 60. There Auto goes
 * for its own 60 first. A game that stays far under it for [SETTLE_TICKS] gets the 60 shown instead ([settled]), and another
 * try after 2, 4, 8 and then every 16 minutes. One that held its own 60 before gets [SETTLE_HELD_TICKS]: a cutscene at 30 is
 * no reason to slow the GPU down.
 */
internal class FrameGoal(private var targetFps: Int) {
    /** The rate Auto holds: the game's own frames when [own], else the shown ones. */
    var fps = targetFps.toDouble()
        private set

    /** Frames on screen that go with [fps]. */
    var shown = targetFps
        private set
    var own = false
        private set
    var settled = false
        private set

    private var multiplier: Int? = null
    private var hz: Int? = null
    private var tick = 0L
    private var short = 0
    private var held = 0
    private var hasHeld = false
    private var settles = 0
    private var retryAt = 0L

    /** The target can be meant either way, and the game's own frames are what Auto goes for now. */
    val unsure: Boolean get() = own && multiplier?.let { shown > targetFps && targetFps / it >= FrameTarget.MIN_FPS } == true

    fun retarget(fps: Int) {
        targetFps = fps
        restart()
        set()
    }

    /** Follows one second of the game. True when the rate to hold changed. */
    fun step(s: AutoSample): Boolean {
        tick++
        val before = fps to own
        if (s.frameGen != multiplier || s.screenHz != hz) {
            multiplier = s.frameGen
            hz = s.screenHz
            restart()
        }
        if (settled && tick >= retryAt) settled = false
        set()
        if (unsure && s.rendering) judge(rate(s))
        return before != fps to own
    }

    /** The rate of [s] that counts against [fps]. */
    fun rate(s: AutoSample): Double {
        if (!own) return s.fps
        return s.realFps?.takeIf { it.isFinite() } ?: (s.fps / (multiplier ?: 1))
    }

    private fun judge(rate: Double) {
        held = if (rate >= fps - AutoController.MISS_FPS) held + 1 else 0
        if (held >= HELD_TICKS) {
            hasHeld = true
            settles = 0
        }
        short = if (rate <= fps * AutoController.FAR_UNDER) short + 1 else 0
        if (short < if (hasHeld) SETTLE_HELD_TICKS else SETTLE_TICKS) return
        settled = true
        hasHeld = false
        retryAt = tick + SpeedTry.pause(++settles)
        set()
    }

    private fun restart() {
        settled = false
        hasHeld = false
        settles = 0
        short = 0
        held = 0
    }

    private fun set() {
        val m = multiplier
        val screen = hz
        shown = if (m == null || screen == null || settled) targetFps else min(targetFps * m, screen).coerceAtLeast(targetFps)
        own = m != null && shown > targetFps
        fps = if (own && m != null) shown.toDouble() / m else targetFps.toDouble()
        if (!unsure) {
            short = 0
            held = 0
        }
    }

    companion object {
        const val SETTLE_TICKS = 30
        const val SETTLE_HELD_TICKS = 120
        const val HELD_TICKS = 60
    }
}
