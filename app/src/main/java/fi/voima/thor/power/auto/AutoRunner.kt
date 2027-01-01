package fi.voima.thor.power.auto

import fi.voima.thor.power.device.CoreTimes
import fi.voima.thor.power.device.FrameGenSource
import fi.voima.thor.power.device.FrameRead
import fi.voima.thor.power.device.GpuTable
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.device.ProcStat
import fi.voima.thor.power.device.RefreshRates
import fi.voima.thor.power.engine.AUTO_JUMP_KHZ
import fi.voima.thor.power.engine.OtherGpuApp
import fi.voima.thor.power.engine.AutoOutput
import fi.voima.thor.power.engine.PowerEngine
import fi.voima.thor.power.engine.Readings
import fi.voima.thor.core.helper.HelperClient
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.store.Priority
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/** The engine as the runner uses it. Every call happens on the power loop. */
interface AutoHost {
    /** Another app controls the GPU now. */
    fun gpuTaken(): Boolean = false

    fun setAuto(output: AutoOutput?)
    fun game(): String?
    fun gpu(): GpuTable?
    fun onTick(listener: (Readings) -> Unit)
    fun onStop(listener: () -> Unit)
}

class EngineHost(private val engine: PowerEngine) : AutoHost {
    override fun gpuTaken() = engine.gpuTaker.value != null
    override fun setAuto(output: AutoOutput?) {
        engine.setAuto(output)
    }
    override fun game() = engine.gameInFront
    override fun gpu() = engine.gpuTable
    override fun onTick(listener: (Readings) -> Unit) {
        engine.addTickListener(listener)
    }
    override fun onStop(listener: () -> Unit) {
        engine.addStopListener(listener)
    }
}

/** The root helper as the runner uses it. Failures come back as null. */
interface AutoIo {
    fun frames(pkg: String, targetFps: Int, refreshHz: Int, probe: Boolean = false, overlay: String? = null, gpuSweep: Boolean = false): FrameRead?
    fun framesStop()
    fun read(paths: List<String>): List<String>?

    /** Which Windows game runs, as [fi.voima.thor.power.device.GameIdentity] names it; null when none is seen. */
    fun gameIdentity(): String?
}

class HelperAutoIo(private val client: HelperClient) : AutoIo {
    override fun frames(pkg: String, targetFps: Int, refreshHz: Int, probe: Boolean, overlay: String?, gpuSweep: Boolean) =
        client.frames(pkg, targetFps, refreshHz, probe, overlay, gpuSweep).getOrNull()
    override fun framesStop() {
        client.framesStop()
    }
    override fun read(paths: List<String>) = client.read(paths).getOrNull()
    override fun gameIdentity() = client.gameIdentity().getOrNull()
}

/** `Settings.System` `peak_refresh_rate` and `min_refresh_rate` as read now. */
fun interface RefreshReader {
    fun read(): RefreshRates?
}

/** Display 0's refresh modes and current mode rate. */
interface MainDisplay {
    fun modesHz(): List<Float>
    fun currentHz(): Float?
}

/** Auto's settings for one game: its own over the global ones. */
data class AutoPlan(val share: FrameShare, val priority: Priority, val park: Boolean, val wattLimit: Int = 0) {
    companion object {
        /** Null when Auto isn't in effect for [pkg]. */
        fun of(s: PowerSettings, pkg: String): AutoPlan? {
            val own = s.games[pkg]?.takeIf { s.perGame }
            if ((own?.mode ?: GameMode.Of(s.mode)) != GameMode.Of(PowerMode.AUTO)) return null
            return AutoPlan(own?.share ?: s.frameShare, own?.priority ?: s.priority, own?.park ?: s.park, own?.wattLimit ?: s.wattLimit)
        }
    }
}

/** What Auto is doing, for the overlay, Home and the Power page. */
data class AutoStatus(
    val pkg: String,
    /** The memory key: the package, or `package#steam:<id>` / `package#exe:<name>`. */
    val key: String,
    val target: ResolvedTarget,
    val gpuLevel: Int,
    val gpuMhz: Int?,
    val parked: Boolean,
    val cooling: Boolean,
    val notRendering: Boolean,
    /** Frame generation in the game, null when none is seen. */
    val frameGen: FrameGen? = null,
    /** Voimathor's frame cap is off: for frame generation, to check for it, or because of [capHalves]. */
    val capLifted: Boolean = false,
    /** The power limit keeps the GPU from going faster. */
    val powerLimited: Boolean = false,
    /** With frame generation: the target counts the frames the game renders itself, not the shown ones. */
    val countsOwn: Boolean = false,
    /** The frame cap is off because it holds the game at half its speed, or to see whether it does. */
    val capHalves: Boolean = false,
) {
    /** The cap is off because frame generation is on and hands over more frames than the target. */
    val frameGenPaces: Boolean get() = frameGen != null && capLifted
}

/**
 * Runs Auto's sessions on the power loop: one per game in front with Auto in effect. Each tick reads the game's
 * frames, steps the controller and hands the engine the GPU level, the park decision and the frame cap.
 */
class AutoRunner(
    private val host: AutoHost,
    private val io: AutoIo,
    private val settings: () -> PowerSettings,
    private val refresh: RefreshReader,
    private val display: MainDisplay,
    private val memory: AutoMemory,
    private val now: () -> Long,
    private val frameGenOn: Boolean = FrameGenTracker.SHIPS,
    private val screenHzReader: (() -> Int?)? = null,
) {
    private class Session(
        val pkg: String,
        val key: String,
        var plan: AutoPlan,
        var hz: Int?,
        var target: ResolvedTarget,
        val controller: AutoController,
        var refreshAt: Long,
        var identityAt: Long,
        frameGenOn: Boolean,
        var capCheck: CapCheck,
        /** Another app has the GPU: Auto parks and caps frames, moves no GPU level and remembers none. */
        val gpuTaken: Boolean,
    ) {
        val startFps = target.fps
        var forgot = false
        val frameGen = FrameGenTracker(frameGenOn)
        var cap: Int? = target.fps
    }

    private var session: Session? = null
    private var lastStat: Map<Int, CoreTimes>? = null

    private val _status = MutableStateFlow<AutoStatus?>(null)

    /** How the last game went, for the bug report. */
    val log = AutoLog(now)

    /** Null while no session runs. */
    val status: StateFlow<AutoStatus?> = _status.asStateFlow()

    /** Hooks into the host; from then on every tick steps Auto and every stop ends the session. */
    fun attach() {
        host.onTick(::tick)
        host.onStop(::end)
    }

    /** The current screen rate, or null when it can't be read. */
    fun screenHz(): Int? =
        if (screenHzReader != null) screenHzReader.invoke()
        else FrameTarget.screenHz(refresh.read(), display.modesHz(), display.currentHz())

    internal fun tick(r: Readings) {
        val pkg = host.game()
        val plan = pkg?.let { AutoPlan.of(settings(), it) }
        var s = session
        if (s != null && (plan == null || s.pkg != pkg || s.gpuTaken != host.gpuTaken())) {
            end()
            s = null
        }
        if (pkg == null || plan == null) return
        val t = now()
        if (s == null) {
            s = begin(pkg, plan, key(pkg), t)
        } else {
            if ('#' in s.key && t - s.identityAt >= IDENTITY_MS) {
                s.identityAt = t
                val k = key(pkg)
                if (k != s.key) {
                    end()
                    s = begin(pkg, plan, k, t)
                }
            }
            follow(s, plan, t)
        }
        step(s, r)
    }

    private fun begin(pkg: String, plan: AutoPlan, key: String, t: Long): Session {
        val hz = screenHz()
        val target = FrameTarget.resolve(plan.share, hz)
        host.gpu()?.let { memory.dropTaughtByOther(OtherGpuApp::isIts, it.floor) }
        val taken = host.gpuTaken()
        val remembered = memory.level(key, target.fps).takeIf { !taken }
        // With only the top level there is nothing to move.
        val slowest = if (taken) 0 else host.gpu()?.floor ?: 0
        val controller = AutoController(
            slowest, target.fps, plan.priority, plan.park,
            startLevel = memory.startLevel(key, target.fps), fromMemory = remembered != null, wattLimit = plan.wattLimit,
            jumpLevel = host.gpu()?.level(AUTO_JUMP_KHZ) ?: slowest, loadJumps = memory.loadJumps(key),
        )
        lastStat = null
        return Session(pkg, key, plan, hz, target, controller, t, t, frameGenOn, capCheck(key, target.fps), taken).also { session = it }
    }

    private fun follow(s: Session, plan: AutoPlan, t: Long) {
        if (plan.priority != s.plan.priority) s.controller.setPriority(plan.priority)
        if (plan.park != s.plan.park) s.controller.setPark(plan.park)
        if (plan.wattLimit != s.plan.wattLimit) s.controller.setWattLimit(plan.wattLimit)
        var hz = s.hz
        // With an observer-backed reader, checking every tick hits the in-memory cache while steady
        // and lets a 60 <-> 120 Hz switch retarget on the next tick instead of up to 3 s later.
        if ((screenHzReader != null && s.hz != null) || t - s.refreshAt >= REFRESH_MS) {
            s.refreshAt = t
            hz = screenHz()
        }
        if (plan.share != s.plan.share || hz != s.hz) {
            s.hz = hz
            s.target = FrameTarget.resolve(plan.share, hz)
            s.controller.retarget(s.target.fps)
            s.frameGen.onTargetChanged()
            s.capCheck = capCheck(s.key, s.target.fps)
        }
        s.plan = plan
    }

    private fun capCheck(key: String, fps: Int) = CapCheck(fps, knownToHalve = memory.capHalves(key, fps))

    private fun checkCap(s: Session, sample: AutoSample) {
        val check = s.capCheck
        // At the screen's own rate the cap takes nothing away. With frame generation the tracker decides about it.
        if (s.target.fps >= s.target.screenHz || s.frameGen.gen != null || s.frameGen.testing || !sample.rendering || s.controller.isTrying) {
            return check.interrupt()
        }
        val gpuFits = sample.fps > 0 && sample.gpuBusy * s.target.fps / sample.fps <= 100
        check.step(sample.fps, canBeCap = gpuFits && sample.busiestCore < AutoController.CORE_BUSY)
        memory.setCapHalves(s.key, s.target.fps, check.halves)
    }

    private fun step(s: Session, r: Readings) {
        val t = now()
        val g0 = s.frameGen.gen
        val overlay = g0?.overlay
        val lateFps = lateFps(s.controller.shownGoal, s.target.fps, g0)
        val probe = s.frameGen.probeDue(t)
        val read = io.frames(s.pkg, lateFps, s.target.screenHz, probe, overlay, gpuSweep = probe && s.frameGen.gpuSweepDue())
        s.frameGen.onRead(read, s.target.screenHz, s.cap, t)
        val gen = s.frameGen.gen
        val window = read?.window
        val shown = if (gen?.source == FrameGenSource.OVERLAY) read?.overlay?.fps ?: window?.let { it.fps * gen.multiplier } else window?.fps
        val gpu = host.gpu()
        val (busy, core) = if (r.gpuBusy != null || r.busiestCore != null) {
            r.gpuBusy to r.busiestCore
        } else {
            load(gpu)
        }
        val sample = AutoSample(
            fps = shown ?: 0.0,
            late = window?.late ?: 0,
            rendering = (window?.frames ?: 0) > 0,
            gpuBusy = busy ?: UNKNOWN_BUSY,
            busiestCore = core ?: UNKNOWN_BUSY,
            cpuC = r.cpuC,
            gpuC = r.gpuC,
            thermalStatus = r.thermalStatus,
            repeats = window?.repeats ?: 0,
            frameGen = gen?.multiplier,
            realFps = gen?.realFps,
            drawW = r.wholeDrawW,
            screenHz = s.target.screenHz,
        )
        val ranAt = s.controller.level
        val tries = s.controller.tries
        val out = s.controller.step(sample)
        log.add(s.pkg, s.key, s.target.fps, ranAt, sample, tried = s.controller.tries > tries, short = s.controller.isShort(sample))
        if (s.controller.memoryMissed && !s.forgot && !s.gpuTaken) {
            memory.forget(s.key, s.startFps)
            s.forgot = true
        }
        val tooSlow = s.controller.tooSlow[s.target.fps]
        if (tooSlow != null && !s.gpuTaken && (memory.level(s.key, s.target.fps) ?: -1) >= tooSlow) memory.forget(s.key, s.target.fps)
        if (!s.gpuTaken) s.controller.loadJumps?.let { memory.setLoadJumps(s.key, it) }
        checkCap(s, sample)
        val halves = gen == null && s.capCheck.lifted
        s.cap = if (halves) null else cap(s.target.fps, s.frameGen, s.controller.shownGoal)
        host.setAuto(AutoOutput(s.pkg, out.gpuLevel, out.park, s.cap, out.holdFloor, out.holdForJumps))
        _status.value = AutoStatus(
            s.pkg, s.key, s.target, out.gpuLevel, gpu?.takeIf { !s.gpuTaken }?.let { it.khz(out.gpuLevel.coerceIn(0, it.slowest)) / 1000 },
            out.park, out.cooling, out.notRendering, gen, capLifted = s.cap == null, powerLimited = out.limited,
            countsOwn = s.controller.countsOwn, capHalves = halves,
        )
    }

    /** GPU busy % and the busiest core's busy %, null when unknown. */
    private fun load(gpu: GpuTable?): Pair<Int?, Int?> {
        val paths = listOfNotNull(ProcStat.PATH, gpu?.let { "${it.dir}/gpu_busy_percentage" })
        val texts = io.read(paths) ?: return null to null
        val stat = texts.getOrNull(0)?.let { ProcStat.parse(it) }?.takeIf { it.isNotEmpty() }
        val core = lastStat?.let { prev -> stat?.let { ProcStat.busyPercent(prev, it).values.maxOrNull() } }
        lastStat = stat
        val busy = texts.getOrNull(1)?.let(fi.voima.thor.power.facade.SamplePaths::parseLeadingInt)
        return busy to core
    }

    private fun key(pkg: String): String {
        val id = io.gameIdentity() ?: return pkg
        return if (id.startsWith("steam:")) "$pkg#$id" else "$pkg#exe:$id"
    }

    /** Ends the running session: remembers what held, hands the engine back to no Auto, stops frame reads. */
    fun end() {
        val s = session ?: return
        session = null
        if (!s.gpuTaken) s.controller.lowestHeld.forEach { (fps, level) -> memory.remember(s.key, fps, level) }
        host.setAuto(null)
        io.framesStop()
        _status.value = null
    }

    companion object {
        const val REFRESH_MS = 3_000L

        /** Frame generation handing over this much more than the target lifts the cap, so it drops none of it. */
        const val CAP_MARGIN_FPS = 3

        /**
         * The frame cap for [targetFps]: none while [frameGen] tests without one, and none while frame generation in
         * the game's layer hands over more than the target, since the cap would drop generated frames. Nor when [shownGoal] is
         * more: a cap put back in a slow moment would keep the game slow. An overlay's frames come from another app, which
         * the cap doesn't touch.
         */
        fun cap(targetFps: Int, frameGen: FrameGenTracker, shownGoal: Int = targetFps): Int? {
            val g = frameGen.gen
            return when {
                frameGen.testing -> null
                g != null && g.source == FrameGenSource.GAME_LAYER &&
                    (shownGoal > targetFps || targetFps < g.outputFps - CAP_MARGIN_FPS) -> null
                else -> targetFps
            }
        }

        /**
         * The rate the game layer's frames are late against. Under an overlay it presents only the real ones. Frame generation
         * that hands over more than the screen takes can't show all of [shownGoal].
         */
        internal fun lateFps(shownGoal: Int, targetFps: Int, gen: FrameGen?): Int = when {
            gen == null -> targetFps
            gen.source == FrameGenSource.OVERLAY -> shownGoal / gen.multiplier
            shownGoal <= targetFps || gen.shownFps <= 0 -> shownGoal
            else -> (shownGoal * (gen.shownFps / gen.outputFps).coerceIn(0.0, 1.0)).roundToInt()
        }.coerceAtLeast(1)

        const val IDENTITY_MS = 30_000L
        private const val UNKNOWN_BUSY = 100
    }
}
