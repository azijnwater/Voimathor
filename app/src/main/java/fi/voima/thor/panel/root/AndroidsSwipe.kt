package fi.voima.thor.panel.root

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.min

/** Where the finger is on the top screen, in its pixels, at a time of `System.nanoTime()`. */
internal data class TouchSample(val at: Long, val x: Float, val y: Float)

/**
 * The speed of a finger as Android 13's `VelocityTracker` works it out: a parabola through the last 100 ms. Android's own class can't be
 * used, because outside the input system it takes whole milliseconds only, and samples are 11 ms apart.
 */
internal class FingerSpeed {
    private val samples = ArrayDeque<TouchSample>()
    private var last = Long.MIN_VALUE

    fun clear() {
        samples.clear()
        last = Long.MIN_VALUE
    }

    fun add(sample: TouchSample) {
        stopped(sample.at)
        last = sample.at
        if (samples.lastOrNull()?.at == sample.at) samples.removeLast()
        samples.addLast(sample)
        if (samples.size > HISTORY) samples.removeFirst()
    }

    /** Without a sample for this long the finger stood still. */
    fun stopped(at: Long) {
        if (last != Long.MIN_VALUE && at - last >= STOPPED_NS) samples.clear()
    }

    fun x() = speed { it.x }
    fun y() = speed { it.y }

    /** In pixels per millisecond. */
    private inline fun speed(of: (TouchSample) -> Float): Float {
        val now = samples.lastOrNull() ?: return 0f
        val used = samples.filter { now.at - it.at <= HORIZON_NS }
        if (used.size < 2) return 0f
        if (used.size == 2) return (of(used[1]) - of(used[0])) / ((used[1].at - used[0].at) / 1e6f)
        var sx = 0.0; var sxx = 0.0; var sxy = 0.0; var sy = 0.0; var sxxy = 0.0; var sxxx = 0.0; var sxxxx = 0.0
        for (sample in used) {
            val x = (sample.at - now.at) / 1e6
            val y = of(sample).toDouble()
            sx += x; sxx += x * x; sxy += x * y; sy += y; sxxy += x * x * y; sxxx += x * x * x; sxxxx += x * x * x * x
        }
        val n = used.size
        val cxx = sxx - sx * sx / n
        val cxy = sxy - sx * sy / n
        val cxx2 = sxxx - sx * sxx / n
        val cx2y = sxxy - sxx * sy / n
        val cx2x2 = sxxxx - sxx * sxx / n
        val under = cxx * cx2x2 - cxx2 * cxx2
        return if (under == 0.0) 0f else ((cxy * cx2x2 - cx2y * cxx2) / under).toFloat()
    }

    private companion object {
        const val HORIZON_NS = 100_000_000L
        const val STOPPED_NS = 40_000_000L
        const val HISTORY = 20
    }
}

/**
 * Follows a swipe up that Android has taken, and tells when Android sees the pause that brings up its recent apps and what the swipe
 * ends in. The rules and measures are those of Android 13's launcher (`OtherActivityInputConsumer`, `MotionPauseDetector` and
 * `AbsSwipeUpHandler`), which gets its touches once per frame and moved to the time of that frame, so that is done here too.
 */
internal class AndroidsSwipe(density: Float) {
    enum class End { RECENTS, HOME, BACK }

    private val slop = (TOUCH_SLOP_DP * density + .5f).toInt()
    private val verySlow = VERY_SLOW_DP * density
    private val somewhatFast = SOMEWHAT_FAST_DP * density
    private val fast = FAST_DP * density
    private val fling = FLING_DP * density
    private val minUp = MIN_UP_DP * density

    private var start: TouchSample? = null
    private var last = TouchSample(0, 0f, 0f)
    private val whole = FingerSpeed()
    private val pause = FingerSpeed()
    /** Android follows the finger from here on, one event per frame. */
    private var follows = false
    private var passedSlop = false
    private var continues = false
    private val early = mutableListOf<TouchSample>()

    private val waiting = ArrayDeque<TouchSample>()
    private var before: TouchSample? = null
    private var newest: TouchSample? = null
    private var moved: TouchSample? = null

    private var speedBefore: Float? = null
    private var forbidden = true
    private var farEnough = false

    /** Android would show its recent apps if the finger left now. */
    var paused = false
        private set
    /** It paused once, which brings up Android's recent apps while the finger is still down. */
    var everPaused = false
        private set
    /** When the pause comes by itself if the finger gives no sign until then, or -1. */
    var pausesAt = -1L
        private set
    /** It looks like a swipe to the next app. */
    var sideways = false
        private set
    /** It went sideways enough (> 45° from vertical) for Android to go to the next app. */
    val maySwitch: Boolean get() = sideways || abs(side) > up
    /** Samples wait for the next frame. */
    val wantsFrame: Boolean get() = follows && waiting.isNotEmpty()

    val up: Float get() = (start?.y ?: last.y) - last.y
    val side: Float get() = last.x - (start?.x ?: last.x)
    val speedY: Float get() = whole.y()

    fun down(sample: TouchSample) {
        start = sample
        last = sample
        whole.add(sample)
        newest = sample
    }

    fun move(sample: TouchSample) {
        if (start == null) return
        if (follows) {
            waiting.addLast(sample)
            return
        }
        before = newest
        newest = sample
        whole.add(sample)
        last = sample
        if (up * up + side * side >= SLOP_SQUARES * slop * slop) {
            passedSlop = true
            follows = true
            look(listOf(sample), sample.at)
        } else {
            early += sample
        }
    }

    /** Android took the touch. Before the slop it does so when the swipe before this one is still moving. */
    fun taken() {
        if (follows || start == null) return
        continues = true
        follows = true
        for (sample in early) look(listOf(sample), sample.at)
    }

    /** A frame of the screen that began at [at]. */
    fun frame(at: Long) {
        if (!wantsFrame) return
        val until = at - BEFORE_FRAME_NS
        val samples = mutableListOf<TouchSample>()
        while (waiting.isNotEmpty() && waiting.first().at <= until) samples += take(waiting.removeFirst())
        if (samples.isEmpty()) return
        atFrame(until)?.let { samples += it }
        whole(samples)
        look(samples, at)
    }

    /** The finger left. Null when Android never followed it. */
    fun up(at: Long): End? {
        if (!follows) return null
        if (waiting.isNotEmpty()) {
            val samples = waiting.map(::take)
            waiting.clear()
            whole(samples)
            look(samples, at)
        }
        whole.stopped(at)
        pausesAt = -1
        val y = whole.y()
        return when {
            paused -> End.RECENTS
            abs(y) > fling -> if (y < 0) End.HOME else End.BACK
            farEnough && !sideways && abs(y) < verySlow -> End.RECENTS
            y >= 0 || !farEnough -> End.BACK
            else -> End.HOME
        }
    }

    /**
     * Over the home screen "home" does nothing, so any clear upward swipe opens recent apps there,
     * even when fast. Short touches, sideways ones and pulled-back ones still stay out.
     */
    fun opensOverHome(end: End) = end == End.HOME && farEnough && !sideways && !maySwitch

    /** No touch came for a while. */
    fun still(at: Long) {
        if (pausesAt in 0..at) {
            pausesAt = -1
            set(true)
        }
    }

    private fun whole(samples: List<TouchSample>) = samples.forEach(whole::add)

    /** One raw sample, where Android's last guess has already gone past it. */
    private fun take(sample: TouchSample): TouchSample {
        before = newest
        newest = sample
        val guess = moved ?: return sample
        if (sample.at < guess.at) return sample.copy(x = guess.x, y = guess.y)
        moved = null
        return sample
    }

    /** Where the finger is at [at], between two samples or a little past the last one. */
    private fun atFrame(at: Long): TouchSample? {
        val now = newest ?: return null
        val next = waiting.firstOrNull()
        val sample = if (next != null) {
            val apart = next.at - now.at
            if (apart < MIN_APART_NS) return null
            between(now, next, (at - now.at).toFloat() / apart, at)
        } else {
            val old = before ?: return null
            val apart = now.at - old.at
            if (apart < MIN_APART_NS || apart > MAX_APART_NS) return null
            val then = min(at, now.at + min(apart / 2, MAX_AHEAD_NS))
            between(now, old, (now.at - then).toFloat() / apart, then)
        }
        moved = sample
        return sample
    }

    private fun between(a: TouchSample, b: TouchSample, part: Float, at: Long) =
        TouchSample(at, a.x + (b.x - a.x) * part, a.y + (b.y - a.y) * part)

    private fun look(samples: List<TouchSample>, now: Long) {
        last = samples.last()
        if (!passedSlop && up * up + side * side >= SLOP_SQUARES * slop * slop) passedSlop = true
        sideways = continues && !passedSlop || Math.toDegrees(atan((up / abs(side)).toDouble())) <= SIDEWAYS_DEGREES
        farEnough = up >= minUp
        forbidden = !farEnough || sideways
        set(paused)
        pausesAt = now + STILL_NS
        samples.forEach(pause::add)
        val speed = pause.y()
        speedBefore?.let { check(speed, it) }
        speedBefore = speed
    }

    private fun check(signed: Float, signedBefore: Float) {
        val speed = abs(signed)
        val previous = abs(signedBefore)
        set(
            when {
                paused -> speed < fast || previous < fast
                speed < verySlow && previous < verySlow -> true
                (signed < 0) != (signedBefore < 0) -> false
                else -> !everPaused && speed < SLOWED_TO * previous && speed < somewhatFast
            },
        )
    }

    private fun set(now: Boolean) {
        paused = now && !forbidden
        if (paused) everPaused = true
    }

    private companion object {
        const val TOUCH_SLOP_DP = 8f
        const val SLOP_SQUARES = 2f
        const val VERY_SLOW_DP = .0285f
        const val SOMEWHAT_FAST_DP = .285f
        const val FAST_DP = 1.4f
        const val FLING_DP = .5f
        const val MIN_UP_DP = 36f
        const val SLOWED_TO = .6f
        const val SIDEWAYS_DEGREES = 15.0
        const val STILL_NS = 300_000_000L
        const val BEFORE_FRAME_NS = 5_000_000L
        const val MIN_APART_NS = 2_000_000L
        const val MAX_APART_NS = 20_000_000L
        const val MAX_AHEAD_NS = 8_000_000L
    }
}
