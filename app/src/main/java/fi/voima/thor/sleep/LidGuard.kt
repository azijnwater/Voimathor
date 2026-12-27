package fi.voima.thor.sleep

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import android.provider.Settings
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootExec
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Puts the Thor to sleep. Returns whether the key was sent. */
fun interface SleepKey {
    fun press(): Boolean

    companion object {
        /** KEYCODE_SLEEP through root, the same key the panel's Sleep tile sends. Harmless on a sleeping Thor. */
        fun root(shell: RootExec = RootClient.shared) = SleepKey { shell.exec("input keyevent 223").isSuccess }
    }
}

fun interface Cancel {
    fun cancel()
}

/** Time and timers on the sleep thread. Tests use a fake clock that runs tasks as it advances. */
interface Scheduler {
    fun now(): Long
    fun after(ms: Long, task: () -> Unit): Cancel
}

class HandlerScheduler(private val handler: Handler) : Scheduler {
    override fun now() = SystemClock.uptimeMillis()
    override fun after(ms: Long, task: () -> Unit): Cancel {
        val r = Runnable(task)
        handler.postDelayed(r, ms)
        return Cancel { handler.removeCallbacks(r) }
    }
}

/** `is_charging_separation`: read as the app, written and confirmed through root. Null when the setting can't be read. */
fun chargingSeparationSwitch(context: Context, shell: RootExec = RootClient.shared, pause: Pause = Pause.REAL): Switch? {
    val resolver = context.applicationContext.contentResolver
    val read = {
        when (runCatching { Settings.System.getInt(resolver, SEPARATION_SETTING) }.getOrNull()) {
            1 -> true
            0 -> false
            else -> null
        }
    }
    if (read() == null) return null
    return RootSwitch(
        shell, read, { "settings put system $SEPARATION_SETTING ${if (it) 1 else 0}" }, pause,
        confirm = { shell.readFlag("settings get system $SEPARATION_SETTING") },
    )
}

private const val SEPARATION_SETTING = "is_charging_separation"

/**
 * Keeps a closed Thor asleep and lets it charge with the lid closed.
 *
 * Every entry point runs on the sleep thread. The host reports the lid, the dock (external display), the power button
 * and the screen; the screen state is the one from the last screen event, so a power press that wakes a docked Thor
 * is not mistaken for a press while awake. [start] is called while Manage sleep is on and a lid option is on, [stop]
 * when that ends.
 *
 * Charging separation's entry sits in the cycle record with [CycleState.separationHeld] set while the closed lid wants
 * it, so it is not a pending restore then. When the lid no longer wants it, it is given back here; if that fails, the
 * entry stays as a pending restore that [giveBack] retries with the cycle's other entries.
 */
class LidGuard(
    private val settings: () -> SleepSettings,
    private val record: CycleRecord,
    private val separation: Switch?,
    private val sleepKey: SleepKey,
    private val clock: Scheduler,
    private val log: SleepLog,
    private val pause: Pause,
    private val onSeparationRestored: () -> Unit = {},
    /** The Thor is on and no longer belongs asleep: a screen-on that counted as a false wake is a real one after all. */
    private val onReleased: () -> Unit = {},
) {
    private var running = false
    private var closed = false
    private var docked = false
    private var awake = false
    private var separationWanted = false
    /** On while it belongs asleep. The cycle gives nothing back then. */
    private var heldBack = false

    private var lastKeyAt: Long? = null
    private var keysThisWake = 0
    private var closeTimer: Cancel? = null
    private var undockTimer: Cancel? = null
    private var recheckTimer: Cancel? = null
    private var deferredKey: Cancel? = null

    private val protecting: Boolean get() = running && settings().let { it.enabled && it.lidStayAsleep }
    private val charging: Boolean get() = running && separation != null && settings().let { it.enabled && it.lidCharge }

    /** Closed and undocked with the lid protection on: the Thor belongs asleep. */
    private val belongsAsleep: Boolean get() = protecting && closed && !docked

    /** The lid reader is running; [closed] comes from [LidStart.closed]. A closed, undocked, awake Thor goes to sleep. */
    @Synchronized fun start(closed: Boolean, docked: Boolean, awake: Boolean) {
        if (running) return
        running = true
        this.closed = closed
        this.docked = docked
        this.awake = awake
        separationWanted = false
        if (belongsAsleep && awake) scheduleCloseSleep()
        logLid(reconcileSeparation())
        checkRelease()
    }

    /** Manage sleep off, both lid options off, or the host stopping: give charging separation back. */
    @Synchronized fun stop() {
        running = false
        forget()
        logLid(reconcileSeparation())
        checkRelease()
    }

    /** The lid reader failed: log it once, give back charging separation, and stop until the next [start]. */
    @Synchronized fun readerFailed(reason: String) {
        if (!running) return
        running = false
        forget()
        logLid(listOf(reason) + reconcileSeparation() + "Lid features stopped until the next start")
        checkRelease()
    }

    /** A lid option changed while running. */
    @Synchronized fun settingsChanged() {
        if (!protecting) forget()
        logLid(reconcileSeparation())
        checkRelease()
    }

    @Synchronized fun lidChanged(closed: Boolean) {
        if (closed == this.closed) return
        this.closed = closed
        if (!closed) forget()
        else if (belongsAsleep && awake) scheduleCloseSleep()
        logLid(reconcileSeparation())
        checkRelease()
    }

    @Synchronized fun displayChanged(docked: Boolean) {
        if (docked == this.docked) return
        this.docked = docked
        if (docked) {
            cancelTimers()
        } else if (belongsAsleep && awake) {
            undockTimer?.cancel()
            undockTimer = later(UNDOCK_MS) {
                undockTimer = null
                if (belongsAsleep && awake) sleep("Undocked with the lid closed, put to sleep")
            }
        }
        logLid(reconcileSeparation())
        checkRelease()
    }

    /** Docked use: the power button with the lid closed while awake puts it to sleep. */
    @Synchronized fun powerPressed() {
        if (protecting && closed && awake) sleep("Power button with the lid closed, put to sleep", dockedToo = true)
    }

    @Synchronized fun screenOn() {
        awake = true
        checkRelease()
    }

    @Synchronized fun screenOff() {
        awake = false
        keysThisWake = 0
        recheckTimer?.cancel()
        recheckTimer = null
        checkRelease()
    }

    /** A screen-on with the lid closed, no external display and the lid protection on. */
    @Synchronized fun isFalseWake(): Boolean = belongsAsleep

    /** Called by the cycle instead of waking. The cycle has seen the screen on. */
    @Synchronized fun onFalseWake() {
        awake = true
        sleep("Woke with the lid closed, sent back to sleep")
    }

    /** The cycle's give-back seam: retry a charging-separation entry the lid no longer holds. */
    @Synchronized fun giveBack(lines: MutableList<String>) {
        if (!record.state.separationHeld) giveBackSeparation(lines)
    }

    private fun checkRelease() {
        val released = heldBack && awake && !belongsAsleep
        heldBack = awake && belongsAsleep
        if (released) onReleased()
    }

    private fun scheduleCloseSleep() {
        closeTimer?.cancel()
        closeTimer = later(CLOSE_MS) {
            closeTimer = null
            if (belongsAsleep && awake) sleep("Lid closed, put to sleep")
        }
    }

    /** Sends the sleep key now, or once [KEY_SPACING_MS] has passed since the last one. One key at a time. Docked, only the power button sends one. */
    private fun sleep(line: String, dockedToo: Boolean = false) {
        if (deferredKey != null) return
        val wait = lastKeyAt?.let { it + KEY_SPACING_MS - clock.now() } ?: 0
        if (wait <= 0) return pressKey(line)
        deferredKey = later(wait) {
            deferredKey = null
            if (awake && (belongsAsleep || dockedToo && protecting && closed)) pressKey(line)
        }
    }

    /** After each key, check again in [RECHECK_MS] in case the Thor stayed on, up to [MAX_KEYS] keys per wake. */
    private fun pressKey(line: String) {
        keysThisWake++
        lastKeyAt = clock.now()
        // Written first: the press takes a while and can't be taken back, so a lid that opens meanwhile is heard too late.
        // A log that can't be written must not keep a closed Thor awake.
        // The reason comes first: the Activity page shows an entry's first line.
        runCatching { logLid(listOf(line, "Sleep key at " + LocalTime.now().format(KEY_TIME))) }
        if (!sleepKey.press()) logLid(listOf("Sleep key failed"))
        recheckTimer?.cancel()
        recheckTimer = later(RECHECK_MS) {
            recheckTimer = null
            if (!belongsAsleep || !awake) return@later
            if (keysThisWake < MAX_KEYS) sleep("Still awake with the lid closed, sleep key sent again")
            else logLid(listOf("Still awake with the lid closed after $MAX_KEYS sleep keys, giving up"))
        }
    }

    /** The lid opened, the Thor docked, or the protection stopped: drop every timer. The next screen-on is a real wake. */
    private fun forget() {
        cancelTimers()
        deferredKey?.cancel()
        deferredKey = null
        keysThisWake = 0
    }

    private fun cancelTimers() {
        listOf(closeTimer, undockTimer, recheckTimer).forEach { it?.cancel() }
        closeTimer = null
        undockTimer = null
        recheckTimer = null
    }

    /**
     * Separation goes off when the lid closes undocked and comes back when that ends. Acts only when the want changes
     * (or a held entry survived a restart); a pending entry is retried at wake through [giveBack].
     */
    private fun reconcileSeparation(): List<String> {
        val want = charging && closed && !docked
        val lines = mutableListOf<String>()
        if (want && !separationWanted) takeSeparation(lines)
        if (!want && (separationWanted || record.state.separationHeld)) giveBackSeparation(lines)
        separationWanted = want
        return lines
    }

    private fun takeSeparation(lines: MutableList<String>) {
        val switch = separation ?: return
        val item = Item.CHARGING_SEPARATION
        if (item in record.changes && switch.read() == false) {
            record.setSeparationHeld(true)
            return
        }
        record.change(item, switch, false, lines)
        if (item in record.changes) record.setSeparationHeld(true)
    }

    private fun giveBackSeparation(lines: MutableList<String>) {
        val switch = separation ?: return
        val change = record.changes[Item.CHARGING_SEPARATION] ?: return
        record.setSeparationHeld(false)
        record.restore(Item.CHARGING_SEPARATION, change, switch, pause, lines)
        onSeparationRestored()
    }

    private fun logLid(lines: List<String>) {
        if (lines.isNotEmpty()) log.write(LogKind.LID, lines)
    }

    private fun later(ms: Long, task: () -> Unit): Cancel = clock.after(ms) { synchronized(this) { task() } }

    companion object {
        const val CLOSE_MS = 1_500L
        const val UNDOCK_MS = 500L
        const val RECHECK_MS = 500L
        const val KEY_SPACING_MS = 900L
        const val MAX_KEYS = 5
        private val KEY_TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", java.util.Locale.US)
    }
}
