package fi.voima.thor.power.engine

import fi.voima.thor.power.device.GpuTable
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
    vendorFanMode: () -> Int? = { null },
    /** AYN's raw `performance_mode`, read through the ContentResolver; null when unknown. */
    vendorPerfMode: () -> Int? = { null },
    now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val log: (String) -> Unit = {},
    /** Held while the fan runs on the charger with the screen off, so the Thor can't fall asleep over it. */
    private val guardLock: WakeLock = WakeLock.None,
    private val alarm: CheckAlarm = CheckAlarm.None,
) {
    private val problems = Problems { text, detail ->
        _problemDetail.value = detail
        _problem.value = text
    }
    private val ledger = LedgerBook(store, port) { screenOn }
    private val reconciler = Reconciler(port, ledger, problems, vendorPerfMode, now)
    private val fan = FanDriver(port, ledger, problems, loop, wakeLock, { screenOn }, vendorFanMode, now, log)
    private val tickListeners = mutableListOf<(Readings) -> Unit>()
    private val stopListeners = mutableListOf<() -> Unit>()

    private var run = false
    private var active = false
    private var screenOn = true
    private var game: String? = null
    private var auto: AutoOutput? = null
    private var asleep = false
    private var connection: Int? = null
    private var helperNotRunning = false
    private var firstConnection = true
    private var tables: Tables? = null
    private var cancelTick: (() -> Unit)? = null
    private var cancelCheck: (() -> Unit)? = null
    /** The last check was on the charger, or left the fan running. */
    private var needsWaking = false
    private var previewFanPercent: Int? = null
    private var inTick = false

    private val _problem = MutableStateFlow<String?>(null)

    /** The last problem text for the Performance tab, or null. */
    val problem: StateFlow<String?> = _problem.asStateFlow()

    private val _problemDetail = MutableStateFlow<String?>(null)

    /** What lies behind [problem], for diagnostics (asked and read-back values); null when it has none. */
    val problemDetail: StateFlow<String?> = _problemDetail.asStateFlow()

    private val _desired = MutableStateFlow<Desired?>(null)

    /** What power wants now; null while it doesn't run. */
    val desired: StateFlow<Desired?> = _desired.asStateFlow()

    private val _autoFan = MutableStateFlow<AutoTier?>(null)

    /** The curve the Auto fan profile runs now; null while Auto isn't driving the fan. */
    val autoFan: StateFlow<AutoTier?> = _autoFan.asStateFlow()

    init {
        port.watch { s -> loop.post { onStatus(s) } }
    }

    /** Starts power; it runs when [run] says so. Safe to call again; later calls only update [run] and [screenOn]. */
    fun start(run: Boolean, screenOn: Boolean) = loop.post {
        this.screenOn = screenOn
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
        val clamped = if (percent != null && (!active || !screenOn)) null else percent?.coerceIn(FanSpeed.MIN, FanSpeed.MAX)
        if (previewFanPercent == clamped) return@post
        previewFanPercent = clamped
        if (connection != null) sync(fromTick = true)
    }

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
        if (connection != null) ledger.push()
        if (!on) {
            previewFanPercent = null
            stopTicks()
            check { r -> fan.screenOff(fanWanted(), r) }
        } else {
            stopChecks()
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
            val r = sensors.read()
            plugged = r.plugged
            spinning = run(r)
        } catch (e: Exception) {
            log("power: a check with the screen off failed: $e")
        } finally {
            if (plugged && spinning) guardLock.acquire(CHECK_MS + LOCK_SLACK_MS) else guardLock.release()
            needsWaking = plugged || spinning
            if (needsWaking) alarm.set(WAKE_MS) else alarm.cancel()
            cancelCheck = loop.schedule(CHECK_MS) { checkScreenOff() }
        }
    }

    /** With the screen on the player sees that the helper gave up. With it off nobody does, and the fan needs it. */
    private fun retryHelper() {
        if (helperNotRunning) {
            helperNotRunning = false
            port.start()
        }
        if (needsWaking) alarm.set(WAKE_MS)
        cancelCheck = loop.schedule(WAKE_MS) { checkScreenOff() }
    }

    private fun stopChecks() {
        cancelCheck?.invoke()
        cancelCheck = null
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

    private fun inputs() = PowerInputs(store.value, run, game, auto, asleep)

    private fun update(retryHelper: Boolean = false) {
        if (!run) {
            if (active) handBackAndStop()
            _desired.value = null
            return
        }
        if (!active) {
            active = true
            firstConnection = true
            helperNotRunning = false
            port.start()
        } else if (retryHelper && helperNotRunning) {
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
                problems.set(HELPER, s.message)
            }
            else -> {
                connection = null
                helperNotRunning = false
                stopTicks()
                fan.cancelScreenOffRamp()
            }
        }
    }

    private fun connected(n: Int) {
        connection = n
        problems.set(HELPER, null)
        val t = readTables()
        tables = t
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
        val base = desire(inputs(), t)
        val preview = previewFanPercent
        val want = if (base != null && preview != null) {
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
        _desired.value = want
        if (want == null) {
            _autoFan.value = null
            return
        }
        reconciler.sync(want, t, fromTick)
        fan.sync(want.fan, readings, fromTick)
        _autoFan.value = fan.autoNow
    }

    private fun tick() {
        cancelTick = null
        if (!active || connection == null || !screenOn) return
        try {
            val r = sensors.read()
            inTick = true
            try {
                tickListeners.forEach { listener -> guarded { listener(r) } }
            } finally {
                inTick = false
            }
            tables?.let { reconciler.verify(it) }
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
        if (cancelTick != null || !screenOn) return
        cancelTick = loop.schedule(TICK_MS) { tick() }
    }

    private fun stopTicks() {
        cancelTick?.invoke()
        cancelTick = null
        stopListeners.forEach { it() }
    }

    /**
     * Hands back everything the ledger says power changed; what didn't go back stays in the ledger.
     * [keepPerfMode] leaves AYN's performance mode as it is, and in the ledger; [keepFan] does the same for the fan.
     */
    private fun handBack(t: Tables, keepPerfMode: Boolean, keepFan: Boolean) {
        port.fan(null)
        val state = ledger.handBackState()
            .let { if (keepPerfMode) it.copy(perfModeBefore = null) else it }
            .let { if (keepFan) it.withoutFan() else it }
        val plan = PowerPlans.handBack(t.policies, t.gpu, t.possible, state)
        val outcomes = port.apply(plan).getOrNull() ?: return
        ledger.edit { it.handedBack(PowerPlans.restored(state, t.policies, plan, outcomes.map { o -> o.ok })) }
    }

    /** The helper runs the one hand-back, with the ledger copy it holds, when power lets go. */
    private fun handBackAndStop() {
        previewFanPercent = null
        stopTicks()
        stopChecks()
        port.stop()?.let { restored -> store.editLedger { it.handedBack(restored) } }
        active = false
        connection = null
        helperNotRunning = false
        forgetApplied()
        _autoFan.value = null
        problems.set(HELPER, null)
    }

    private fun forgetApplied() {
        reconciler.forget()
        fan.forget()
    }

    internal companion object {
        const val TICK_MS = 1_000L

        /** Runs on a clock that stands still while the Thor sleeps: on battery nothing wakes it, and asleep it makes no heat. */
        const val CHECK_MS = 20_000L

        /** Often enough for a battery, and rare enough for Android's limit on alarms in Doze. */
        const val WAKE_MS = 60_000L
        const val LOCK_SLACK_MS = 10_000L
        const val HELPER = "helper"
    }
}
