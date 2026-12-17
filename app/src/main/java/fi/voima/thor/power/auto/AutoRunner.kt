package fi.voima.thor.power.auto

import fi.voima.thor.power.device.CoreTimes
import fi.voima.thor.power.device.FrameWindow
import fi.voima.thor.power.device.GameIdentity
import fi.voima.thor.power.device.GpuTable
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.device.ProcStat
import fi.voima.thor.power.device.RefreshRates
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

/** The engine as the runner uses it. Every call happens on the power loop. */
interface AutoHost {
    fun setAuto(output: AutoOutput?)
    fun game(): String?
    fun gpu(): GpuTable?
    fun onTick(listener: (Readings) -> Unit)
    fun onStop(listener: () -> Unit)
}

class EngineHost(private val engine: PowerEngine) : AutoHost {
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
    fun frames(pkg: String, targetFps: Int, refreshHz: Int): FrameWindow?
    fun framesStop()
    fun read(paths: List<String>): List<String>?
    fun shell(command: String): String?
}

class HelperAutoIo(private val client: HelperClient) : AutoIo {
    override fun frames(pkg: String, targetFps: Int, refreshHz: Int) = client.frames(pkg, targetFps, refreshHz).getOrNull()
    override fun framesStop() {
        client.framesStop()
    }
    override fun read(paths: List<String>) = client.read(paths).getOrNull()
    override fun shell(command: String) = client.shell(command).getOrNull()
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
data class AutoPlan(val share: FrameShare, val priority: Priority, val park: Boolean) {
    companion object {
        /** Null when Auto isn't in effect for [pkg]. */
        fun of(s: PowerSettings, pkg: String): AutoPlan? {
            val own = s.games[pkg]?.takeIf { s.perGame }
            if ((own?.mode ?: GameMode.Of(s.mode)) != GameMode.Of(PowerMode.AUTO)) return null
            return AutoPlan(own?.share ?: s.frameShare, own?.priority ?: s.priority, own?.park ?: s.park)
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
)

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
    ) {
        val startFps = target.fps
        var forgot = false
    }

    private var session: Session? = null
    private var lastStat: Map<Int, CoreTimes>? = null

    private val _status = MutableStateFlow<AutoStatus?>(null)

    /** Null while no session runs. */
    val status: StateFlow<AutoStatus?> = _status.asStateFlow()

    /** Hooks into the host; from then on every tick steps Auto and every stop ends the session. */
    fun attach() {
        host.onTick(::tick)
        host.onStop(::end)
    }

    /** The current screen rate, or null when it can't be read. */
    fun screenHz(): Int? = FrameTarget.screenHz(refresh.read(), display.modesHz(), display.currentHz())

    internal fun tick(r: Readings) {
        val pkg = host.game()
        val plan = pkg?.let { AutoPlan.of(settings(), it) }
        var s = session
        if (s != null && (plan == null || s.pkg != pkg)) {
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
        val remembered = memory.level(key, target.fps)
        val slowest = host.gpu()?.slowest ?: 0
        val controller = AutoController(
            slowest, target.fps, plan.priority, plan.park,
            startLevel = memory.startLevel(key, target.fps), fromMemory = remembered != null,
        )
        lastStat = null
        return Session(pkg, key, plan, hz, target, controller, t, t).also { session = it }
    }

    private fun follow(s: Session, plan: AutoPlan, t: Long) {
        if (plan.priority != s.plan.priority) s.controller.setPriority(plan.priority)
        if (plan.park != s.plan.park) s.controller.setPark(plan.park)
        var hz = s.hz
        if (t - s.refreshAt >= REFRESH_MS) {
            s.refreshAt = t
            hz = screenHz()
        }
        if (plan.share != s.plan.share || hz != s.hz) {
            s.hz = hz
            s.target = FrameTarget.resolve(plan.share, hz)
            s.controller.retarget(s.target.fps)
        }
        s.plan = plan
    }

    private fun step(s: Session, r: Readings) {
        val window = io.frames(s.pkg, s.target.fps, s.target.screenHz)
        val gpu = host.gpu()
        val (busy, core) = if (r.gpuBusy != null || r.busiestCore != null) {
            r.gpuBusy to r.busiestCore
        } else {
            load(gpu)
        }
        val out = s.controller.step(
            AutoSample(
                fps = window?.fps ?: 0.0,
                late = window?.late ?: 0,
                rendering = (window?.frames ?: 0) > 0,
                gpuBusy = busy ?: UNKNOWN_BUSY,
                busiestCore = core ?: UNKNOWN_BUSY,
                cpuC = r.cpuC,
                gpuC = r.gpuC,
                thermalStatus = r.thermalStatus,
            ),
        )
        if (s.controller.memoryMissed && !s.forgot) {
            memory.forget(s.key, s.startFps)
            s.forgot = true
        }
        host.setAuto(AutoOutput(s.pkg, out.gpuLevel, out.park, s.target.fps))
        _status.value = AutoStatus(
            s.pkg, s.key, s.target, out.gpuLevel, gpu?.let { it.khz(out.gpuLevel.coerceIn(0, it.slowest)) / 1000 },
            out.park, out.cooling, out.notRendering,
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
        val out = io.shell(IDENTITY_COMMAND) ?: return pkg
        val id = GameIdentity.parse(out.replace('\t', '\n')) ?: return pkg
        return if (id.startsWith("steam:")) "$pkg#$id" else "$pkg#exe:$id"
    }

    /** Ends the running session: remembers what held, hands the engine back to no Auto, stops frame reads. */
    fun end() {
        val s = session ?: return
        session = null
        s.controller.lowestHeld.forEach { (fps, level) -> memory.remember(s.key, fps, level) }
        host.setAuto(null)
        io.framesStop()
        _status.value = null
    }

    companion object {
        const val REFRESH_MS = 3_000L
        const val IDENTITY_MS = 30_000L
        private const val UNKNOWN_BUSY = 100

        /**
         * `ps -A -o ARGS`, cut to the lines that can name a game and joined with tabs: the helper's shell replies
         * with the first line only.
         */
        val IDENTITY_COMMAND = "${GameIdentity.COMMAND} | grep -iE 'SteamLaunch|[.]exe' | tr '\\n' '\\t'"
    }
}
