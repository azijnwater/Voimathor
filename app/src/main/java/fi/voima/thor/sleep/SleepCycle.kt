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

    /** Step 5, Wi-Fi still on. False means the Thor woke during it: the cycle is abandoned. */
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
) {
    /** Called once a cycle passes its conditions, never for a skipped or cancelled one. */
    @Volatile var onSleepStarted: (() -> Unit)? = null
    /** Called on every real wake, whether or not a cycle ran, and when Manage sleep goes off during a cycle. */
    @Volatile var onRealWake: (() -> Unit)? = null

    private var running = false
    private var delayPending = false
    /** A false wake thawed the paused game: the screen-off that ends it pauses the game again. */
    private var refreezeGame = false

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
            device.screenOn() || s.active -> Unit
            else -> beginDelay()
        }
    }

    /** Manage sleep turned off: cancel a pending delay and give back everything recorded. An active cycle ends here. */
    @Synchronized fun stop() {
        running = false
        refreezeGame = false
        cancelDelay()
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
        if (record.state.active) return pauseGameAgain()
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
        // A frozen game that gets a touch stops answering, so it is thawed before anything else, false wakes included.
        val lines = mutableListOf<String>()
        val thawTried = Item.GAME in record.changes
        if (thawTried) game?.giveBack(record, lines)
        if (steps.isFalseWake()) {
            if (lines.isNotEmpty()) {
                refreezeGame = record.state.active
                log.write(LogKind.LID, listOf("Screen on with the lid closed") + lines)
            }
            return steps.onFalseWake()
        }
        refreezeGame = false
        fire(onRealWake)
        val wokeInDelay = delayPending
        cancelDelay()
        if (!record.state.exists) {
            if (lines.isNotEmpty()) log.write(LogKind.WAKE, lines)
            else if (wokeInDelay) log.write(LogKind.WAKE, listOf("Woke during the delay, nothing changed"))
            return
        }
        val endedCycle = record.state.active
        giveBackAll(lines, thawTried)
        log.write(LogKind.WAKE, lines.ifEmpty { listOf("Nothing to give back") })
        if (!endedCycle) return
        val after = mutableListOf<String>()
        steps.afterWake(after)
        if (after.isNotEmpty()) log.write(LogKind.WAKE, after)
        // The screen went off during it: that screen-off event waits behind this call, so start sleep here.
        if (!device.screenOn()) screenOff()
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
        if (!running || !record.state.active || device.screenOn() || !settings().batterySaverOn) return
        if (Item.BATTERY_SAVER in record.changes) return
        val lines = mutableListOf("Unplugged")
        apply(Item.BATTERY_SAVER, true, lines)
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
        if (failures.isNotEmpty()) return log.write(LogKind.SLEEP, listOf("Sleep skipped") + failures)

        record.setActive(true)
        fire(onSleepStarted)
        val lines = mutableListOf<String>()
        if (!steps.beforeSleepSync(lines)) {
            record.setActive(false)
            lines += "Woke during the sync, sleep abandoned"
            return log.write(LogKind.SLEEP, lines)
        }
        steps.stopApps(record, lines)

        val s = settings()
        val wifiWillChange = s.wifiOff && switches.wifi.read() == true
        val saverWillChange = s.batterySaverOn && !device.pluggedIn() && switches.batterySaver.read() == false
        if (wifiWillChange || saverWillChange) steps.waitForAppsToStop()

        val wanted = buildList {
            if (s.batterySaverOn) add(Item.BATTERY_SAVER to true)
            if (s.wifiOff) add(Item.WIFI to false)
            if (s.bluetoothOff) add(Item.BLUETOOTH to false)
            if (s.locationOff) add(Item.LOCATION to false)
        }
        var woke = false
        for ((item, on) in wanted) {
            if (device.screenOn()) {
                woke = true
                break
            }
            if (item == Item.BATTERY_SAVER && device.pluggedIn()) lines += "Battery Saver not turned on: charging"
            else apply(item, on, lines)
        }
        if (!woke && s.deepDoze && doze != null) {
            if (device.screenOn()) woke = true else doze.apply(record, lines)
        }
        if (!woke && s.pauseGame && game != null) {
            if (device.screenOn()) woke = true else game.apply(record, lines)
        }
        if (woke) lines += "Woke before everything was changed"
        log.write(LogKind.SLEEP, lines.ifEmpty { listOf("Asleep, nothing to change") })
    }

    /** The false wake is over and the cycle goes on: the game it thawed is paused again. */
    private fun pauseGameAgain() {
        if (!refreezeGame) return
        refreezeGame = false
        if (!settings().pauseGame || game == null) return
        val lines = mutableListOf("Back to sleep")
        game.apply(record, lines)
        log.write(LogKind.SLEEP, lines)
    }

    private fun apply(item: Item, on: Boolean, lines: MutableList<String>) {
        switches[item]?.let { record.change(item, it, on, lines) }
    }

    /** Ends the cycle and gives back every entry. What can't be given back stays as a pending restore. */
    private fun giveBackAll(lines: MutableList<String>, thawTried: Boolean = false) {
        if (!thawTried) game?.giveBack(record, lines)
        for (item in Item.SWITCHES) record.changes[item]?.let { restoreSwitch(item, it, lines) }
        doze?.giveBack(record, lines)
        steps.giveBack(record, lines)
        record.setActive(false)
        val pending = record.state.pending
        if (pending.isNotEmpty()) lines += "Not given back: " + Item.labels(pending)
    }

    private fun restoreSwitch(item: Item, change: Change, lines: MutableList<String>) {
        switches[item]?.let { record.restore(item, change, it, pause, lines) }
    }

    private fun fire(hook: (() -> Unit)?) {
        runCatching { hook?.invoke() }
    }

    companion object {
        const val ALARM_FROM_MS = 60_000L
        const val RESTORE_TRIES = 3
        const val RESTORE_GAP_MS = 1_000L
    }
}
