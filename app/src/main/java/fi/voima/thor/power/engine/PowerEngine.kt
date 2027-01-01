package fi.voima.thor.power.engine

import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.power.device.CustomGovernor
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.FanPlans
import fi.voima.thor.power.device.GpuTable
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.PowerPlans
import fi.voima.thor.power.device.Step
import fi.voima.thor.power.device.SysFs
import fi.voima.thor.power.device.ThorLayout
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.store.PowerStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Turns power settings into device state through the root helper. Every input is a message to the power [loop];
 * nothing else writes to the device. Ticks once a second while running with the screen on. With the screen off it checks the
 * temperatures every [CHECK_MS] while the Thor is awake, and on the charger or with the fan on it wakes the Thor for it.
 */
class PowerEngine(
    private val store: PowerStore,
    private val port: PowerPort,
    private val layout: SysFs,
    private val sensors: Sensors,
    private val loop: PowerLoop,
    private val wakeLock: WakeLock,
    /** The raw vendor `fan_mode`, read through the ContentResolver; null when unknown. */
    private val vendorFanMode: () -> Int? = { null },
    /** AYN's raw `performance_mode`, read through the ContentResolver; null when unknown. */
    vendorPerfMode: () -> Int? = { null },
    now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val log: (String) -> Unit = {},
    /** Held while the fan runs on the charger with the screen off, so the Thor can't fall asleep over it. */
    private val guardLock: WakeLock = WakeLock.None,
    private val alarm: CheckAlarm = CheckAlarm.None,
    /** The controller layout, read through the ContentResolver; null when unknown. */
    vendorLayout: () -> ControllerStyle? = { null },
    /** Counts the Thor's starts. */
    boot: () -> Int = { 0 },
    /** DroidDeck, the one app known to control the GPU itself, is installed. */
    otherGpuApp: () -> Boolean = { false },
) {
    private val problems = Problems { text, detail ->
        _problemDetail.value = detail
        _problem.value = text
    }
    private val ledger = LedgerBook(store, port) { screenOn }
    private val reconciler = Reconciler(port, ledger, problems, vendorPerfMode, now)
    private val clock = now
    private val other = OtherGpuApp(port, otherGpuApp)
    private var lookedAt: Long? = null

    /** The last look found the other app gone; a second one makes sure, since it lets go for a moment between games. */
    private var goneOnce = false
    private var opened = false
    private val fan = FanDriver(port, ledger, problems, loop, wakeLock, { screenOn }, vendorFanMode, now, log)
    private val buttons = GameButtons(port, ledger, vendorLayout, boot)
    private val tickListeners = mutableListOf<(Readings) -> Unit>()
    private val stopListeners = mutableListOf<() -> Unit>()

    private var run = false
    private var active = false
    private var screenOn = true
    private var game: String? = null
    private var gameShown = true
    private var auto: AutoOutput? = null
    private var asleep = false
    private var connection: Int? = null
    private var helperNotRunning = false
    private var firstConnection = true
    private var tables: Tables? = null
    private var cancelTick: (() -> Unit)? = null
    private var cancelCheck: (() -> Unit)? = null
    /** The last check left the fan running, and only a helper can stop it. */
    private var fanLeftOn = false
    private var previewFanPercent: Int? = null
    private var lab: PowerLab? = null
    private var inTick = false

    /** Power is off, and goes on only until AYN can have the fan back: see [letGo]. */
    private var waiting = false

    /** Power stopped while no helper answered, so the clocks go back with the next one. Only once: another app may set its own after. */
    private var clocksOwed = false

    /** Give-backs of the fan that failed since power was last on. */
    private var failedGiveBacks = 0

    /** The last give-back failed, and the next try waits for the screen to come on. */
    private var retryAtScreenOn = false

    /** The `fan_mode` a failed give-back left. It can be its own first step, Smart, which isn't the player's pick. */
    private var modeLeft: Int? = null

    private val _problem = MutableStateFlow<String?>(null)

    /** The last problem text for the Performance tab, or null. */
    val problem: StateFlow<String?> = _problem.asStateFlow()

    private val _problemDetail = MutableStateFlow<String?>(null)

    /** What lies behind [problem], for diagnostics (asked and read-back values); null when it has none. */
    val problemDetail: StateFlow<String?> = _problemDetail.asStateFlow()

    private val _desired = MutableStateFlow<Desired?>(null)

    /** What power wants now; null while it doesn't run. */
    val desired: StateFlow<Desired?> = _desired.asStateFlow()

    private val _gpuTaker = MutableStateFlow<GpuTaker?>(null)

    /** How another app controls the GPU now, while power leaves it alone; null when power has it. */
    val gpuTaker: StateFlow<GpuTaker?> = _gpuTaker.asStateFlow()

    private val _autoFan = MutableStateFlow<AutoTier?>(null)

    /** The curve the Auto fan profile runs now; null while Auto isn't driving the fan. */
    val autoFan: StateFlow<AutoTier?> = _autoFan.asStateFlow()

    private val _ticking = MutableStateFlow(false)

    /** True while the 1 Hz screen-on tick loop is active. */
    val ticking: StateFlow<Boolean> = _ticking.asStateFlow()

    init {
        port.watch { s -> loop.post { onStatus(s) } }
    }

    /** Starts power; it runs when [run] says so. Safe to call again; later calls only update [run] and [screenOn]. */
    fun start(run: Boolean, screenOn: Boolean) = loop.post {
        this.screenOn = screenOn
        port.screen(screenOn)
        this.run = run
        update()
    }

    /** Manage power on, setup finished, no other power app, running on a Thor. False hands back and stops the helper. */
    fun setRun(run: Boolean) = loop.post {
        this.run = run
        update()
    }

    fun settingsChanged() = loop.post { update(retryHelper = true) }

    /** Temporarily auditions [percent] % fan speed (null clears preview and resumes active profile). */
    fun previewFan(percent: Int?) = loop.post {
        val clamped = if (percent != null && (!run || !active || !screenOn)) null else percent?.coerceIn(FanSpeed.MIN, FanSpeed.MAX)
        if (previewFanPercent == clamped) return@post
        previewFanPercent = clamped
        if (connection != null) sync(fromTick = true)
    }

    /**
     * Holds [fan], [limits] and [governor] for [seconds] in place of the player's, for a measurement; 0 ends it. Not with the screen
     * off: no tick would end it.
     */
    fun lab(fan: FanWant?, limits: Limits?, seconds: Int, governor: CustomGovernor? = null) = loop.post {
        lab = if (seconds <= 0 || !screenOn) null else PowerLab(fan, limits, clock() + seconds.coerceAtMost(PowerLab.MAX_S) * 1_000L, governor)
        update()
    }

    /** Whether a measurement holds something now. */
    val labOn: Boolean get() = lab?.let { clock() < it.untilMs } == true

    /** The game in front on the top screen, or null. */
    fun setGame(pkg: String?) {
        if (inTick) {
            game = pkg
            return
        }
        loop.post {
            game = pkg
            update()
        }
    }

    /** Whether [setGame]'s game is what the top screen shows. From a tick listener only; the tick applies it. */
    fun setGameShown(shown: Boolean) {
        gameShown = shown
    }

    /** The player's own controller layout while the app in front has another, else null. */
    val ownButtons: StateFlow<ControllerStyle?> = buttons.own

    /** Auto's outputs for the current session, or null when none runs. */
    fun setAuto(output: AutoOutput?) {
        if (inTick) {
            auto = output
            return
        }
        loop.post {
            auto = output
            update()
        }
    }

    /** The vendor `fan_mode` changed (its ContentObserver fired); power takes the fan back if it drives it. */
    fun vendorFanChanged() = loop.post {
        if (active && connection != null) fan.checkVendor()
    }

    fun setScreen(on: Boolean) = loop.post {
        if (screenOn == on) return@post
        screenOn = on
        port.screen(on)
        if (connection != null) ledger.push()
        if (!on) {
            previewFanPercent = null
            lab = null
            stopTicks()
            check { r -> fan.screenOff(fanWanted(), r) }
        } else {
            stopChecks()
            retryAtScreenOn = false
        }
        update()
        if (on && connection != null) scheduleTick()
    }

    /** Checks now: the wake-up is due, or the charger went in or out. Does nothing with the screen on. */
    fun checkFan() = loop.post { checkScreenOff() }

    private fun fanWanted(): FanWant? = tables?.let { desire(inputs(), it) }?.fan

    private fun checkScreenOff() = check { r -> fan.guard(fanWanted(), r) }

    /** One look at the temperatures with the screen off. The next one always follows: nothing else would see a hot Thor. */
    private fun check(run: (Readings) -> Boolean) {
        cancelCheck?.invoke()
        cancelCheck = null
        if (!active || screenOn) return
        if (connection == null) return retryHelper()
        // Not known counts as hot on the charger: look again soon, and awake.
        var plugged = true
        var spinning = true
        try {
            val r = sensors.readThermal()
            plugged = r.plugged
            spinning = run(r)
        } catch (e: Exception) {
            log("power: a check with the screen off failed: $e")
        } finally {
            if (plugged && spinning) guardLock.acquire(CHECK_MS + LOCK_SLACK_MS) else guardLock.release()
            fanLeftOn = spinning
            if (plugged || spinning) alarm.set(WAKE_MS) else alarm.cancel()
            cancelCheck = loop.schedule(CHECK_MS) { checkScreenOff() }
        }
    }

    /** With the screen on the player sees that the helper gave up. With it off nobody does, and the fan needs it. */
    private fun retryHelper() {
        if (helperNotRunning) {
            helperNotRunning = false
            port.start()
        }
        awaitHelper()
    }

    /** The tries stand still while the Thor sleeps. So on the charger it wakes for them, and stays awake while the fan is needed. */
    private fun awaitHelper() {
        var plugged = true
        var hot = true
        try {
            val r = sensors.readThermal()
            plugged = r.plugged
            hot = fan.needed(fanWanted(), r)
        } catch (e: Exception) {
            log("power: a check without the helper failed: $e")
        }
        if (plugged && hot) guardLock.acquire(WAKE_MS + LOCK_SLACK_MS)
        if (fanLeftOn || plugged || hot) alarm.set(WAKE_MS) else alarm.cancel()
        cancelCheck = loop.schedule(WAKE_MS) { checkScreenOff() }
    }

    private fun stopChecks() {
        cancelCheck?.invoke()
        cancelCheck = null
        fanLeftOn = false
        alarm.cancel()
        guardLock.release()
    }

    /** The sleep rewrite's hook: Battery saver caps and walt while asleep, when the owner wants lower clocks. */
    fun onSleepStarted() = loop.post {
        val s = store.value
        if (!s.lowerClocksAsleep || !s.manage) return@post
        asleep = true
        update()
    }

    /** The sleep rewrite's hook: the current mode again. */
    fun onRealWake() = loop.post {
        asleep = false
        update()
    }

    /** Runs on the loop at every tick, before power syncs; units that step per tick (Auto) hook in here. */
    fun addTickListener(listener: (Readings) -> Unit) = loop.post { tickListeners += listener }

    /** Runs on the loop whenever ticking stops: screen off, helper lost, power stopped. */
    fun addStopListener(listener: () -> Unit) = loop.post { stopListeners += listener }

    /** The game in front, as the loop last heard. Read on the loop only. */
    val gameInFront: String? get() = game

    /** The GPU table of the current helper connection, or null. Read on the loop only. */
    val gpuTable: GpuTable? get() = tables?.gpu

    private fun inputs() = PowerInputs(store.value, run, game, auto, asleep, gameShown)

    private fun update(retryHelper: Boolean = false) {
        if (!run) {
            letGo()
            _desired.value = null
            return
        }
        failedGiveBacks = 0
        retryAtScreenOn = false
        modeLeft = null
        val again = waiting
        waiting = false
        clocksOwed = false
        if (again) connection?.let { return connected(it) }
        if (!active) {
            active = true
            firstConnection = true
            helperNotRunning = false
            port.start()
        } else if ((retryHelper || again) && helperNotRunning) {
            helperNotRunning = false
            port.start()
        }
        if (connection != null) sync(fromTick = false)
    }

    private fun onStatus(s: HelperStatus) {
        if (!active) return
        when (s) {
            is HelperStatus.Up -> {
                helperNotRunning = false
                if (s.connection != connection) connected(s.connection)
            }
            is HelperStatus.NotRunning -> {
                connection = null
                helperNotRunning = true
                stopTicks()
                fan.cancelScreenOffRamp()
                if (run) problems.set(HELPER, s.message)
                if (!screenOn && cancelCheck == null) awaitHelper()
            }
            else -> {
                connection = null
                helperNotRunning = false
                stopTicks()
                fan.cancelScreenOffRamp()
                if (!screenOn && cancelCheck == null) awaitHelper()
            }
        }
    }

    private fun connected(n: Int) {
        connection = n
        problems.set(HELPER, null)
        if (!run) return connectedToLetGo()
        val t = readTables()
        tables = t
        buttons.connected(firstConnection)
        other.connected()
        opened = false
        if (other.mayAct()) lookForOther(t)
        ledger.push()
        if (firstConnection) {
            firstConnection = false
            val want = desire(inputs(), t)
            reconciler.adoptPickedPerfMode()
            fan.adoptPickedMode(want?.fan)
            // When power tunes right away it holds Standard anyway: putting AYN's old performance mode back first
            // would only make the vendor daemon re-pin the mins while the caps are being written. A fan that power
            // takes again right away stays too: read back mid-change, the mode to restore would be the wrong one.
            if (!ledger.value.isEmpty) {
                handBack(t, keepPerfMode = want?.tuning is Tuning.Tuned, keepFan = want != null && want.fan != FanWant.Unmanaged)
            }
        }
        forgetApplied()
        sync(fromTick = false)
        scheduleTick()
        checkScreenOff()
    }

    private fun readTables(): Tables {
        if (ThorLayout.bigCoreOffline(layout)) port.apply(listOf(PowerPlans.coreOnline(ThorLayout.BIG_CPU, true)))
        return Tables.read(layout)
    }

    private fun sync(fromTick: Boolean, readings: Readings = if (fromTick) sensors.read() else Readings()) {
        val t = tables ?: return
        val held = lab?.takeIf { clock() < it.untilMs }
        if (held == null) lab = null
        val base = desire(inputs(), t)?.let { held?.over(it, t) ?: it }
        val preview = previewFanPercent
        val fanned = if (base != null && preview != null) {
            base.copy(
                fan = FanWant.Custom(
                    curve = listOf(
                        fi.voima.thor.power.store.FanPoint(30, preview),
                        fi.voima.thor.power.store.FanPoint(95, preview),
                    ),
                    shift = 0,
                    holdC = null,
                ),
            )
        } else {
            base
        }
        if (fanned != null && other.mayAct() && lookDue(fanned, fromTick)) lookForOther(t)
        val want = if (_gpuTaker.value == null) fanned else fanned?.withoutGpu()
        _desired.value = want
        if (want == null) {
            _autoFan.value = null
            return
        }
        reconciler.sync(want, t.ours(), fromTick)
        buttons.sync(want.buttons)
        fan.sync(want.fan, readings, fromTick)
        _autoFan.value = fan.autoNow
    }

    /**
     * Before every write of the GPU levels, and now and then while DroidDeck is in front or has the GPU: it can take over a
     * GPU that power has no reason to write.
     */
    private fun lookDue(want: Desired, fromTick: Boolean): Boolean {
        val taken = _gpuTaker.value != null
        if (!taken && reconciler.gpuDue(want)) return true
        if (!fromTick || !(taken || OtherGpuApp.isIts(game))) return false
        return goneOnce || lookedAt?.let { clock() - it >= LOOK_MS } != false
    }

    private fun lookForOther(t: Tables) {
        lookedAt = clock()
        val taken = _gpuTaker.value
        val found = when (val answer = other.look()) {
            OtherGpuApp.Answer.Unknown -> return
            OtherGpuApp.Answer.Nobody -> null
            is OtherGpuApp.Answer.By -> answer.taker
        }
        if (found == null) {
            if (taken == null) return
            if (!goneOnce) {
                goneOnce = true
                return
            }
        }
        goneOnce = false
        if (found != taken) {
            _gpuTaker.value = found
            opened = false
            ledger.leaveGpu(found == GpuTaker.LIMITS)
            reconciler.forgetGpu(t.ours())
        }
        // Power's own limit would hold the clock down that the other app asks the driver for, so it goes, once.
        if (found == GpuTaker.PIN && !opened && t.gpu != null) {
            opened = port.apply(PowerPlans.gpuOpen(t.gpu)).getOrNull()?.all { it.ok } == true
        }
    }

    private fun Tables.ours() = if (_gpuTaker.value == null) this else copy(gpu = null)

    private fun Desired.withoutGpu() = copy(tuning = (tuning as? Tuning.Tuned)?.copy(gpuLevel = null, gpuHeldAt = null) ?: tuning)

    private fun tick() {
        cancelTick = null
        if (!active || connection == null || !screenOn) {
            _ticking.value = false
            return
        }
        try {
            val r = sensors.read()
            inTick = true
            try {
                tickListeners.forEach { listener -> guarded { listener(r) } }
            } finally {
                inTick = false
            }
            tables?.let { reconciler.verify(it.ours()) }
            sync(fromTick = true, readings = r)
        } catch (e: Exception) {
            log("power: a tick failed: $e")
        } finally {
            // Without ticks the fan would keep its last speed however hot the Thor gets.
            scheduleTick()
        }
    }

    /** One listener that fails must not keep the fan from following the temperature. */
    private fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            log("power: a tick listener failed: $e")
        }
    }

    private fun scheduleTick() {
        if (!active || connection == null || !screenOn) {
            _ticking.value = false
            return
        }
        if (cancelTick != null) return
        cancelTick = loop.schedule(TICK_MS) { tick() }
        _ticking.value = true
    }

    private fun stopTicks() {
        cancelTick?.invoke()
        cancelTick = null
        _ticking.value = false
        stopListeners.forEach { it() }
    }

    /**
     * Hands back everything the ledger says power changed; what didn't go back stays in the ledger.
     * [keepPerfMode] leaves AYN's performance mode as it is, and in the ledger; [keepFan] does the same for the fan.
     * False when the helper didn't answer.
     */
    private fun handBack(t: Tables, keepPerfMode: Boolean, keepFan: Boolean): Boolean {
        port.fan(null)
        buttons.keepPick()
        val state = ledger.handBackState()
            .let { if (keepPerfMode) it.copy(perfModeBefore = null) else it }
            .let { if (keepFan) it.withoutFan() else it }
        val plan = PowerPlans.handBack(t.policies, t.gpu, t.possible, state)
        val outcomes = port.apply(plan).getOrNull() ?: return false
        ledger.edit { it.handedBack(PowerPlans.restored(state, t.policies, plan, outcomes.map { o -> o.ok })) }
        buttons.publish()
        return true
    }

    /**
     * Power is off. With the screen off the fan can't go back, because any `fan_mode` write starts it, and in passthrough
     * nobody else drives it. So the clocks go back at once, and the guards run on until the screen is on. A process that ended
     * before that leaves the fan in the ledger for the next one, which does the same. A give-back that failed is tried again
     * when the screen next comes on, up to [GIVE_BACK_RETRIES] times: until it works nobody may be driving the fan.
     */
    private fun letGo() {
        val fanOwed = store.ledger.fanDriven && !retryAtScreenOn && failedGiveBacks <= GIVE_BACK_RETRIES
        // Without a helper nothing gives the player's controller layout back.
        val owed = fanOwed || (store.ledger.layout != null && connection == null)
        if (!owed) {
            if (active) handBackAndStop()
            return
        }
        if (connection != null) {
            if (ledger.handBackState().fanDriven) {
                ledger.push()
                handBackAndStop()
            } else if (!waiting || clocksOwed) {
                waiting = true
                previewFanPercent = null
                stopTicks()
                clocksOwed = tables?.let { handBack(it, keepPerfMode = false, keepFan = false) } == false
                reconciler.forget()
                _autoFan.value = null
            }
            return
        }
        // Before the first connection this process has set no clocks.
        if (active && !waiting && !firstConnection) clocksOwed = true
        waiting = true
        previewFanPercent = null
        _autoFan.value = null
        problems.set(HELPER, null)
        if (!active) {
            firstConnection = true
            // Before the helper runs: a ledger sent to it would make it hand back the clocks too.
            if (modeLeft == null || vendorFanMode() != modeLeft) {
                fan.adoptPickedMode(if (store.value.fanMode == FanMode.STOCK) FanWant.Stock else null)
            }
        }
        if (!active || helperNotRunning) {
            active = true
            helperNotRunning = false
            port.start()
        }
    }

    private fun connectedToLetGo() {
        buttons.connected(firstConnection)
        if (firstConnection) buttons.giveBack()
        if (firstConnection && (screenOn || !store.ledger.fanDriven)) {
            if (store.ledger.fanDriven) giveBackFanAlone()
            handBackAndStop()
            return
        }
        tables = readTables()
        ledger.push()
        forgetApplied()
        letGo()
        checkScreenOff()
    }

    /** The clocks went back when the last process ended, and another power app may have set its own since. */
    private fun giveBackFanAlone() {
        val worked = FanPlans.handBack(store.ledger.handBackState().fanBefore).all { step ->
            when (step) {
                is Step.Shell -> port.shell(step.command).isSuccess
                is Step.ExpectOutput -> port.shell(step.command).getOrNull()?.trim() == step.value
                else -> false
            }
        }
        if (worked) store.editLedger { it.fanRestored() }
    }

    /** The helper runs the one hand-back, with the ledger copy it holds, when power lets go. */
    private fun handBackAndStop() {
        previewFanPercent = null
        stopTicks()
        stopChecks()
        buttons.keepPick()
        if (connection != null && _gpuTaker.value != null) lookAtLast()
        port.stop()?.let { restored -> store.editLedger { it.handedBack(restored) } }
        buttons.publish()
        if (store.ledger.fanDriven) {
            failedGiveBacks++
            retryAtScreenOn = true
            modeLeft = vendorFanMode()
            log("power: the fan did not go back (fan_mode $modeLeft), failure $failedGiveBacks")
        }
        waiting = false
        clocksOwed = false
        active = false
        connection = null
        helperNotRunning = false
        forgetApplied()
        _gpuTaker.value = null
        goneOnce = false
        ledger.leaveGpu(false, tell = false)
        _autoFan.value = null
        problems.set(HELPER, null)
    }

    /** The other app may have let go since the last look, and then the GPU goes back like everything else. */
    private fun lookAtLast() {
        if (other.look() == OtherGpuApp.Answer.Nobody) ledger.leaveGpu(false)
    }

    private fun forgetApplied() {
        reconciler.forget()
        fan.forget()
    }

    internal companion object {
        const val TICK_MS = 1_000L

        /** A look runs one short shell command in the helper. */
        const val LOOK_MS = 5_000L

        /** Runs on a clock that stands still while the Thor sleeps: on battery nothing wakes it, and asleep it makes no heat. */
        const val CHECK_MS = 20_000L

        /** Often enough for a battery, and rare enough for Android's limit on alarms in Doze. */
        const val WAKE_MS = 60_000L
        const val LOCK_SLACK_MS = 10_000L
        const val HELPER = "helper"

        /** Few, since another power app may be driving the fan by then. */
        const val GIVE_BACK_RETRIES = 3
    }
}
