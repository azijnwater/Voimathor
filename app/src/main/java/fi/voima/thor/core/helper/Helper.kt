package fi.voima.thor.core.helper

import fi.voima.thor.lights.LightsPlayer
import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.device.GameIdentity
import fi.voima.thor.power.device.HandBackState
import fi.voima.thor.power.device.PowerPlans
import fi.voima.thor.power.device.Step
import fi.voima.thor.power.device.ThorLayout
import fi.voima.thor.power.helper.BoundedDump
import fi.voima.thor.power.helper.ButtonWatcher
import fi.voima.thor.power.helper.ChordTracker
import fi.voima.thor.power.helper.FanKeeper
import fi.voima.thor.power.helper.FrameReader
import fi.voima.thor.power.helper.GpuPeriodicityProbe
import fi.voima.thor.power.helper.NoopGpuProbe
import fi.voima.thor.power.helper.ComboHolds
import fi.voima.thor.power.helper.SurfaceDump
import fi.voima.thor.power.helper.SysDutyNode
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * The helper's logic for one connection: answers requests in order, keeps the fan, watches the buttons, plays the
 * lights, and hands back with the ledger copies the app last sent: an owner when it releases, and every owner still
 * held when the connection ends. The Android parts live in [HelperMain]; tests drive this with piped streams and fakes.
 */
class Helper(
    private val io: DeviceIo,
    surface: SurfaceDump,
    now: () -> Long,
    private val lights: LightsPlayer,
    openInput: (String) -> InputStream,
    gpuProbe: GpuPeriodicityProbe,
) {
    constructor(
        io: DeviceIo,
        surface: SurfaceDump,
        now: () -> Long,
        lights: LightsPlayer,
        openInput: (String) -> InputStream,
    ) : this(io, surface, now, lights, openInput, NoopGpuProbe)
    private var out: LineOut? = null
    private val keeper = FanKeeper(SysDutyNode(io), FanNodes.period(io), now)
    private val tracker = ChordTracker(now)
    private val holds = ComboHolds(now)
    private val buttons = ButtonWatcher(io, openInput, { tracker.active || holds.active }, ::onButton) { p -> out?.send(p.encode()) }
    private val dumps = BoundedDump(surface, DUMP_TIMEOUT_MS)
    private val frames = FrameReader(dumps, gpuProbe)
    @Volatile private var ledger = HandBackState()

    /** Owners that sent a request since they last released. Touched on the serving thread only. */
    private val held = mutableSetOf<HelperOwner>()

    val fanRewrites: Int get() = keeper.rewrites
    val dumpTimeouts: Int get() = dumps.timeouts
    val needsTick: Boolean get() = keeper.driving || tracker.isCapturing || holds.pending

    /**
     * Recommended delay before the next [tick]: 100 ms while ramping/capturing/recovering, 500 ms when the fan is
     * steady, and no later than a timing combo is due.
     */
    val tickIntervalMs: Long
        get() {
            val others = when {
                tracker.isCapturing -> FAST_TICK_MS
                keeper.driving -> if (keeper.steady) STEADY_TICK_MS else FAST_TICK_MS
                else -> Long.MAX_VALUE
            }
            val due = if (holds.pending) holds.dueInMs().coerceAtLeast(MIN_TICK_MS) else Long.MAX_VALUE
            return minOf(others, due).takeIf { it != Long.MAX_VALUE } ?: 0L
        }

    /**
     * Called with true when power first sends a request, and false when it releases, so tests observe power's hold
     * through this hook. Serving thread only.
     */
    var onPowerHeld: (Boolean) -> Unit = {}

    /**
     * Called when [needsTick] changes: true while the fan keeper is driving, button-chord capture is active or a
     * combo is timing; false when none needs ticks.
     */
    var onTickNeeded: (Boolean) -> Unit = {}

    private var lastTickNeeded = false
    private var lastTickIntervalMs = 0L

    /**
     * A record from a button reader thread. Combos time only outside a quick-menu capture; the ticker starts when one
     * begins. A live report goes out at once; the quick-menu tracker's push is the return value.
     */
    private fun onButton(r: fi.voima.thor.power.device.InputRecord): HelperPush? {
        if (!tracker.isCapturing) {
            val was = holds.pending
            holds.onRecord(r)?.let { buttons.emit(it) }
            if (holds.pending || was) updateTicker()
        }
        return tracker.onRecord(r)
    }

    @Synchronized private fun updateTicker() {
        val now = needsTick
        val interval = tickIntervalMs
        if (now != lastTickNeeded || (now && interval < lastTickIntervalMs)) {
            lastTickNeeded = now
            lastTickIntervalMs = interval
            onTickNeeded(now)
        } else {
            lastTickIntervalMs = interval
        }
    }

    /** Records the interval the ticker will schedule next after a tick (e.g. once the fan finishes ramping to steady). */
    @Synchronized private fun syncTickerInterval() {
        lastTickIntervalMs = tickIntervalMs
    }

    /** Serves one connection until it closes, then hands back each owner held. Returns the hand-back's outcomes. */
    fun serve(input: InputStream, output: OutputStream): List<StepOutcome> {
        val lines = LineOut(output)
        out = lines
        try {
            input.bufferedReader().useLines { seq -> seq.forEach { lines.send(handle(it)) } }
        } catch (_: IOException) {
        }
        out = null
        return HelperOwner.entries.filter { it in held }.flatMap { handBack(it) }
    }

    /** Every tick from the helper's ticker thread. */
    fun tick() {
        keeper.tick()
        syncTickerInterval()
        tracker.tick()?.let {
            buttons.emit(it)
            updateTicker()
        }
        holds.tick()?.let {
            buttons.emit(it)
            updateTicker()
        }
    }

    internal fun handle(line: String): String = try {
        val r = Request.decode(line)
        r.owner?.let { if (held.add(it) && it == HelperOwner.POWER) onPowerHeld(true) }
        when (r) {
            Request.Ping -> Wire.ok("pong")
            is Request.Release -> release(r.who)
            is Request.Read -> Wire.okMapped(r.paths) { io.read(it).orEmpty() }
            is Request.Apply -> Wire.ok(io.run(r.steps).map { it.field() })
            is Request.Shell -> Wire.ok(io.shell(r.command)?.firstLine)
            Request.GameIdentity -> Wire.ok(GameIdentity.parse(io.commandLines()))
            is Request.Fan -> { keeper.target(r.duty); updateTicker(); Wire.ok() }
            is Request.Ledger -> { ledger = r.state; Wire.ok() }
            is Request.Shortcut -> { tracker.shortcut(r.codes); buttons.update(); Wire.ok() }
            is Request.Holds -> { holds.watch(r.combos); buttons.update(); updateTicker(); Wire.ok() }
            is Request.Live -> { holds.live(r.on); buttons.update(); updateTicker(); Wire.ok() }
            is Request.Capture -> { tracker.capture(r.on); buttons.update(); updateTicker(); Wire.ok() }
            is Request.Frames -> Wire.ok(FrameCodec.fields(frames.read(r.pkg, r.targetFps, r.refreshHz, r.probe, r.overlay, r.gpuSweep)))
            Request.FramesStop -> { frames.stop(); Wire.ok() }
            is Request.LightsLook -> { lights.play(r.look, r.startMs, r.beat); Wire.ok() }
            is Request.LightsInputs -> { lights.inputs(r.batteryPercent, r.charging); Wire.ok() }
            Request.LightsStop -> { lights.stop(); Wire.ok() }
            is Request.LightsPut -> if (lights.put(r.key, r.value)) Wire.ok() else Wire.err("could not write ${r.key}")
            is Request.LightsLedger -> { lights.ledger(r.ledger); Wire.ok() }
            Request.LightsStats -> Wire.ok(LightsCodec.stats(lights.stats()))
        }
    } catch (e: ProtocolException) {
        Wire.err(e.message ?: "bad request")
    } catch (e: Exception) {
        Wire.err("${e.javaClass.simpleName}: ${e.message}")
    }

    private fun handBack(owner: HelperOwner): List<StepOutcome> = when (owner) {
        HelperOwner.POWER -> powerHandBack().outcomes
        HelperOwner.LIGHTS -> lights.handBack().map { StepOutcome(it) }
        HelperOwner.INPUT -> { inputHandBack(); emptyList() }
    }

    /** The shortcuts let go: no combos, no live report, and the button reader closes unless power's shortcut needs it. */
    private fun inputHandBack() {
        holds.watch(emptyList())
        holds.live(false)
        buttons.update()
        updateTicker()
    }

    /** Hands [who] back now. Power's reply is what went back, so the app clears just that from its ledger. */
    private fun release(who: HelperOwner): String {
        if (!held.remove(who)) return Wire.ok()
        return when (who) {
            HelperOwner.POWER -> {
                val restored = powerHandBack().restored
                updateTicker()
                onPowerHeld(false)
                Wire.ok(LedgerCodec.fields(restored))
            }
            HelperOwner.LIGHTS -> {
                lights.handBack()
                Wire.ok()
            }
            HelperOwner.INPUT -> {
                inputHandBack()
                Wire.ok()
            }
        }
    }

    private class PowerHandBack(val outcomes: List<StepOutcome>, val restored: HandBackState)

    companion object {
        /** A frame read makes several dumps; after one times out the rest return at once, so the app's death is seen within a second. */
        const val DUMP_TIMEOUT_MS = 750L
        const val FAST_TICK_MS = 100L
        const val STEADY_TICK_MS = 500L
        /** The soonest tick a due combo asks for, so a late tick never spins. */
        const val MIN_TICK_MS = 5L
    }

    /**
     * Stops driving the fan and watching power's button shortcut, turns TimeStats off, then runs power's hand-back. The
     * big core comes online first so its policy can be read. The fan goes back to AYN's mode from before when
     * the ledger says power drove it or the keeper was driving it.
     */
    private fun powerHandBack(): PowerHandBack {
        val wasDriving = keeper.driving
        keeper.target(null)
        tracker.shortcut(emptySet())
        tracker.capture(false)
        buttons.update()
        runCatching { frames.stop() }
        val first = if (ThorLayout.bigCoreOffline(io)) io.run(listOf<Step>(PowerPlans.coreOnline(ThorLayout.BIG_CPU, true))) else emptyList()
        val state = ledger.let { if (wasDriving) it.copy(fanDriven = true) else it }
        val policies = ThorLayout.policies(io)
        val plan = PowerPlans.handBack(policies, ThorLayout.gpu(io), ThorLayout.possible(io), state)
        val outcomes = io.run(plan)
        return PowerHandBack(first + outcomes, PowerPlans.restored(state, policies, plan, outcomes.map { it.ok }))
    }
}

/** Whole lines to one stream from several threads. A failed write is dropped; the reader side notices the close. */
internal class LineOut(stream: OutputStream) {
    private val writer = stream.bufferedWriter()

    @Synchronized fun send(line: String) {
        runCatching {
            writer.write(line)
            writer.write("\n")
            writer.flush()
        }
    }
}
