package fi.voima.thor.power.auto

import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.power.device.FrameGenEvidence
import fi.voima.thor.power.device.FrameGenMath
import fi.voima.thor.power.device.FrameGenSource
import fi.voima.thor.power.device.FrameRead
import fi.voima.thor.power.device.FrameWindow
import fi.voima.thor.ui.percent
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
    /** [realFps] for the player, without TimeStats' error ([FrameWindow.shownFps]). */
    val realFpsShown: Double = realFps,
) {
    /** Share of handed-over game-layer frames discarded before reaching the screen (0..100). */
    val droppedPercent: Int
        get() = if (source == FrameGenSource.GAME_LAYER && outputFps.isFinite() && shownFps.isFinite() && outputFps > 0 && shownFps < outputFps) {
            ((outputFps - shownFps) / outputFps * 100.0).roundToInt().coerceIn(0, 100)
        } else {
            0
        }
}

/**
 * Follows frame generation in one Auto session from the reads' probes: one every [PROBE_MS] while it's on or the session
 * is new, one after [CONFIRM_MS] while it was seen once, else one every [IDLE_PROBE_MS] (a probe reads SurfaceFlinger's
 * frame timeline, about 110 KB). It turns on when [ON_PROBES] probes see the same multiplier with at most one probe
 * between them that doesn't, and off after [OFF_PROBES] see none, so one odd second doesn't flip it. When many buffers
 * drop while Voimathor's own cap could be the reason, it asks for the cap to be lifted ([testing]) for up to
 * [TEST_PROBES] probes: frame generation seen then turns on at once; nothing seen puts the cap back and waits [BACKOFF_MS], doubling up to [MAX_BACKOFF_MS], before testing again.
 *
 * [enabled] false leaves frame generation unseen: no probes, no readouts, the frame cap untouched.
 */
class FrameGenTracker(private val enabled: Boolean = true) {
    var gen: FrameGen? = null
        private set

    /** True while the cap is lifted to see whether frame generation is behind the dropped buffers. */
    var testing = false
        private set

    private var startedAt: Long? = null
    private var probedAt: Long? = null
    private var candidate: FrameGenEvidence.Seen? = null
    private var seenRun = 0
    private var missRun = 0
    private var candidateMisses = 0
    private var testProbes = 0
    private var testAfter = 0L
    private var backoff = BACKOFF_MS

    /** Buffers handed over per frame shown, at the last probe that saw frame generation in the game layer. */
    private var handedPerShown = 1.0

    /** True when the active FG detection relied on Tier 1/2 periodicity rather than bursts or drops. */
    private var genByPeriodicity = false

    /**
     * Every [PROBE_MS] while bursts/drops FG is on, a cap-test runs or the session is under [EARLY_MS] old, [CONFIRM_MS]
     * after a first sighting (SurfaceFlinger keeps about 2 s of frames, so its next look has new ones), and every
     * [IDLE_PROBE_MS] while nothing is seen or a periodicity-detected FG session is steady (keeps Tier 2 GPU tracing
     * under ~0.7% CPU).
     */
    fun probeDue(now: Long): Boolean {
        if (!enabled) return false
        val started = startedAt ?: now.also { startedAt = it }
        val every = when {
            testing -> PROBE_MS
            gen == null && candidate != null -> CONFIRM_MS
            gen == null && now - started <= EARLY_MS -> PROBE_MS
            gen != null && !genByPeriodicity -> PROBE_MS
            else -> IDLE_PROBE_MS
        }
        return probedAt.let { it == null || now - it >= every }
    }

    /**
     * Whether the next probe should run Tier 2 GPU confirmation even if Tier 1 is flat: during an uncapped cap-test
     * (so a well-paced FG game keeps its cap off), while confirming a first-probe candidate (immune to a momentary
     * `ΔframeReady` phase slip), or while a periodicity-detected FG session is active.
     */
    fun gpuSweepDue(): Boolean = enabled && (testing || (gen == null && candidate != null) || (gen != null && genByPeriodicity))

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
            val byPeriodicity = evidence is FrameGenEvidence.Seen &&
                evidence.source == FrameGenSource.GAME_LAYER &&
                (probe.gpuPeriodicity?.multiplier in FrameGenMath.MIN_MULTIPLIER..FrameGenMath.MAX_MULTIPLIER ||
                    probe.periodicity?.multiplier in FrameGenMath.MIN_MULTIPLIER..FrameGenMath.MAX_MULTIPLIER) &&
                (probe.bursts?.average ?: 1.0) < FrameGenMath.BURSTY
            if (evidence == FrameGenEvidence.Unclear && gen?.source == FrameGenSource.GAME_LAYER) {
                probe.fates?.takeIf { it.presented > 0 && it.presented + it.dropped >= FrameGenMath.MIN_BUFFERS }?.let {
                    handedPerShown = (it.presented + it.dropped).toDouble() / it.presented
                }
            }
            judge(evidence, now, byPeriodicity)
        } else if (read == null && probeDue(now)) {
            probedAt = now
        }
        val g = gen ?: return
        val window = read?.window ?: return
        fun real(fps: Double) = if (g.source == FrameGenSource.OVERLAY) fps else fps * handedPerShown / g.multiplier
        gen = g.copy(realFps = real(window.fps), realFpsShown = real(window.shownFps))
    }

    private fun judge(e: FrameGenEvidence, now: Long, gpuOnly: Boolean = false) {
        when (e) {
            is FrameGenEvidence.Seen -> {
                missRun = 0
                candidateMisses = 0
                seenRun = if (candidate?.multiplier == e.multiplier && candidate?.source == e.source) seenRun + 1 else 1
                candidate = e
                val g = gen
                if (testing || seenRun >= ON_PROBES || (g != null && g.multiplier == e.multiplier && g.source == e.source)) turnOn(e, gpuOnly)
            }
            FrameGenEvidence.CapCouldExplain -> when {
                testing -> missedTest(now)
                now >= testAfter -> {
                    testing = true
                    testProbes = 0
                }
            }
            // Frame generation struggling (most generated frames dropped) still looks like it: keep what is on, start nothing.
            FrameGenEvidence.Unclear -> {
                missCandidate()
                missRun = 0
                if (testing) missedTest(now)
            }
            FrameGenEvidence.None -> {
                missCandidate()
                if (testing) endTest(now)
                if (gen != null && ++missRun >= OFF_PROBES) {
                    gen = null
                    genByPeriodicity = false
                    missRun = 0
                }
            }
        }
    }

    /** One probe that doesn't see a first sighting again can be a stutter; the second in a row ends it. */
    private fun missCandidate() {
        if (gen == null && ++candidateMisses < CANDIDATE_MISSES) return
        seenRun = 0
        candidate = null
        candidateMisses = 0
    }

    private fun turnOn(e: FrameGenEvidence.Seen, byPeriodicity: Boolean) {
        testing = false
        backoff = BACKOFF_MS
        genByPeriodicity = byPeriodicity
        handedPerShown = if (e.source == FrameGenSource.GAME_LAYER && e.shownFps > 0.0 && e.outputFps.isFinite()) {
            e.outputFps / e.shownFps
        } else {
            1.0
        }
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
        /** Whether this build ships frame generation support. */
        const val SHIPS = true
        const val PROBE_MS = 4_000L
        const val CONFIRM_MS = 2_000L
        const val IDLE_PROBE_MS = 12_000L

        /** A new session looks more often: players come back to a game that already generates frames. */
        const val EARLY_MS = 12_000L
        const val ON_PROBES = 2
        const val OFF_PROBES = 5
        const val CANDIDATE_MISSES = 2
        const val TEST_PROBES = 2
        const val BACKOFF_MS = 60_000L
        const val MAX_BACKOFF_MS = 16 * 60_000L
    }
}

/** Frame generation in plain words. */
object FrameGenText {
    /** Under the frame target while frame generation keeps Voimathor's cap off. */
    val PACES: String get() = str(R.string.frame_generation_is_on_the_games_own_cap)

    /** What the target does now, when frame generation makes that something else than usual. */
    fun note(auto: AutoStatus?): String? = when {
        auto?.frameGen == null -> null
        auto.countsOwn -> str(R.string.frame_generation_target_counts_own_frames)
        auto.frameGenPaces -> PACES
        else -> null
    }

    /** Drop share from which readouts note discarded generated frames. */
    const val DROP_NOTE_PERCENT = 15

    /** "FG 2x", where room is tight. */
    fun badge(g: FrameGen): String = "FG ${g.multiplier}x"

    /** "30 rendered · FG 2x", or "40 rendered · FG 3x · 33% dropped" when many generated frames are discarded. */
    fun detail(g: FrameGen): String = buildString {
        if (g.realFpsShown.isFinite()) append(str(R.string.x_rendered, g.realFpsShown.roundToInt())).append(" · ")
        append(badge(g))
        if (g.droppedPercent >= DROP_NOTE_PERCENT) append(" · ").append(str(R.string.x_dropped, percent(g.droppedPercent)))
    }
}
