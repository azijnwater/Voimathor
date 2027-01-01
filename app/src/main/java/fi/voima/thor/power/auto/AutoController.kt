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
    /** The screen's refresh rate, which says how many generated frames it can show. */
    val screenHz: Int? = null,
)

/** The controller's output after a step. */
data class AutoStep(
    val gpuLevel: Int,
    val park: Boolean,
    val cooling: Boolean,
    val notRendering: Boolean,
    /** The watt limit keeps the GPU from going faster. */
    val limited: Boolean = false,
    /** The GPU shouldn't slow down much: see [GpuFloor]. */
    val holdFloor: Boolean = false,
    /** Nor below [AutoController.jumpLevel]: see [JumpFloor]. */
    val holdForJumps: Boolean = false,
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
 * Holds [targetFps], as [FrameGoal] reads it with frame generation, at the lowest GPU level that keeps frames on time,
 * and parks the big core while the game doesn't need it. Levels count from 0 (fastest) to [slowest]. Stepped once per second; ticks are seconds.
 * [wattLimit] is the most the Thor may draw, 0 for no limit; it wins over the frame target.
 * [jumpLevel] is the slowest level for a fast game whose load jumps.
 * [loadJumps] says it did before.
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
    private val jumpLevel: Int = slowest,
    loadJumps: Boolean = false,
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

    private val goal = FrameGoal(targetFps)

    /** Frames on screen that go with what Auto holds: more than the target when that counts the game's own frames. */
    val shownGoal: Int get() = goal.shown

    /** The target counts the game's own frames now. */
    val countsOwn: Boolean get() = goal.own

    /** Whether [s] is under what Auto holds. */
    fun isShort(s: AutoSample): Boolean = goal.rate(s) < goal.fps - MISS_FPS

    /** The slowest level that showed the target while Auto went for the game's own frames, to go back to when it can't have those. */
    private var shownHeldAt: Int? = null

    private var rule = PriorityRule.of(priority)
    private var parkOn = park
    private val limiter = WattLimiter()
    private val floor = GpuFloor()
    private val jumps = JumpFloor(loadJumps)

    /** Whether to remember that this game's load jumps, null when it runs too slowly to tell. */
    val loadJumps: Boolean? get() = jumps.known.takeIf { goal.fps >= JumpFloor.FAST_FPS }
    private val slowestNow: Int get() = if (jumps.on) minOf(slowest, jumpLevel) else slowest
    private var tick = 0L
    private val lateWindow = ArrayDeque<Long>()
    private var steady = 0
    private var underRun = 0
    private var onTargetRun = 0
    private var levelRun = 0
    private var watchLeft = 0
    private var idleTicks = 0
    private var shortWhileHot = 0
    private val bans = mutableMapOf<Int, Long>()
    private val fails = mutableMapOf<Int, Int>()

    /** Rates at this level, newest last, while the game is under its target without a busy GPU. */
    private val rates = ArrayDeque<Double>()
    private var trying: SpeedTry? = null
    private var tryFails = 0
    private var tryBanUntil = 0L
    private var triedLoad = 0.0

    /** A better rate that still misses the target: the level it came from, checked again now and then. */
    private var keptFrom: Int? = null
    private var keptChecks = 0
    private var checkAt = 0L

    /** The steady rate of a game that holds itself under the target. */
    private var ownRate: Double? = null
    private var watchOwnRate = false
    private var unparkedAt = -UNPARK_TICKS
    private var parkedAt = 0L
    private var parkHurts = 0
    private var parkBanUntil = 0L
    private val learned = mutableMapOf<Int, Int>()
    private var last = AutoStep(level, false, cooling = false, notRendering = false)

    /** Per target fps, the slowest level that stayed on target for 60 ticks in a row this session. */
    val lowestHeld: Map<Int, Int> get() = learned

    /** Per target fps, the fastest level at which the game fell far under the target this session. */
    val tooSlow: Map<Int, Int> get() = failedAt
    private val failedAt = mutableMapOf<Int, Int>()

    /** A faster level is being tried, which changes the rate. */
    val isTrying: Boolean get() = trying != null

    /** How often a faster level was tried for a game whose GPU wasn't busy. */
    var tries = 0
        private set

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
        dropTry()
        targetFps = fps
        goal.retarget(fps)
        startOver()
    }

    private fun startOver() {
        shownHeldAt = null
        bans.clear()
        fails.clear()
        rates.clear()
        tryFails = 0
        tryBanUntil = 0
        triedLoad = 0.0
        keptFrom = null
        ownRate = null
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
        followGoal(s)
        lateWindow.addLast(if (s.rendering) countedLate(s) else 0)
        if (lateWindow.size > WINDOW) lateWindow.removeFirst()
        idleTicks = if (s.rendering) 0 else idleTicks + 1
        // A GPU that can't be read is taken to be as hot as the processor.
        val gpuHot = s.thermalStatus >= THERMAL_CRITICAL || (s.gpuC ?: s.cpuC ?: 0) >= HOT_C
        val hot = gpuHot || (s.cpuC ?: 0) >= HOT_C
        shortWhileHot = if (hot && !gpuHot && s.rendering && isShort(s) && s.gpuBusy >= TRY_LOAD) shortWhileHot + 1 else 0

        when {
            hot -> {
                hold()
                // A light menu may have left a slow level, and a heavy game keeps the processor hot for as long as it runs.
                if (shortWhileHot >= 2 && level > limiter.fastest) {
                    setLevel(level - 1)
                    shortWhileHot = 0
                }
            }
            !s.rendering -> {
                hold()
                if (idleTicks >= IDLE_TICKS && level != limiter.fastest) setLevel(0)
            }
            else -> rendering(s)
        }
        limiter.step(s.drawW, wattLimit, level, slowest)
        if (level < limiter.fastest) setLevel(limiter.fastest)
        val limited = limiter.fastest > 0 && level == limiter.fastest
        val mayHold = s.rendering && !limited && !gpuHot
        floor.step(isShort(s), s.gpuBusy, mayHold)
        jumps.step(countedLate(s), goal.fps, mayHold)
        if (level > slowestNow) {
            dropTry()
            setLevel(slowestNow)
        }
        last = AutoStep(level, parked, cooling = hot, notRendering = !s.rendering, limited = limited, holdFloor = floor.on, holdForJumps = jumps.on)
        return last
    }

    val status: AutoStep get() = last

    private fun followGoal(s: AutoSample) {
        val changed = goal.step(s)
        if (changed) {
            val back = shownHeldAt.takeIf { goal.settled }
            dropTry()
            startOver()
            if (back != null && back > level) setLevel(back)
        }
        if (goal.unsure && s.rendering && s.fps >= targetFps - ON_TARGET_FPS && level > (shownHeldAt ?: -1)) shownHeldAt = level
    }

    private fun hold() {
        dropTry()
        rates.clear()
        unpark(hurt = false)
        steady = 0
        underRun = 0
        onTargetRun = 0
        levelRun = 0
        watchLeft = 0
    }

    /**
     * Late frames that count. With frame generation, a few frames a second shown one refresh late are its pacing
     * jitter, which no GPU level fixes; more than [ISOLATED_REPEATS], or longer gaps, still count. When the game's own rate is
     * what counts, no such frame does: enough of them to matter bring that rate down.
     */
    private fun countedLate(s: AutoSample): Long =
        if (s.frameGen != null && (goal.own || s.repeats <= ISOLATED_REPEATS)) (s.late - s.repeats).coerceAtLeast(0) else s.late

    private fun rendering(s: AutoSample) {
        val lateOver = lateWindow.sum() > rule.lateAllowed
        val fps = goal.rate(s)
        val target = goal.fps
        val realShort = !goal.own && s.frameGen != null && s.realFps != null && s.realFps * s.frameGen < targetFps - MISS_FPS
        val under = fps < target - MISS_FPS || realShort
        underRun = if (under) underRun + 1 else 0
        val onTarget = fps >= target - ON_TARGET_FPS && !realShort && !lateOver
        val miss = underRun >= 2 || lateOver

        if (miss) {
            if (fromMemory && tick <= EARLY_TICKS && limiter.fastest == 0) memoryMissed = true
            unpark(hurt = tick - parkedAt <= PARK_HURT_TICKS)
        }

        if (trying != null) {
            tryOn(fps)
            return
        }

        val watching = watchLeft > 0
        val own = ownRate.takeIf { watchOwnRate }
        var moved = false
        if (watching) {
            if (if (own != null) fps < own - MISS_FPS else under || lateOver) {
                ban(level, farUnder = own == null && fps <= target * FAR_UNDER)
                setLevel(level - 1)
                moved = true
            } else {
                watchLeft--
            }
        } else if (miss && s.gpuBusy >= RAISE_BUSY && level > limiter.fastest) {
            if (goal.own && !goal.unsure && fps <= target * FAR_UNDER) tooSlow(level)
            setLevel(level - 1)
            moved = true
        } else if (under && (s.frameGen == null || goal.own)) {
            if (shortWithTimeLeft(s)) return
        }
        if (!under) {
            rates.clear()
            keptFrom = null
        }

        if (!moved) {
            steady = if (onTarget) steady + 1 else 0
            levelRun = if (onTarget) levelRun + 1 else 0
            if (levelRun >= LEARN_TICKS) {
                fails.remove(level)
                tryFails = 0
                triedLoad = 0.0
                if (level < (failedAt[targetFps] ?: Int.MAX_VALUE)) learned[targetFps] = maxOf(learned[targetFps] ?: -1, level)
            }
        }
        onTargetRun = if (onTarget) onTargetRun + 1 else 0

        if (!moved && !watching && steady >= rule.steadyTicks && s.gpuBusy < rule.busyUnder && level < slowestNow && !banned(level + 1)) {
            setLevel(level + 1)
            watchLeft = WATCH_TICKS
        }

        if (parkOn && !parked && onTargetRun >= PARK_TICKS && s.busiestCore < CORE_BUSY && tick >= parkBanUntil) {
            parked = true
            parkedAt = tick
        }
    }

    /** Under the target while the GPU has time left. Returns true when that changed the level. */
    private fun shortWithTimeLeft(s: AutoSample): Boolean {
        rates.addLast(goal.rate(s))
        if (rates.size > OWN_RATE_TICKS) rates.removeFirst()
        if (s.gpuBusy >= RAISE_BUSY || rates.size < TRY_AFTER || tick - unparkedAt < UNPARK_TICKS) return false
        val rate = rates.takeLast(TRY_AFTER).average()
        if (rate <= 0) return false
        val load = s.gpuBusy * goal.fps / rate
        val halved = rate <= goal.fps * HALVED

        val from = keptFrom
        // Not while jumps hold the GPU faster than that: the check would end in the same second, and the kept level with it.
        if (from != null && from <= slowestNow && tick >= checkAt) {
            begin(SpeedTry(from, level, rate, goal.fps, checkingBack = true))
            return true
        }
        val allowed = tick >= tryBanUntil || load >= triedLoad + NEW_LOAD
        if (level > limiter.fastest && allowed && (halved || load >= TRY_LOAD)) {
            triedLoad = maxOf(triedLoad, load)
            tries++
            val goal = ownRate?.takeIf { rate < it - MISS_FPS } ?: goal.fps
            begin(SpeedTry(level, maxOf(level - SpeedTry.steps(load, halved), limiter.fastest), rate, goal))
            return true
        }

        // A faster GPU doesn't help this game, so the slowest level that keeps its own rate will do. The load at the full
        // target stays under the limit, so the game can still reach that target later.
        val steadyRate = rates.size == OWN_RATE_TICKS && rates.max() - rates.min() <= OWN_RATE_SPREAD
        if (!steadyRate) return false
        val steadyAt = rates.average()
        // Measured against the best rate, or each level could cost a little more of it.
        val best = ownRate?.takeIf { steadyAt >= it - MISS_FPS } ?: steadyAt
        ownRate = maxOf(best, steadyAt)
        if (keptFrom != null || load >= rule.busyUnder || level >= slowestNow || banned(level + 1)) return false
        setLevel(level + 1)
        watchLeft = WATCH_TICKS
        watchOwnRate = true
        return true
    }

    private fun begin(t: SpeedTry) {
        setLevel(t.level)
        trying = t
    }

    private fun tryOn(fps: Double) {
        val t = trying ?: return
        if (level != t.level) {
            // The power limit moved it.
            trying = null
            return
        }
        when (t.tick(fps)) {
            SpeedTry.Result.RUNNING -> if (level != t.level) begin(t)
            SpeedTry.Result.REACHED -> {
                trying = null
                keptFrom = null
                tryFails = 0
                triedLoad = 0.0
                ban(t.from, farUnder = t.goal >= goal.fps)
            }
            SpeedTry.Result.BETTER -> {
                trying = null
                setLevel(t.to)
                if (keptFrom != t.from) keptChecks = 0
                keptFrom = t.from
                checkAt = tick + SpeedTry.pause(++keptChecks)
            }
            SpeedTry.Result.NO_GAIN -> {
                trying = null
                setLevel(t.from)
                keptFrom = null
                tryBanUntil = tick + SpeedTry.pause(++tryFails, most = TRY_PAUSE_MINUTES)
            }
        }
    }

    /** Loading, heat or a new target end a try; without a result the old level stands. */
    private fun dropTry() {
        val t = trying ?: return
        trying = null
        setLevel(t.from)
    }

    /**
     * Keeps Auto off a level that was too slow for 2 minutes. [farUnder] means the game fell far under its target there: a
     * hitch the player sees, so each next time doubles the wait, and the level isn't remembered for the game.
     */
    private fun ban(l: Int, farUnder: Boolean) {
        val times = if (farUnder) (fails[l] ?: 0) + 1 else 1
        bans[l] = tick + SpeedTry.pause(times)
        if (!farUnder) return
        fails[l] = times
        tooSlow(l)
    }

    private fun tooSlow(l: Int) {
        failedAt[targetFps] = minOf(failedAt[targetFps] ?: l, l)
        if ((learned[targetFps] ?: -1) >= l) learned.remove(targetFps)
    }

    private fun banned(l: Int): Boolean = bans[l]?.let { tick < it } ?: false

    /** Never faster than the watt limit allows. */
    private fun setLevel(l: Int) {
        level = maxOf(l, limiter.fastest)
        steady = 0
        underRun = 0
        levelRun = 0
        watchLeft = 0
        watchOwnRate = false
        rates.clear()
        lateWindow.clear()
    }

    /** Unparks; [hurt] means parking cost frames, which bans parking for 2, 4, 8, then 16 minutes. */
    private fun unpark(hurt: Boolean) {
        if (!parked) return
        parked = false
        unparkedAt = tick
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

        /** Seconds under the target before a faster level is tried, and after unparking, which may be all it needed. */
        const val TRY_AFTER = 3
        const val UNPARK_TICKS = 3L

        /** GPU load at the full target from which a faster level may help, and how much more makes it worth a new try. */
        const val TRY_LOAD = 80
        const val NEW_LOAD = 20
        const val TRY_PAUSE_MINUTES = 8
        const val HALVED = 0.6
        const val FAR_UNDER = 0.75
        const val OWN_RATE_TICKS = 10
        const val OWN_RATE_SPREAD = 2.0
    }
}
