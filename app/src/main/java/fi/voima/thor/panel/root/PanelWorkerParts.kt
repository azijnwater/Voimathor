package fi.voima.thor.panel.root

import android.app.ActivityManager.RunningAppProcessInfo
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * What [read] makes of a command's output. Fails when the command did or is still running after [timeoutMs]; then it is
 * killed. The read itself has no time limit, and a stuck one would hold the app's queue behind every panel button.
 */
internal fun <T> java.lang.Process.readWithin(timeoutMs: Long, read: (InputStream) -> T): Result<T> {
    val watch = Thread({ if (!waitFor(timeoutMs, TimeUnit.MILLISECONDS)) destroyForcibly() }, "voima-command-watch")
        .apply { isDaemon = true; start() }
    val output = runCatching { inputStream.use(read) }
    watch.join()
    return output.mapCatching { check(waitFor(1, TimeUnit.SECONDS) && exitValue() == 0) { "the command failed" }; it }
}

/** The apps Clean Memory closes: every process of theirs is one Android only keeps for a faster next start. */
internal fun appsToClose(
    processes: List<RunningAppProcessInfo>,
    spare: Set<String>,
    spareUids: Set<Int>,
    isPlayersApp: (String) -> Boolean,
): List<String> {
    val (idle, used) = processes.partition { it.importance == RunningAppProcessInfo.IMPORTANCE_CACHED && it.uid !in spareUids }
    val kept = spare + used.flatMap { it.pkgList.orEmpty().toList() }
    return idle.flatMap { it.pkgList.orEmpty().toList() }.distinct()
        .filter { it !in kept && WatchdogPolicy.isValidPackageName(it) && isPlayersApp(it) }
}

/** How many of [apps] have none of their processes from [before] left. */
internal fun closedApps(apps: List<String>, before: List<RunningAppProcessInfo>, after: List<RunningAppProcessInfo>): Int {
    val left = after.map { it.pid }.toSet()
    return apps.count { app -> before.none { app in it.pkgList.orEmpty() && it.pid in left } }
}

/** Installed by the player. Null, an app Android doesn't know, is not. */
internal fun isPlayersApp(info: ApplicationInfo?): Boolean {
    val system = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP or ApplicationInfo.FLAG_PERSISTENT
    return info != null && info.flags and system == 0 && info.uid % UIDS_PER_USER >= Process.FIRST_APPLICATION_UID
}

/** One of the tasks on a screen, the front one first. [floating]: a picture-in-picture window. */
internal class ScreenTask(val packages: List<String>, val visible: Boolean, val floating: Boolean = false)

/** What a screen shows. On a screen that is off nothing is visible, and the front task with an app is what it shows once it is on. */
internal fun appsInSight(tasks: List<ScreenTask>): List<String> =
    tasks.filter { it.visible }.ifEmpty { listOfNotNull(tasks.firstOrNull { !it.floating && it.packages.isNotEmpty() }) }.flatMap { it.packages }

/** Never closed, whatever Android says about them. */
internal val PROTECTED_PACKAGES = setOf(
    "fi.voima.thor",
    "com.android.systemui",
    "com.android.launcher3",
    "com.odin.dualscreen.assistant",
    "com.odin.gameassistant",
    "com.odin.mapping",
    "com.odin.settings",
)

private const val UIDS_PER_USER = 100_000

/** All a command wrote, or null when it failed or took too long. */
internal fun java.lang.Process.outputWithin(timeoutMs: Long): ByteArray? = readWithin(timeoutMs) { it.readBytes() }.getOrNull()

/** Screenshots that are taken but not saved yet, by the app's number for each. The app limits how many. */
internal class HeldShots {
    private val pictures = ConcurrentHashMap<Int, List<ScreenPicture>>()
    @Volatile private var lastTakenMs = 0L

    /**
     * The worker must not exit now, or they are lost. A save that hangs, such as on a failing card, doesn't count for good:
     * only the worker's exit ends it. Time asleep isn't counted, as a save stands still then too.
     */
    val needWorker: Boolean get() = pictures.isNotEmpty() && SystemClock.uptimeMillis() - lastTakenMs < SAVE_LIMIT_MS

    fun keep(id: Int, taken: List<ScreenPicture>) {
        lastTakenMs = SystemClock.uptimeMillis()
        pictures[id] = taken
    }

    operator fun get(id: Int): List<ScreenPicture>? = pictures[id]

    fun remove(id: Int) {
        pictures.remove(id)
    }

    private companion object {
        const val SAVE_LIMIT_MS = 60_000L
    }
}

/** The followed task's own fps. SurfaceFlinger can still report for the task before it, after that listener is removed. */
internal class TaskFps(private val nowMs: () -> Long = SystemClock::elapsedRealtime) {
    var task: Int = -1
        @Synchronized get
        private set
    private var fps = -1f
    private var atMs: Long? = null

    /** Starts over for [taskId]; -1 follows none. */
    @Synchronized fun follow(taskId: Int) {
        task = taskId
        fps = -1f
        atMs = null
    }

    @Synchronized fun report(taskId: Int, value: Float) {
        if (taskId != task) return
        fps = value
        atMs = nowMs()
    }

    /** -1 without a task, and 0 while the task draws nothing: reports then stop coming. */
    @Synchronized fun read(): Float {
        if (task < 0) return -1f
        val at = atMs ?: return 0f
        return if (nowMs() - at > STALE_MS) 0f else fps
    }

    private companion object {
        const val STALE_MS = 1_600L
    }
}

/**
 * Single-chain FPS task-poll scheduler on [handler].
 *
 * Serializes start, stop, and interactive transitions onto [handler] and reuses a single [Runnable]
 * so rapid off/on switches or repeated wake notifications can never leave duplicate 1 Hz task-scan
 * chains running in parallel.
 */
internal class FpsPollScheduler(
    private val handler: Handler,
    private val intervalMs: Long = 1_000L,
    private val onTick: () -> Unit,
    private val onStop: () -> Unit,
) {
    @Volatile private var active = false
    @Volatile private var interactive = true

    private val tickRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!active || !interactive) return
            // The system can end an activity in the middle of the look, and an exception here would end the worker.
            runCatching(onTick).onFailure { Log.w("PanelWorkerMain", "FPS task scan failed", it) }
            if (active && interactive) {
                handler.removeCallbacks(this)
                handler.postDelayed(this, intervalMs)
            }
        }
    }

    fun setActive(want: Boolean) {
        active = want
        handler.post { reconcileOnMain() }
    }

    fun setInteractive(isInteractive: Boolean) {
        interactive = isInteractive
        handler.post { reconcileOnMain() }
    }

    fun stopNow() {
        active = false
        handler.removeCallbacks(tickRunnable)
        if (Looper.myLooper() == handler.looper) {
            onStop()
        } else {
            handler.post { if (!active) onStop() }
        }
    }

    private fun reconcileOnMain() {
        handler.removeCallbacks(tickRunnable)
        if (active && interactive) {
            handler.post(tickRunnable)
        } else {
            onStop()
        }
    }
}
