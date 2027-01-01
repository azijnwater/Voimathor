package fi.voima.thor.recents

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.hardware.HardwareBuffer
import android.os.IBinder
import fi.voima.thor.panel.root.Finger
import fi.voima.thor.panel.root.OpenTask
import fi.voima.thor.panel.root.Overview
import fi.voima.thor.panel.root.PanelWorkerClient
import fi.voima.thor.panel.root.RecentTasks
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** [result] as [RecentTasks] gives it, and afterwards the task in front on the top screen and the screen the buttons go to, or -1. [emptied]: see [RecentTasks.close]. */
internal class RootAnswer(val result: Int, val top: Int, val buttons: Int = -1, val emptied: Int = -1)

/** [how] as [RecentTasks] says it. No [bitmap] for an app without a picture. */
internal class RootPicture(val bitmap: Bitmap?, val how: Int)

/** What the screen asks of root. Every call waits, and null means that nothing answered. */
internal interface RecentsRoot {
    /** A root process runs already, so an answer comes at once or not at all. */
    val ready: Boolean
    /** The persistent root helper is live (holds the binder token for StatusBar disable flags). */
    val helperReady: Boolean get() = ready
    fun list(): List<OpenTask>?
    fun picture(id: Int): RootPicture?
    fun act(op: Int, id: Int, display: Int = -1): RootAnswer?
    fun overview(): Overview?
    fun dismissOverview(): Boolean = false
    fun endSwipe(): Boolean = false
    fun androidsShows(): Boolean = false
    /** Whether the swipe that goes on may end in Android's own recent apps. False when the helper couldn't do it. */
    fun holdOverview(hold: Boolean): Boolean = false
    /** Another one after the helper started anew, as what it was asked to watch went with the one before. */
    val helper: Any? get() = if (helperReady) this else null
    fun setGestureMonitor(enabled: Boolean, callback: IBinder?): Boolean = false
    fun getWallpaperDim(): Float? = null
    fun setWallpaperDim(amount: Float): Boolean = false
    fun homeShowsWallpaper(homePkg: String): Boolean? = null
    /** See [RecentTasks.bare]. */
    fun bare(display: Int): Boolean? = null
    /** See [RecentTasks.runsOn]. */
    fun runsOn(app: String): List<Int>? = null
    /** [op] is [RecentTasks.END_GAME] or [RecentTasks.FORCE_STOP]. */
    fun stopGame(op: Int, app: String, processes: List<Int>): Boolean? = null
}

internal class WorkerRecentsRoot(private val worker: PanelWorkerClient) : RecentsRoot {
    override val ready: Boolean get() = worker.recentTasksReady
    override val helperReady: Boolean get() = worker.helperReady

    override fun list(): List<OpenTask>? = worker.recentTasks(RecentTasks.LIST) { reply ->
        val size = reply.readInt()
        if (size < 0) null
        else List(size) {
            OpenTask(reply.readInt(), reply.readString().orEmpty(), reply.readInt(), reply.readInt() != 0, reply.readInt() != 0)
        }
    }

    override fun picture(id: Int): RootPicture? = worker.recentTasks(RecentTasks.PICTURE, id) { reply ->
        val space = reply.readInt()
        val bitmap = reply.readTypedObject(HardwareBuffer.CREATOR)?.use { buffer ->
            val named = ColorSpace.Named.entries.getOrElse(space) { ColorSpace.Named.SRGB }
            Bitmap.wrapHardwareBuffer(buffer, ColorSpace.get(named))
        }
        RootPicture(bitmap, reply.readInt())
    }

    override fun overview(): Overview? = worker.recentTasks(RecentTasks.OVERVIEW) { reply ->
        val showing = reply.readInt()
        val under = reply.readInt()
        val touch = reply.readInt()
        val x = reply.readInt()
        val y = reply.readInt()
        if (showing < 0) null
        else Overview(showing > 0, under, when (touch) { 1 -> Finger.Down(x, y); 0 -> Finger.Up; else -> Finger.Unknown })
    }

    override fun act(op: Int, id: Int, display: Int): RootAnswer? =
        // A helper from before the last number leaves it out, which reads as 0.
        worker.recentTasks(op, id, display) { reply -> RootAnswer(reply.readInt(), reply.readInt(), reply.readInt(), reply.readInt() - 1) }

    override fun bare(display: Int): Boolean? = worker.recentTasks(RecentTasks.BARE, display = display) { reply ->
        when (reply.readInt()) { 1 -> true; 0 -> false; else -> null }
    }

    override fun dismissOverview(): Boolean =
        worker.recentTasks(RecentTasks.DISMISS_OVERVIEW) { reply -> reply.readInt() > 0 } == true

    override fun endSwipe(): Boolean =
        worker.recentTasks(RecentTasks.END_SWIPE) { reply -> reply.readInt() > 0 } == true

    override fun androidsShows(): Boolean =
        worker.recentTasks(RecentTasks.ANDROIDS_SHOWS) { reply -> reply.readInt() > 0 } == true

    override fun holdOverview(hold: Boolean): Boolean =
        worker.recentTasks(RecentTasks.HOLD_OVERVIEW, if (hold) 1 else 0, helperOnly = true) { reply -> reply.readInt() > 0 } == true

    override val helper: Any? get() = worker.helper

    override fun setGestureMonitor(enabled: Boolean, callback: IBinder?): Boolean =
        worker.recentTasks(
            RecentTasks.SET_GESTURE_MONITOR,
            if (enabled) 1 else 0,
            helperOnly = true,
            extra = if (enabled) ({ data -> data.writeStrongBinder(callback) }) else null,
        ) { reply -> reply.readInt() > 0 } == true

    override fun getWallpaperDim(): Float? =
        worker.recentTasks(RecentTasks.GET_WALLPAPER_DIM) { reply -> reply.readInt().takeIf { it >= 0 }?.div(1000f) }

    override fun setWallpaperDim(amount: Float): Boolean =
        worker.recentTasks(RecentTasks.SET_WALLPAPER_DIM, (amount.coerceIn(0f, 1f) * 1000f).toInt()) { reply -> reply.readInt() > 0 } == true

    override fun homeShowsWallpaper(homePkg: String): Boolean? =
        worker.recentTasks(RecentTasks.HOME_SHOWS_WALLPAPER, extra = { data -> data.writeString(homePkg) }) { reply ->
            when (reply.readInt()) { 1 -> true; 0 -> false; else -> null }
        }

    override fun runsOn(app: String): List<Int>? =
        worker.recentTasks(RecentTasks.RUNS_ON, extra = { data -> data.writeString(app) }) { reply -> reply.createIntArray()?.toList() }

    override fun stopGame(op: Int, app: String, processes: List<Int>): Boolean? =
        worker.recentTasks(op, extra = { data -> data.writeString(app); data.writeIntArray(processes.toIntArray()) }) { reply -> reply.readInt() > 0 }
}

/**
 * One thread for calls that may never come back. The caller waits no longer than it says, and the thread is left behind. It
 * doesn't exist before the first call and ends with [end].
 */
internal class Lane(name: String) {
    private val thread = ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
        Thread(task, name).apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

    suspend fun <T : Any> ask(withinMs: Long, call: () -> T?): T? = withTimeoutOrNull(withinMs) {
        suspendCancellableCoroutine { waiting: CancellableContinuation<T?> ->
            runCatching {
                thread.execute { if (waiting.isActive) waiting.resume(runCatching(call).getOrNull()) }
            }.onFailure { waiting.resume(null) }
        }
    }

    fun end() { thread.shutdown() }
}
