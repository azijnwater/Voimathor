package fi.voima.thor.sleep

enum class LogKind { SLEEP, WAKE, LID, RECOVERY, SYSTEM }

/** The activity log: one group of steps per sleep, wake or recovery. */
fun interface SleepLog {
    fun write(kind: LogKind, steps: List<String>)
}

/** What the cycle reads from the device at the moment it decides. */
interface SleepDevice {
    /** `PowerManager.isInteractive`, the truth about sleep. Broadcasts that disagree with it are ignored. */
    fun screenOn(): Boolean
    fun pluggedIn(): Boolean
}

enum class DelayKind { WAIT, ALARM }

/**
 * Runs the delay and then calls [SleepCycle.delayDue] on the sleep thread.
 * [DelayKind.WAIT] holds a partial wake lock; [DelayKind.ALARM] sets an exact alarm that fires in doze.
 */
interface DelayTimer {
    fun schedule(ms: Long, kind: DelayKind)
    fun cancel()
}

/**
 * The parts of the cycle other features fill in. Each default does nothing, so the cycle runs without them.
 * Steps append short lines to the log group they are given.
 */
interface SleepSteps {
    /** Step 3: why sleep must not run now. Empty means go. */
    fun conditionFailures(): List<String> = emptyList()

    /** After a failed check: how long until time or the battery level could let sleep run, or null when only an event can. */
    fun recheckInMs(): Long? = null

    /** Step 5, skipped while an earlier sleep has left Wi-Fi off. False means the Thor woke during it: the cycle is abandoned. */
    fun beforeSleepSync(log: MutableList<String>): Boolean = true

    /** Step 6: pause apps, recording each in [record] before its command is sent. */
    fun stopApps(record: CycleRecord, log: MutableList<String>) {}

    /** Step 7: called only when Wi-Fi or Battery Saver is about to change. */
    fun waitForAppsToStop() {}

    /**
     * A real wake that ended a cycle, after everything was given back and the Wake entry written (the after-wake
     * sync). Lines go into a second Wake group. When it returns with the screen off, the sleep sequence starts.
     */
    fun afterWake(log: MutableList<String>) {}

    /** Give back whatever this feature recorded. Runs after the switches on wake, restart recovery and stop. */
    fun giveBack(record: CycleRecord, log: MutableList<String>) {}

    /** A screen-on that is not a real wake (closed lid). The cycle then does nothing but call [onFalseWake]. */
    fun isFalseWake(): Boolean = false
    fun onFalseWake() {}

    object None : SleepSteps
}

/** The conditions and the lid in the cycle's seams; [apps] fills the rest. */
class CoreSteps(
    private val conditions: SleepConditions,
    private val lid: LidGuard,
    private val apps: SleepSteps = SleepSteps.None,
) : SleepSteps by apps {
    override fun conditionFailures() = conditions.failures()
    override fun recheckInMs() = conditions.recheckInMs()
    override fun isFalseWake() = lid.isFalseWake()
    override fun onFalseWake() = lid.onFalseWake()
    override fun giveBack(record: CycleRecord, log: MutableList<String>) {
        apps.giveBack(record, log)
        lid.giveBack(log)
    }
}

/**
 * The sleep cycle (going to sleep, waking, giving back). Every entry point runs on the single sleep thread and is
 * serialized here as well. Everything it changes is in [record] first, so any entry point may run after a crash.
 */
class SleepCycle(
    private val settings: () -> SleepSettings,
    private val device: SleepDevice,
    private val switches: SleepSwitches,
    private val record: CycleRecord,
    private val timer: DelayTimer,
    private val log: SleepLog,
    private val pause: Pause,
    private val steps: SleepSteps = SleepSteps.None,
    private val doze: DeepDoze? = null,
    private val game: GameFreeze? = null,
    private val apps: AppsFreeze? = null,
    private val emptyBattery: EmptyBattery? = null,
    /** Timers on the sleep thread, for trying a failed restore again while awake. */
    private val retry: Scheduler? = null,
) {
    /** Called once a cycle passes its conditions, never for a skipped or cancelled one, and again when a new process takes one over. */
    @Volatile var onSleepStarted: (() -> Unit)? = null
    /** Called on every real wake, whether or not a cycle ran, and when Manage sleep goes off during a cycle. */
    @Volatile var onRealWake: (() -> Unit)? = null

    private var running = false
    private var delayPending = false
    /** The conditions held this sleep back. They are checked again on unplugging and after [SleepSteps.recheckInMs]. */
    private var skipped = false
    /** A false wake thawed what was paused: the screen-off that ends it pauses it again. */
    private var refreeze = false
    /** The screen came on before everything was turned off: the next screen-off does the rest. */
    private var sleepCutShort = false
    /** The lid closed while a wake was giving back: the rest and the after-wake sync are left to the next real wake. */
    private var wakeCutShort = false
    private var retryTimer: Cancel? = null

    val state: CycleState get() = record.state

    /** Starts listening and settles whatever a previous process left. Safe to call again. */
    @Synchronized fun start() {
        if (running) return
        running = true
        val s = record.state
        when {
            device.screenOn() && s.exists -> {
                if (s.active) fire(onRealWake)
                if (s.changes.isEmpty()) {
                    record.clear()
                    return
                }
                val lines = mutableListOf("Restored after a restart")
                giveBackAll(lines)
                log.write(LogKind.RECOVERY, lines)
            }
            device.screenOn() -> Unit
            s.active -> {
                emptyBattery?.plan()
                fire(onSleepStarted)
                // The last process may have ended while it was still turning things off. All of this can be done twice.
                sleepCutShort = true
                val lines = mutableListOf("Back to sleep")
                steps.stopApps(record, lines)
                goOn(lines)
            }
            else -> beginDelay()
        }
    }

    /** Manage sleep turned off: cancel a pending delay and give back everything recorded. An active cycle ends here. */
    @Synchronized fun stop() {
        running = false
        refreeze = false
        sleepCutShort = false
        wakeCutShort = false
        skipped = false
        cancelDelay()
        cancelRetry()
        emptyBattery?.cancel()
        if (record.state.active) fire(onRealWake)
        if (!record.state.exists) return
        if (record.changes.isEmpty()) {
            record.clear()
            return
        }
        val lines = mutableListOf("Manage sleep turned off")
        giveBackAll(lines)
        log.write(LogKind.RECOVERY, lines)
    }

    @Synchronized fun screenOff() {
        if (!running || device.screenOn()) return
        cancelRetry()
        if (record.state.active) return goOn()
        if (delayPending) return
        beginDelay()
    }

    /** The timer fired, so the delay is spent either way. Ended during a false wake, the next screen-off starts it again. */
    @Synchronized fun delayDue() {
        if (!running || !delayPending) return
        delayPending = false
        if (!device.screenOn()) goToSleep()
    }

    @Synchronized fun screenOn() {
        if (!running || !device.screenOn()) return
        // A frozen app that gets a touch stops answering, so it is thawed before anything else, false wakes included.
        val lines = mutableListOf<String>()
        val thawTried = Item.GAME in record.changes || Item.APPS in record.changes
        if (thawTried) thaw(lines)
        if (steps.isFalseWake()) {
            if (lines.isNotEmpty()) {
                refreeze = record.state.active
                log.write(LogKind.LID, listOf("Screen on with the lid closed") + lines)
            }
            return steps.onFalseWake()
        }
        refreeze = false
        sleepCutShort = false
        fire(onRealWake)
        emptyBattery?.cancel()
        val wokeInDelay = delayPending && !skipped
        skipped = false
        cancelDelay()
        if (!record.state.exists) {
            if (lines.isNotEmpty()) log.write(LogKind.WAKE, lines)
            else if (wokeInDelay) log.write(LogKind.WAKE, listOf("Woke during the delay, nothing changed"))
            return
        }
        val endedCycle = record.state.active || wakeCutShort
        val finished = giveBackAll(lines, thawTried, lidClosed = steps::isFalseWake)
        wakeCutShort = endedCycle && !finished
        log.write(LogKind.WAKE, lines.ifEmpty { listOf("Nothing to give back") })
        if (!endedCycle) return
        if (finished) {
            val after = mutableListOf<String>()
            steps.afterWake(after)
            if (after.isNotEmpty()) log.write(LogKind.WAKE, after)
        }
        // The screen went off during it: that screen-off event waits behind this call, so start sleep here.
        if (!device.screenOn()) screenOff()
    }

    /** The alarm of [EmptyBattery] fired. */
    @Synchronized fun batteryCheckDue() {
        if (!running || !record.state.active) return
        // A false wake: the Thor goes back to sleep.
        if (device.screenOn()) {
            emptyBattery?.plan()
            return
        }
        val off = emptyBattery?.look { percent ->
            // Thawed first, so a game or an app gets Android's warning that it is about to stop.
            val lines = mutableListOf("Battery at $percent%, turning the Thor off")
            refreeze = Item.GAME in record.changes || Item.APPS in record.changes
            thaw(lines)
            log.write(LogKind.SLEEP, lines)
        }
        // The charger came, or the Thor could not be turned off.
        if (off != true) goOn()
    }

    /** Android drops Battery Saver while plugged in, so sleep gives its own back at once. */
    @Synchronized fun powerConnected() {
        if (!running || !record.state.active) return
        val change = record.changes[Item.BATTERY_SAVER] ?: return
        val lines = mutableListOf("Plugged in")
        restoreSwitch(Item.BATTERY_SAVER, change, lines)
        log.write(LogKind.SLEEP, lines)
    }

    @Synchronized fun powerDisconnected() {
        if (!running || device.screenOn()) return
        if (skipped) {
            cancelDelay()
            return beginDelay()
        }
        if (record.state.active) emptyBattery?.plan()
        if (!record.state.active || !settings().batterySaverOn) return
        if (Item.BATTERY_SAVER in record.changes) return
        val lines = mutableListOf("Unplugged")
        turnSaverOn(lines)
        log.write(LogKind.SLEEP, lines)
    }

    /** Deep Doze switched off while awake: a pending restore of it is given back now. */
    @Synchronized fun deepDozeSwitchedOff() {
        if (record.state.active || doze == null) return
        if (Item.DEEP_DOZE !in record.changes && Item.DOZE_WINDOWS !in record.changes) return
        val lines = mutableListOf("Deep Doze switched off")
        doze.giveBack(record, lines)
        log.write(LogKind.RECOVERY, lines)
    }

    /** Pause the game switched off while awake: a paused game left from a failed thaw is thawed now. */
    @Synchronized fun pauseGameSwitchedOff() {
        if (record.state.active || game == null || Item.GAME !in record.changes) return
        val lines = mutableListOf("Pause the game switched off")
        game.giveBack(record, lines)
        log.write(LogKind.RECOVERY, lines)
    }

    /** An app taken off the list while awake: apps left paused by a failed thaw are thawed now. */
    @Synchronized fun pausedAppsChanged() {
        if (record.state.active || apps == null || Item.APPS !in record.changes) return
        val lines = mutableListOf("Paused apps changed")
        apps.giveBack(record, lines)
        log.write(LogKind.RECOVERY, lines)
    }

    /** "Dismiss" on the pending-restore line. */
    @Synchronized fun forgetPendingRestore() {
        val pending = record.state.pending
        if (pending.isEmpty()) return
        pending.forEach(record::remove)
        log.write(LogKind.RECOVERY, listOf("Pending restore dismissed: " + Item.labels(pending)))
    }

    private fun beginDelay() {
        val ms = settings().delayMs
        if (ms <= 0) return goToSleep()
        delayPending = true
        timer.schedule(ms, if (ms < ALARM_FROM_MS) DelayKind.WAIT else DelayKind.ALARM)
    }

    private fun cancelDelay() {
        if (!delayPending) return
        delayPending = false
        timer.cancel()
    }

    /** Steps 3 to 10. Entries left from a pending restore stay in the record and are given back at the next wake. */
    private fun goToSleep() {
        val failures = steps.conditionFailures()
        if (failures.isNotEmpty()) {
            if (!skipped) log.write(LogKind.SLEEP, listOf("Sleep skipped") + failures)
            skipped = true
            steps.recheckInMs()?.let {
                delayPending = true
                timer.schedule(it, DelayKind.ALARM)
            }
            return
        }
        skipped = false

        record.setActive(true)
        wakeCutShort = false
        fire(onSleepStarted)
        val lines = mutableListOf<String>()
        // A sync would wait a minute for a network, with everything below still running.
        val wifiLeftOff = Item.WIFI in record.changes && switches.wifi.read() != true
        if (!wifiLeftOff && !steps.beforeSleepSync(lines)) {
            record.setActive(false)
            lines += "Woke during the sync, sleep abandoned"
            return log.write(LogKind.SLEEP, lines)
        }
        steps.stopApps(record, lines)
        turnThingsOff(lines)
        log.write(LogKind.SLEEP, lines.ifEmpty { listOf("Asleep, nothing to change") })
        if (!sleepCutShort) emptyBattery?.plan()
    }

    /** Steps 7 to 9, with the wait before them. Stops as soon as the screen is on, false wake or not, and sets [sleepCutShort] then. */
    private fun turnThingsOff(lines: MutableList<String>) {
        refreeze = false
        val s = settings()
        val wifiWillChange = s.wifiOff && switches.wifi.read() == true
        val saverWillChange = s.batterySaverOn && !device.pluggedIn() && switches.batterySaver.read() == false
        if (wifiWillChange || saverWillChange) steps.waitForAppsToStop()

        val wanted = buildList {
            if (s.batterySaverOn) {
                add(Item.SAVER_THEME to false)
                add(Item.BATTERY_SAVER to true)
            }
            // Before the radios: a radio that goes off with its scanning on stays half awake for it.
            if (s.wifiOff) {
                add(Item.WIFI_SCAN to false)
                add(Item.WIFI to false)
            }
            if (s.bluetoothOff) {
                add(Item.BLUETOOTH_SCAN to false)
                add(Item.BLUETOOTH to false)
            }
            if (s.locationOff) add(Item.LOCATION to false)
        }
        var woke = false
        for ((item, on) in wanted) {
            if (device.screenOn()) {
                woke = true
                break
            }
            if (item == Item.SAVER_THEME && (device.pluggedIn() || switches.batterySaver.read() != false)) continue
            if (item == Item.BATTERY_SAVER && device.pluggedIn()) lines += "Battery Saver not turned on: charging"
            else apply(item, on, lines)
        }
        if (!woke && s.deepDoze && doze != null) {
            if (device.screenOn()) woke = true else doze.apply(record, lines)
        }
        if (!woke && (s.pauseGame || s.pausedApps.isNotEmpty())) {
            // Android tells apps one by one that the screen went off, and waits up to 10 s for a frozen one to answer.
            pause.ms(SCREEN_OFF_TOLD_MS)
            if (device.screenOn()) woke = true else freeze(s, lines)
        }
        if (woke) lines += "Woke before everything was changed"
        sleepCutShort = woke
    }

    /** The screen went off during a cycle, or a new process took one over: what is still missing is done now. */
    private fun goOn(lines: MutableList<String> = mutableListOf("Back to sleep")) {
        if (sleepCutShort) {
            turnThingsOff(lines)
        } else {
            // Unplugged while the screen was on: nothing was changed then.
            if (settings().batterySaverOn && !device.pluggedIn() && Item.BATTERY_SAVER !in record.changes && switches.batterySaver.read() == false) {
                turnSaverOn(lines)
            }
            freezeAgain(lines)
        }
        if (lines.size > 1) log.write(LogKind.SLEEP, lines)
        emptyBattery?.planIfNone()
    }

    private fun turnSaverOn(lines: MutableList<String>) {
        apply(Item.SAVER_THEME, false, lines)
        apply(Item.BATTERY_SAVER, true, lines)
    }

    /** What a false wake thawed is paused again. */
    private fun freezeAgain(lines: MutableList<String>) {
        if (!refreeze) return
        refreeze = false
        val s = settings()
        if (!s.pauseGame && s.pausedApps.isEmpty()) return
        pause.ms(SCREEN_OFF_TOLD_MS)
        if (device.screenOn()) refreeze = true else freeze(s, lines)
    }

    private fun freeze(s: SleepSettings, lines: MutableList<String>) {
        if (s.pauseGame) game?.apply(record, lines)
        if (s.pausedApps.isNotEmpty()) apps?.apply(record, s.pausedApps, lines)
    }

    private fun thaw(lines: MutableList<String>) {
        game?.giveBack(record, lines)
        apps?.giveBack(record, lines)
    }

    private fun apply(item: Item, on: Boolean, lines: MutableList<String>) {
        switches[item]?.let { record.change(item, it, on, if (item in Item.PART_OF_A_RADIO) mutableListOf() else lines) }
    }

    /**
     * Ends the cycle and gives back every entry. What can't be given back stays as a pending restore, and so does the rest
     * once [lidClosed] says yes: a radio takes seconds to come on, and the Thor is about to sleep again. Then it returns false.
     */
    private fun giveBackAll(lines: MutableList<String>, thawTried: Boolean = false, lidClosed: () -> Boolean = { false }): Boolean {
        if (!thawTried) thaw(lines)
        val finished = giveBackChanges(lines) { (record.changes.keys - Item.CHARGING_SEPARATION).isNotEmpty() && lidClosed() }
        record.setActive(false)
        val pending = record.state.pending
        if (!finished) lines += "Lid closed again, the rest stays off"
        else if (pending.isNotEmpty()) lines += "Not given back: " + Item.labels(pending)
        if (finished) retryLater(0)
        return finished
    }

    /**
     * The commands for Bluetooth and Wi-Fi go out first, so nothing that hangs after them keeps the radios off. Doze ends next,
     * because Android keeps most apps off the network until then. Bluetooth takes about 2.5 s to come on and is waited for
     * last. The lines keep the order of [Item.SWITCHES], Doze, apps.
     *
     * Once [stop] says yes nothing new starts, but a radio whose command is out is still waited for. False when something stays off.
     */
    private fun giveBackChanges(lines: MutableList<String>, stop: () -> Boolean): Boolean {
        var stopped = false
        fun goesOn(): Boolean {
            if (!stopped) stopped = stop()
            return !stopped
        }
        val switchLines = Item.SWITCHES.associateWith { mutableListOf<String>() }
        val finish = mutableMapOf<Item, () -> Unit>()
        for (item in listOf(Item.BLUETOOTH, Item.WIFI)) {
            val change = record.changes[item] ?: continue
            val switch = switches[item] ?: continue
            if (goesOn()) finish[item] = record.startRestore(item, change, switch, pause, switchLines.getValue(item))
        }
        val dozeLines = mutableListOf<String>()
        if (goesOn()) doze?.giveBackDoze(record, dozeLines)
        for ((item, said) in switchLines) {
            if (item == Item.BLUETOOTH) continue
            val started = finish[item]
            if (started != null) started()
            else record.changes[item]?.let { if (goesOn()) restoreSwitch(item, it, said) }
        }
        if (goesOn()) doze?.giveBackWindows(record, dozeLines)
        val appLines = mutableListOf<String>()
        if (goesOn()) steps.giveBack(record, appLines)
        finish[Item.BLUETOOTH]?.invoke()
        // Root can hang on a radio's command and miss Doze's. Left forced, Doze would keep apps offline until the next wake.
        if (Item.DEEP_DOZE in record.changes && goesOn()) {
            dozeLines.clear()
            doze?.giveBack(record, dozeLines)
        }
        lines += switchLines.values.flatten() + dozeLines + appLines
        return !stopped || (record.changes.keys - Item.CHARGING_SEPARATION).isEmpty()
    }

    private fun retryLater(round: Int) {
        cancelRetry()
        if (!running || record.state.pending.none { it in Item.SWITCHES }) return
        val ms = RETRY_AFTER_MS.getOrNull(round) ?: return
        retryTimer = retry?.after(ms) { retrySwitches(round) }
    }

    private fun cancelRetry() {
        retryTimer?.cancel()
        retryTimer = null
    }

    /** Root can be away for longer than the tries of a wake last. */
    @Synchronized private fun retrySwitches(round: Int) {
        retryTimer = null
        if (!running || record.state.active || !device.screenOn()) return
        val lines = mutableListOf<String>()
        for (item in Item.SWITCHES) record.changes[item]?.let { restoreSwitch(item, it, lines) }
        if (lines.isNotEmpty()) log.write(LogKind.RECOVERY, lines)
        retryLater(round + 1)
    }

    private fun restoreSwitch(item: Item, change: Change, lines: MutableList<String>) {
        switches[item]?.let { record.restore(item, change, it, pause, if (item in Item.PART_OF_A_RADIO) mutableListOf() else lines) }
    }

    private fun fire(hook: (() -> Unit)?) {
        runCatching { hook?.invoke() }
    }

    companion object {
        const val ALARM_FROM_MS = 60_000L
        const val RESTORE_TRIES = 3
        const val SCREEN_OFF_TOLD_MS = 1_000L
        const val RESTORE_GAP_MS = 1_000L
        val RETRY_AFTER_MS = listOf(5_000L, 15_000L, 60_000L)
    }
}
