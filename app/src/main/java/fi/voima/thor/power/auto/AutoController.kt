package fi.voima.thor.power.auto

import fi.voima.thor.power.store.Priority

/** One second of a game: what the controller steps on. */
data class AutoSample(
    /** Present rate of the game layer this second. */
    val fps: Double,
    /** Late frames this second. */
    val late: Long,
    /** False when no frames came at all. */
    val rendering: Boolean,
    val gpuBusy: Int,
    /** The busiest single core's busy %. */
    val busiestCore: Int,
    val cpuC: Int? = null,
    val gpuC: Int? = null,
    /** `PowerManager.THERMAL_STATUS_*`. */
    val thermalStatus: Int = 0,
    /** Late frames this second that came exactly one refresh late. */
    val repeats: Long = 0,
    /** Frame generation's multiplier while it's on, else null. */
    val frameGen: Int? = null,
    /** Frames the game rendered itself this second while frame generation is on. */
    val realFps: Double? = null,
    /** All the Thor draws, in watts; null when that isn't known. */
    val drawW: Double? = null,
)

/** The controller's output after a step. */
data class AutoStep(
    val gpuLevel: Int,
    val park: Boolean,
    val cooling: Boolean,
    val notRendering: Boolean,
    /** The watt limit keeps the GPU from going faster. */
    val limited: Boolean = false,
)

/** How cautious Auto is, per priority. */
data class PriorityRule(val steadyTicks: Int, val busyUnder: Int, val lateAllowed: Int) {
    companion object {
        fun of(p: Priority) = when (p) {
            Priority.EFFICIENT -> PriorityRule(5, 85, 3)
            Priority.BALANCED -> PriorityRule(8, 80, 2)
            Priority.SMOOTH -> PriorityRule(12, 70, 1)
        }
    }
}

/**
 * Holds [targetFps] at the lowest GPU level that keeps frames on time, and parks the big core while the
 * game doesn't need it. Levels count from 0 (fastest) to [slowest]. Stepped once per second; ticks are seconds.
 * [wattLimit] is the most the Thor may draw, 0 for no limit; it wins over the frame target.
 * [fromMemory] says [startLevel] came from a remembered level, which a miss in the first 10 ticks forgets.
 */
class AutoController(
    private val slowest: Int,
    targetFps: Int,
    priority: Priority,
    park: Boolean,
    startLevel: Int = 0,
    private val fromMemory: Boolean = false,
    private var wattLimit: Int = 0,
) {
    var targetFps: Int = targetFps
        private set
    var level: Int = startLevel.coerceIn(0, slowest)
        private set
    var parked = false
        private set

    /** True once a miss in the first 10 ticks said the remembered level was wrong. */
    var memoryMissed = false
        private set

    private var rule = PriorityRule.of(priority)
    private var parkOn = park
    private val limiter = WattLimiter()
    private var tick = 0L
    private val lateWindow = ArrayDeque<Long>()
    private var steady = 0
    private var underRun = 0
    private var onTargetRun = 0
    private var levelRun = 0
    private var watchLeft = 0
    private var idleTicks = 0
    private val bans = mutableMapOf<Int, Long>()
    private var parkedAt = 0L
    private var parkHurts = 0
    private var parkBanUntil = 0L
    private val learned = mutableMapOf<Int, Int>()
    private var last = AutoStep(level, false, cooling = false, notRendering = false)

    /** Per target fps, the slowest level that stayed on target for 60 ticks in a row this session. */
    val lowestHeld: Map<Int, Int> get() = learned

    fun setPriority(p: Priority) {
        rule = PriorityRule.of(p)
    }

    fun setPark(on: Boolean) {
        parkOn = on
        if (!on) unpark(hurt = false)
    }

    fun setWattLimit(watts: Int) {
        wattLimit = watts
    }

    /** A new frame target: steady time, bans and the late window start over. */
    fun retarget(fps: Int) {
        if (fps == targetFps) return
        targetFps = fps
        bans.clear()
        parkHurts = 0
        parkBanUntil = 0
        lateWindow.clear()
        steady = 0
        underRun = 0
        onTargetRun = 0
        levelRun = 0
        watchLeft = 0
    }

    fun step(s: AutoSample): AutoStep {
        tick++
        lateWindow.addLast(if (s.rendering) countedLate(s) else 0)
        if (lateWindow.size > WINDOW) lateWindow.removeFirst()
        idleTicks = if (s.rendering) 0 else idleTicks + 1
        val hot = s.thermalStatus >= THERMAL_CRITICAL || (s.cpuC ?: 0) >= HOT_C || (s.gpuC ?: 0) >= HOT_C

        when {
            hot -> hold()
            !s.rendering -> {
                hold()
                if (idleTicks >= IDLE_TICKS && level != limiter.fastest) setLevel(0)
            }
            else -> rendering(s)
        }
        limiter.step(s.drawW, wattLimit, level, slowest)
        if (level < limiter.fastest) setLevel(limiter.fastest)
        val limited = limiter.fastest > 0 && level == limiter.fastest
        last = AutoStep(level, parked, cooling = hot, notRendering = !s.rendering, limited = limited)
        return last
    }

    val status: AutoStep get() = last

    private fun hold() {
        unpark(hurt = false)
        steady = 0
        underRun = 0
        onTargetRun = 0
        levelRun = 0
        watchLeft = 0
    }

    /**
     * Late frames that count. With frame generation, a few frames a second shown one refresh late are its pacing
     * jitter, which no GPU level fixes; more than [ISOLATED_REPEATS], or longer gaps, still count.
     */
    private fun countedLate(s: AutoSample): Long =
        if (s.frameGen != null && s.repeats <= ISOLATED_REPEATS) (s.late - s.repeats).coerceAtLeast(0) else s.late

    private fun rendering(s: AutoSample) {
        val lateOver = lateWindow.sum() > rule.lateAllowed
        val realShort = s.frameGen != null && s.realFps != null && s.realFps * s.frameGen < targetFps - MISS_FPS
        val under = s.fps < targetFps - MISS_FPS || realShort
        underRun = if (under) underRun + 1 else 0
        val onTarget = s.fps >= targetFps - ON_TARGET_FPS && !realShort && !lateOver
        val miss = underRun >= 2 || lateOver

        if (miss) {
            if (fromMemory && tick <= EARLY_TICKS && limiter.fastest == 0) memoryMissed = true
            unpark(hurt = tick - parkedAt <= PARK_HURT_TICKS)
        }

        val watching = watchLeft > 0
        var moved = false
        if (watching) {
            if (under || lateOver) {
                bans[level] = tick + BAN_TICKS
                setLevel(level - 1)
                moved = true
            } else {
                watchLeft--
            }
        } else if (miss && s.gpuBusy >= RAISE_BUSY && level > limiter.fastest) {
            setLevel(level - 1)
            moved = true
        }

        if (!moved) {
            steady = if (onTarget) steady + 1 else 0
            levelRun = if (onTarget) levelRun + 1 else 0
            if (levelRun >= LEARN_TICKS) learned[targetFps] = maxOf(learned[targetFps] ?: -1, level)
        }
        onTargetRun = if (onTarget) onTargetRun + 1 else 0

        if (!moved && !watching && steady >= rule.steadyTicks && s.gpuBusy < rule.busyUnder && level < slowest && !banned(level + 1)) {
            setLevel(level + 1)
            watchLeft = WATCH_TICKS
        }

        if (parkOn && !parked && onTargetRun >= PARK_TICKS && s.busiestCore < CORE_BUSY && tick >= parkBanUntil) {
            parked = true
            parkedAt = tick
        }
    }

    private fun banned(l: Int): Boolean = bans[l]?.let { tick < it } ?: false

    /** Never faster than the watt limit allows. */
    private fun setLevel(l: Int) {
        level = maxOf(l, limiter.fastest)
        steady = 0
        underRun = 0
        levelRun = 0
        watchLeft = 0
        lateWindow.clear()
    }

    /** Unparks; [hurt] means parking cost frames, which bans parking for 2, 4, 8, then 16 minutes. */
    private fun unpark(hurt: Boolean) {
        if (!parked) return
        parked = false
        onTargetRun = 0
        if (hurt) {
            parkHurts++
            val minutes = 2 shl (parkHurts - 1).coerceAtMost(3)
            parkBanUntil = tick + minutes * 60L
        }
    }

    companion object {
        const val WINDOW = 10
        const val WATCH_TICKS = 5
        const val BAN_TICKS = 120L
        const val IDLE_TICKS = 10
        const val PARK_TICKS = 20
        const val PARK_HURT_TICKS = 30L
        const val LEARN_TICKS = 60
        const val EARLY_TICKS = 10L
        const val ON_TARGET_FPS = 1
        const val MISS_FPS = 2
        const val RAISE_BUSY = 90
        const val CORE_BUSY = 90
        const val HOT_C = 90
        const val THERMAL_CRITICAL = 4
        const val ISOLATED_REPEATS = 2L
    }
}
