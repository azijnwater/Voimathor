package fi.voima.thor.power.auto

import fi.voima.thor.power.device.FrameGenEvidence
import fi.voima.thor.power.device.FrameGenMath
import fi.voima.thor.power.device.FrameGenSource
import fi.voima.thor.power.device.FrameRead
import kotlin.math.roundToInt

/** Frame generation in the game in front. */
data class FrameGen(
    val multiplier: Int,
    /** Frames the game rendered itself per second, at the last read. */
    val realFps: Double,
    /** Frames handed to the screen per second, at the last probe. */
    val outputFps: Double,
    val source: FrameGenSource,
    /** The overlay's layer for [FrameGenSource.OVERLAY]. */
    val overlay: String? = null,
    /** Frames actually shown on screen per second, at the last probe. */
    val shownFps: Double = outputFps,
) {
    /** Share of handed-over game-layer frames discarded before reaching the screen (0..100). */
    val droppedPercent: Int
        get() = if (source == FrameGenSource.GAME_LAYER && outputFps > 0 && shownFps < outputFps) {
            ((outputFps - shownFps) / outputFps * 100.0).roundToInt().coerceIn(0, 100)
        } else {
            0
        }
}

/**
 * Follows frame generation in one Auto session from the reads' probes, one every [PROBE_MS] while it's on or seen
 * once, else one every [IDLE_PROBE_MS] (a probe reads SurfaceFlinger's frame timeline, about 110 KB). It turns on after
 * [ON_PROBES] probes in a row see the same multiplier and off after [OFF_PROBES] see none, so one odd second doesn't
 * flip it. When many buffers drop while Voimathor's own cap could be the reason, it asks for the cap to be lifted
 * ([testing]) for up to [TEST_PROBES] probes: frame generation seen then turns on at once; nothing seen puts the cap
 * back and waits [BACKOFF_MS], doubling up to [MAX_BACKOFF_MS], before testing again.
 */
/** [enabled] false leaves frame generation unseen: no probes, no readouts, the frame cap untouched. */
class FrameGenTracker(private val enabled: Boolean = true) {
    var gen: FrameGen? = null
        private set

    /** True while the cap is lifted to see whether frame generation is behind the dropped buffers. */
    var testing = false
        private set

    private var probedAt: Long? = null
    private var candidate: FrameGenEvidence.Seen? = null
    private var seenRun = 0
    private var missRun = 0
    private var testProbes = 0
    private var testAfter = 0L
    private var backoff = BACKOFF_MS

    /** Buffers handed over per frame shown, at the last probe that saw frame generation in the game layer. */
    private var handedPerShown = 1.0

    /** Every [PROBE_MS] while frame generation is on or being weighed, every [IDLE_PROBE_MS] while nothing is seen. */
    fun probeDue(now: Long): Boolean {
        if (!enabled) return false
        val every = if (gen == null && candidate == null && !testing) IDLE_PROBE_MS else PROBE_MS
        return probedAt.let { it == null || now - it >= every }
    }

    /** Resets cap-test backoff when the frame target or refresh rate changes mid-session. */
    fun onTargetChanged() {
        testAfter = 0L
        backoff = BACKOFF_MS
    }

    /** Takes every read of the session. [capFps] is the cap Voimathor holds on the game now, null when none. */
    fun onRead(read: FrameRead?, screenHz: Int, capFps: Int?, now: Long) {
        if (!enabled) return
        val probe = read?.probe
        if (probe != null) {
            probedAt = now
            val evidence = FrameGenMath.judge(read.window.fps, probe, screenHz, capFps)
            if (evidence == FrameGenEvidence.Unclear && gen?.source == FrameGenSource.GAME_LAYER) {
                probe.fates?.takeIf { it.presented > 0 && it.presented + it.dropped >= FrameGenMath.MIN_BUFFERS }?.let {
                    handedPerShown = (it.presented + it.dropped).toDouble() / it.presented
                }
            }
            judge(evidence, now)
        } else if (read == null && probeDue(now)) {
            probedAt = now
        }
        val g = gen ?: return
        val fps = read?.window?.fps ?: return
        gen = g.copy(realFps = if (g.source == FrameGenSource.OVERLAY) fps else fps * handedPerShown / g.multiplier)
    }

    private fun judge(e: FrameGenEvidence, now: Long) {
        when (e) {
            is FrameGenEvidence.Seen -> {
                missRun = 0
                seenRun = if (candidate?.multiplier == e.multiplier && candidate?.source == e.source) seenRun + 1 else 1
                candidate = e
                val g = gen
                if (testing || seenRun >= ON_PROBES || (g != null && g.multiplier == e.multiplier && g.source == e.source)) turnOn(e)
            }
            FrameGenEvidence.CapCouldExplain -> when {
                gen != null -> Unit
                testing -> missedTest(now)
                now >= testAfter -> {
                    testing = true
                    testProbes = 0
                }
            }
            // Frame generation struggling (most generated frames dropped) still looks like it: keep what is on, start nothing.
            FrameGenEvidence.Unclear -> {
                seenRun = 0
                candidate = null
                missRun = 0
                if (testing) missedTest(now)
            }
            FrameGenEvidence.None -> {
                seenRun = 0
                candidate = null
                if (testing) endTest(now)
                if (gen != null && ++missRun >= OFF_PROBES) {
                    gen = null
                    missRun = 0
                }
            }
        }
    }

    private fun turnOn(e: FrameGenEvidence.Seen) {
        testing = false
        backoff = BACKOFF_MS
        handedPerShown = if (e.source == FrameGenSource.GAME_LAYER) e.outputFps / e.shownFps else 1.0
        gen = FrameGen(e.multiplier, e.realFps, e.outputFps, e.source, e.overlay, e.shownFps)
    }

    private fun missedTest(now: Long) {
        if (++testProbes < TEST_PROBES) return
        endTest(now)
    }

    private fun endTest(now: Long) {
        testing = false
        testAfter = now + backoff
        backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
    }

    companion object {
        /** Whether this build ships frame generation support. Off for 1.3.x nightlies until detection v2 lands. */
        const val SHIPS = false
        const val PROBE_MS = 4_000L
        const val IDLE_PROBE_MS = 12_000L
        const val ON_PROBES = 2
        const val OFF_PROBES = 5
        const val TEST_PROBES = 2
        const val BACKOFF_MS = 60_000L
        const val MAX_BACKOFF_MS = 16 * 60_000L
    }
}

/** Frame generation in plain words. */
object FrameGenText {
    /** Under the frame target while frame generation keeps Voimathor's cap off. */
    const val PACES = "Frame generation is on: the game's own cap sets the pace."

    /** Drop share from which readouts note discarded generated frames. */
    const val DROP_NOTE_PERCENT = 15

    /** "FG 2x", where room is tight. */
    fun badge(g: FrameGen): String = "FG ${g.multiplier}x"

    /** "30 rendered · FG 2x", or "40 rendered · FG 3x · 33% dropped" when many generated frames are discarded. */
    fun detail(g: FrameGen): String = buildString {
        append(g.realFps.roundToInt()).append(" rendered · ").append(badge(g))
        if (g.droppedPercent >= DROP_NOTE_PERCENT) append(" · ").append(g.droppedPercent).append("% dropped")
    }
}
