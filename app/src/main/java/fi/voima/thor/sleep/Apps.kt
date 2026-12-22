package fi.voima.thor.sleep

import androidx.annotation.StringRes
import fi.voima.thor.core.str
import fi.voima.thor.R
import java.util.concurrent.atomic.AtomicInteger

/** An installed package as the apps part sees it. */
data class PackageFacts(val label: String, val versionName: String?, val versionCode: Long)

fun interface Packages {
    /** Null when [packageName] is not installed. */
    fun find(packageName: String): PackageFacts?
}

/** Sends an explicit broadcast with no extras. Returns whether it was sent. */
fun interface Broadcaster {
    fun send(packageName: String, action: String): Boolean
}

/** Syncthing-Fork's localhost health endpoint answered with 200. No answer is never proof that it stopped. */
fun interface SyncthingProbe {
    fun answers(): Boolean
}

/** The default network has `NET_CAPABILITY_INTERNET` and `NET_CAPABILITY_VALIDATED`. */
fun interface NetworkCheck {
    fun validated(): Boolean
}

/** A partial wake lock held until the returned [Cancel] runs, or [ms] passes. */
fun interface WakeLock {
    fun hold(ms: Long): Cancel
}

object SyncthingFork {
    /** In order of preference. */
    val PACKAGES = listOf(
        "com.github.catfriend1.syncthingfork",
        "com.github.catfriend1.syncthingfork.debug",
        "com.github.catfriend1.syncthingandroid",
        "com.github.catfriend1.syncthingandroid.debug",
    )

    /** The stored pick while it is installed, else the first installed package in [PACKAGES]. */
    fun pick(installed: Collection<String>, stored: String?): String? =
        stored?.takeIf { it in installed } ?: PACKAGES.firstOrNull { it in installed }

    fun stop(packageName: String) = "$packageName.action.STOP"
    fun follow(packageName: String) = "$packageName.action.FOLLOW"

    /** The cycle record's earlier state for Syncthing-Fork: whether it answered before STOP. Wake always sends FOLLOW. */
    const val ANSWERED = "running"
    const val UNANSWERED = "unreachable"
    const val STOPPED = "stopped"
}

/** [text] is the page's word, [said] the log's, [action] the broadcast that puts BasicSync in this mode. */
enum class BasicSyncMode(val wire: String, @StringRes private val textRes: Int, val said: String, val action: String) {
    AUTO("AUTO_MODE", R.string.auto, "Auto", BasicSync.AUTO_MODE),
    STARTED("MANUAL_MODE_STARTED", R.string.manual, "manually started", BasicSync.START),
    STOPPED("MANUAL_MODE_STOPPED", R.string.manual, "manually stopped", BasicSync.STOP);

    val text: String get() = str(textRes)

    companion object {
        fun of(wire: String?) = entries.firstOrNull { it.wire == wire }
    }
}

enum class RunState(@StringRes private val textRes: Int) {
    RUNNING(R.string.sync_running), NOT_RUNNING(R.string.sync_stopped), PAUSED(R.string.sync_paused),
    STARTING(R.string.sync_starting), STOPPING(R.string.sync_stopping),
    IMPORTING(R.string.sync_importing), EXPORTING(R.string.sync_exporting);

    val text: String get() = str(textRes)

    companion object {
        fun of(wire: String?) = entries.firstOrNull { it.name == wire }
    }
}

/** The int extras of `STATE_CHANGED`, reported by 3.19 and newer. */
enum class Count(val extra: String) {
    FOLDERS_IDLE("folders_idle_count"),
    FOLDERS_SCANNING("folders_scanning_count"),
    FOLDERS_SYNCING("folders_syncing_count"),
    FOLDERS_CLEANING("folders_cleaning_count"),
    FOLDERS_ERRORED("folders_errored_count"),
    FOLDERS_STARTING("folders_starting_count"),
    DEVICES_CONNECTED("devices_connected_count"),
    DEVICES_SYNCING("devices_syncing_count"),
    DEVICES_PENDING("devices_pending_count"),
}

/** One `STATE_CHANGED` report. A missing or unrecognised extra is null (unknown), never a default. */
data class BasicSyncState(
    val mode: BasicSyncMode?,
    val run: RunState?,
    val blockedReasons: List<String>? = null,
    val counts: Map<Count, Int> = emptyMap(),
) {
    /** What the stop-wait waits for: manually stopped, and not running or paused. */
    val stoppedForSleep: Boolean
        get() = mode == BasicSyncMode.STOPPED && (run == RunState.NOT_RUNNING || run == RunState.PAUSED)

    /** Whether one report says the sync is finished. Anything unknown means not finished. */
    val finished: Boolean
        get() = run == RunState.RUNNING &&
            blockedReasons?.isEmpty() == true &&
            MUST_BE_ZERO.all { counts[it] == 0 } &&
            MUST_BE_SOME.all { (counts[it] ?: 0) > 0 }

    /** The page's text: "Auto, running", "Manual, stopped". */
    val text: String
        get() = listOfNotNull(mode?.text, run?.text).joinToString(", ").replaceFirstChar { it.uppercase() }
            .ifEmpty { str(R.string.state_unknown) }

    companion object {
        private val MUST_BE_ZERO = listOf(
            Count.FOLDERS_ERRORED, Count.FOLDERS_SCANNING, Count.FOLDERS_SYNCING, Count.FOLDERS_CLEANING,
            Count.FOLDERS_STARTING, Count.DEVICES_SYNCING, Count.DEVICES_PENDING,
        )
        private val MUST_BE_SOME = listOf(Count.FOLDERS_IDLE, Count.DEVICES_CONNECTED)

        /** From the broadcast's extras, looked up by name. */
        fun fromExtras(extra: (String) -> Any?): BasicSyncState = BasicSyncState(
            mode = BasicSyncMode.of(extra("mode") as? String),
            run = RunState.of(extra("run_state") as? String),
            blockedReasons = (extra("blocked_reasons") as? Array<*>)?.filterIsInstance<String>(),
            counts = Count.entries.mapNotNull { c -> (extra(c.extra) as? Int)?.let { c to it } }.toMap(),
        )
    }
}

object BasicSync {
    const val PACKAGE = "com.chiller3.basicsync"
    const val STOP = "$PACKAGE.STOP"
    const val START = "$PACKAGE.START"
    const val AUTO_MODE = "$PACKAGE.AUTO_MODE"
    const val REQUEST_STATE = "$PACKAGE.REQUEST_STATE"
    const val STATE_CHANGED = "$PACKAGE.STATE_CHANGED"

    /** 3.18 reports its state; 3.19 adds the counts the sync needs. */
    const val REPORTS_STATE = 0x031200L
    const val REPORTS_COUNTS = 0x031300L

    /** The record's set-to state for an older BasicSync stopped blindly; its earlier state is always Auto. */
    const val STOPPED_BLIND = "stopped_blind"
}

/**
 * The last state BasicSync reported, written by the receiver on any thread. Each report gets a number, so a caller
 * can take a [mark] before sending a command and accept only what was heard [since] it.
 */
class BasicSyncStates {
    private class Heard(val seq: Int, val state: BasicSyncState)

    private val counter = AtomicInteger()
    @Volatile private var last: Heard? = null

    fun heard(state: BasicSyncState) {
        last = Heard(counter.incrementAndGet(), state)
    }

    fun mark(): Int = counter.get()
    fun since(mark: Int): BasicSyncState? = last?.takeIf { it.seq > mark }?.state
    val latest: BasicSyncState? get() = last?.state

    /** The page shows nothing from before it was opened. */
    fun clear() {
        last = null
    }
}

/**
 * How a long step on the sleep thread sees the screen. A screen-on with the lid closed is not a wake: the lid guard
 * is asked to put the Thor back to sleep once per screen-on, since its own events wait behind the running step.
 */
class ScreenWatch(
    private val device: SleepDevice,
    private val isFalseWake: () -> Boolean = { false },
    private val onFalseWake: () -> Unit = {},
) {
    private var sentBack = false

    fun on(): Boolean = device.screenOn()

    fun realWake(): Boolean {
        if (!device.screenOn()) {
            sentBack = false
            return false
        }
        if (!isFalseWake()) return true
        if (!sentBack) {
            sentBack = true
            onFalseWake()
        }
        return false
    }
}
