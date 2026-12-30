package fi.voima.thor.core.helper

import fi.voima.thor.lights.LightsPlayer
import fi.voima.thor.power.gyro.Deflection
import fi.voima.thor.power.gyro.GyroPad
import fi.voima.thor.power.device.InputDeviceList
import fi.voima.thor.power.device.InputRecord
import fi.voima.thor.power.device.PadWriter
import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.device.GameIdentity
import fi.voima.thor.power.device.HandBackState
import fi.voima.thor.power.device.PowerPlans
import fi.voima.thor.power.device.Step
import fi.voima.thor.power.device.ThorLayout
import fi.voima.thor.power.helper.BoundedDump
import fi.voima.thor.power.helper.ButtonWatcher
import fi.voima.thor.power.helper.FanKeeper
import fi.voima.thor.power.helper.FrameReader
import fi.voima.thor.power.helper.GpuPeriodicityProbe
import fi.voima.thor.power.helper.NoopGpuProbe
import fi.voima.thor.power.helper.ComboHolds
import fi.voima.thor.power.helper.ScreenHold
import fi.voima.thor.power.helper.TwoWayPresses
import fi.voima.thor.power.helper.SurfaceDump
import fi.voima.thor.power.helper.SysDutyNode
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The helper's logic for one connection: answers requests in order, but for the [Quick] ones, keeps the fan, watches the buttons, plays the
 * lights, and hands back with the ledger copies the app last sent: an owner when it releases, and every owner still
 * held when the connection ends. The Android parts live in [HelperMain]; tests drive this with piped streams and fakes.
 */
class Helper(
    private val io: DeviceIo,
    surface: SurfaceDump,
    private val clock: () -> Long,
    private val lights: LightsPlayer,
    openInput: (String) -> InputStream,
    gpuProbe: GpuPeriodicityProbe,
    private val pressKey: (Int) -> Boolean = { false },
    writeInput: (node: String, bytes: ByteArray) -> Boolean = { _, _ -> false },
    private val writeHomeLock: (on: Boolean) -> Boolean = { false },
    private val focusedDisplay: () -> Int? = { null },
    private val screen: ScreenHold? = null,
    private val gyroPad: GyroPad? = null,
    /** Told by which way each press of Back came. Of no other button. */
    private val backSeen: (String) -> Unit = {},
) {
    constructor(
        io: DeviceIo,
        surface: SurfaceDump,
        now: () -> Long,
        lights: LightsPlayer,
        openInput: (String) -> InputStream,
    ) : this(io, surface, now, lights, openInput, NoopGpuProbe)
    private var out: LineOut? = null
    private val keeper = FanKeeper(SysDutyNode(io), FanNodes.period(io), clock)
    private val holds = ComboHolds(clock)
    private val pad = PadWriter({ io.read(InputDeviceList.PATH).orEmpty() }, writeInput)
    private val buttons = ButtonWatcher(io, openInput, { holds.active }, ::fromPad, { onButtonsGone() }) { p -> out?.send(p.encode()) }
    /** AYN's service may not ask about these, and then only the gamepad has them. */
    private val twoWays = (InputDeviceList.DPAD + InputDeviceList.KEY_BACK).associateWith { TwoWayPresses(clock) }
    /**
     * [Request.Heard.codes] come from the app, which hears of them first. The Thor's own gamepad node has only what it let through. AYN's
     * service may not ask about another gamepad's buttons, so there each press counts whichever way it comes.
     */
    @Volatile private var heard = Request.Heard(emptySet())
    private val otherPadWays = java.util.concurrent.ConcurrentHashMap<Int, TwoWayPresses>()
    /** AYN's Home lock was on, and is off because the app asked. */
    private var homeUnlocked = false
    private val dumps = BoundedDump(surface, DUMP_TIMEOUT_MS)
    private val frames = FrameReader(dumps, gpuProbe)
    @Volatile private var ledger = HandBackState()

    /** Owners that sent a request since they last released. Touched on the thread that answers in order only. */
    private val held = mutableSetOf<HelperOwner>()

    val fanRewrites: Int get() = keeper.rewrites
    val dumpTimeouts: Int get() = dumps.timeouts
    val needsTick: Boolean get() = keeper.driving || holds.pending

    /**
     * Recommended delay before the next [tick]: 100 ms while ramping, 500 ms when the fan is
     * steady, and no later than a timing combo is due.
     */
    val tickIntervalMs: Long
        get() {
            val others = when {
                keeper.driving -> if (keeper.steady) STEADY_TICK_MS else FAST_TICK_MS
                else -> Long.MAX_VALUE
            }
            val due = if (holds.pending) holds.dueInMs().coerceAtLeast(MIN_TICK_MS) else Long.MAX_VALUE
            return minOf(others, due).takeIf { it != Long.MAX_VALUE } ?: 0L
        }

    /**
     * Called with true when power first sends a request, and false when it releases, so tests observe power's hold
     * through this hook. On the thread that answers in order.
     */
    var onPowerHeld: (Boolean) -> Unit = {}

    /**
     * Called when [needsTick] changes: true while the fan keeper is driving or a combo is timing; false when
     * neither needs ticks.
     */
    var onTickNeeded: (Boolean) -> Unit = {}

    private var lastTickNeeded = false
    private var lastTickIntervalMs = 0L

    /** A record from a button reader thread, or a press the app passed on. */
    private fun onButton(r: InputRecord, atMs: Long = clock()): List<HelperPush> {
        val was = holds.pending
        val pushes = holds.onRecord(r, atMs)
        if (holds.pending || was) updateTicker()
        return pushes
    }

    private fun fromPad(read: InputRecord, otherPad: Boolean): List<HelperPush> {
        // AYN swaps the buttons of the Thor's own gamepad only, and the combinations come in the codes that one sends.
        val r = if (otherPad && read.isKey && heard.swapped) read.copy(code = InputDeviceList.inOtherLayout(read.code)) else read
        val bothWays = r.code in twoWays || otherPad && r.code in heard.codes
        return when {
            bothWays -> if (r.isKey && r.value != 2 && counts(r.code, "gamepad", r.held) { fromPad(r.held) }) onButton(r) else emptyList()
            r.code in heard.codes -> emptyList()
            else -> onButton(r)
        }
    }

    private fun fromApp(p: Request.Press): List<HelperPush> {
        if (!counts(p.code, "service", p.down) { fromApp(p.down) }) return emptyList()
        // A press that waited somewhere on its way still lasted as long as it did.
        val now = clock()
        return onButton(InputRecord.key(p.code, p.down), p.atMs?.coerceIn(now - LATEST_PRESS_MS, now) ?: now)
    }

    private fun counts(code: Int, way: String, down: Boolean, once: TwoWayPresses.() -> Boolean): Boolean {
        val yes = (twoWays[code] ?: otherPadWays.getOrPut(code) { TwoWayPresses(clock) }).once()
        if (code == InputDeviceList.KEY_BACK) backSeen("$way ${if (down) "down" else "up"}, ${if (yes) "counted" else "the same press again"}")
        return yes
    }

    private fun pass(code: Int, down: Boolean): String {
        if (down) twoWays[code]?.written()
        return if (pad.pass(code, down)) Wire.ok() else Wire.err("could not pass $code on")
    }

    /** A gamepad went away, and what was held on it may never be let go. Buttons held elsewhere count again from their next press. */
    private fun onButtonsGone() {
        holds.forget()
        updateTicker()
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
        val inOrder = Executors.newSingleThreadExecutor { r -> Thread(r, "helper-requests").apply { isDaemon = true } }
        try {
            input.bufferedReader().useLines { seq ->
                seq.forEach { line ->
                    val quick = Quick.unwrap(line)
                    if (quick == null) inOrder.execute { lines.send(handle(line)) } else lines.send(Quick.wrap(quick.first, handleQuick(quick.second)))
                }
            }
        } catch (_: IOException) {
        }
        // What is still being done ends before anything is handed back.
        inOrder.shutdown()
        while (!inOrder.awaitTermination(1, TimeUnit.MINUTES)) Unit
        out = null
        return HelperOwner.entries.filter { it in held }.flatMap { handBack(it) }
    }

    /** Every tick from the helper's ticker thread. */
    fun tick() {
        keeper.tick()
        syncTickerInterval()
        holds.tick()?.let {
            out?.send(it.encode())
            updateTicker()
        }
    }

    /** On the thread that reads the connection: only what is done at once and takes no part in who holds the helper. */
    private fun handleQuick(line: String): String = answer {
        when (val r = Request.decode(line)) {
            is Request.Press -> press(r)
            is Request.Pass -> pass(r.code, r.down)
            is Request.GyroTurn -> gyroTurn(r)
            else -> Wire.err("not a quick request")
        }
    }

    private fun press(r: Request.Press): String {
        fromApp(r).forEach { out?.send(it.encode()) }
        return Wire.ok()
    }

    private inline fun answer(work: () -> String): String = try {
        work()
    } catch (e: ProtocolException) {
        Wire.err(e.message ?: "bad request")
    } catch (e: Exception) {
        Wire.err("${e.javaClass.simpleName}: ${e.message}")
    }

    internal fun handle(line: String): String = answer {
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
            is Request.Holds -> { holds.watch(r.combos); buttons.update(); updateTicker(); Wire.ok() }
            is Request.Key -> if (pressKey(r.keyCode)) Wire.ok() else Wire.err("could not press ${r.keyCode}")
            Request.FocusedDisplay -> focusedDisplay()?.let { Wire.ok("$it") } ?: Wire.err("no display in use")
            is Request.Heard -> { heard = r; Wire.ok() }
            is Request.Press -> press(r)
            is Request.Pass -> pass(r.code, r.down)
            is Request.Gyro -> if (gyro(r)) Wire.ok() else Wire.err("no gamepad to add the gyroscope to")
            is Request.GyroTurn -> gyroTurn(r)
            is Request.CanPass -> Wire.ok(if (pad.has(r.code)) "1" else "0")
            is Request.Live -> { holds.live(r.on); buttons.update(); updateTicker(); Wire.ok() }
            is Request.HomeLock -> if (homeLock(r.on)) Wire.ok() else Wire.err("could not write the Home lock")
            is Request.Frames -> Wire.ok(FrameCodec.fields(frames.read(r.pkg, r.targetFps, r.refreshHz, r.probe, r.overlay, r.gpuSweep)))
            Request.ReleaseScreenHz -> if (screen?.release() == true) Wire.ok() else Wire.err("could not release the screen's rate")
            Request.FramesStop -> { frames.stop(); Wire.ok() }
            is Request.LightsLook -> { lights.play(r.look, r.startMs, r.beat); Wire.ok() }
            is Request.LightsInputs -> { lights.inputs(r.batteryPercent, r.charging, r.brightness, r.sticks, r.bottomOnly); Wire.ok() }
            Request.LightsStop -> { lights.stop(); Wire.ok() }
            is Request.LightsPut -> if (lights.put(r.key, r.value)) Wire.ok() else Wire.err("could not write ${r.key}")
            is Request.LightsLedger -> { lights.ledger(r.ledger); Wire.ok() }
            is Request.LightsPreview -> { lights.preview(r.pair); Wire.ok() }
            Request.LightsStats -> Wire.ok(LightsCodec.stats(lights.stats()))
        }
    }

    private fun handBack(owner: HelperOwner): List<StepOutcome> = when (owner) {
        HelperOwner.POWER -> powerHandBack().outcomes
        HelperOwner.LIGHTS -> lights.handBack().map { StepOutcome(it) }
        HelperOwner.INPUT -> { inputHandBack(); emptyList() }
        HelperOwner.GYRO -> { gyroPad?.stop(); emptyList() }
    }

    /** The shortcuts let go: no combos, no live report, nothing stays pressed, and the button reader closes. */
    private fun inputHandBack() {
        pad.releaseAll()
        holds.watch(emptyList())
        holds.live(false)
        heard = Request.Heard(emptySet())
        if (homeUnlocked) homeLock(true)
        buttons.update()
        updateTicker()
    }

    private fun gyro(r: Request.Gyro): Boolean = when {
        gyroPad == null -> false
        r.on -> gyroPad.start(r.hold)
        else -> { gyroPad.stop(); true }
    }

    private fun gyroTurn(r: Request.GyroTurn): String =
        if (gyroPad?.turn(Deflection(r.x / 1000f, r.y / 1000f)) == true) Wire.ok() else Wire.err("the gamepad is gone")

    private fun homeLock(on: Boolean?): Boolean {
        if (on != null && !writeHomeLock(on)) return false
        homeUnlocked = on == false
        return true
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
            HelperOwner.GYRO -> {
                gyroPad?.stop()
                Wire.ok()
            }
        }
    }

    private class PowerHandBack(val outcomes: List<StepOutcome>, val restored: HandBackState)

    companion object {
        /** A frame read makes several dumps; after one times out the rest return at once, so the app's death is seen within a second. */
        const val DUMP_TIMEOUT_MS = 750L

        /** How long ago a press the app tells of can have been. */
        private const val LATEST_PRESS_MS = 10_000L
        const val FAST_TICK_MS = 100L
        const val STEADY_TICK_MS = 500L
        /** The soonest tick a due combo asks for, so a late tick never spins. */
        const val MIN_TICK_MS = 5L
    }

    /**
     * Stops driving the fan, turns TimeStats off, then runs power's hand-back. The
     * big core comes online first so its policy can be read. The fan goes back to AYN's mode from before when
     * the ledger says power drove it or the keeper was driving it.
     */
    private fun powerHandBack(): PowerHandBack {
        val wasDriving = keeper.driving
        keeper.target(null)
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
