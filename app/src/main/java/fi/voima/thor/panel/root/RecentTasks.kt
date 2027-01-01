package fi.voima.thor.panel.root

import android.app.ActivityOptions
import android.content.Intent
import android.content.pm.ResolveInfo
import android.graphics.ColorSpace
import android.hardware.HardwareBuffer
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import android.util.Log
import android.view.inputmethod.InputMethod
import fi.voima.thor.core.Thor
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** An open app as Android lists it. [display] is -1 for one that is in the list but doesn't run. */
internal data class OpenTask(
    val id: Int,
    val app: String,
    val display: Int,
    val running: Boolean,
    /** Some of it shows on [display]: with two screens, the app in front there. */
    val visible: Boolean,
)

/** What an app last looked like. [colorSpace] is the id of a [ColorSpace.Named], or -1. [how] is one of [RecentTasks]' `PICTURE_` values. */
internal class TaskPicture(val buffer: HardwareBuffer?, val colorSpace: Int, val how: Int)

/** What Android has on the top screen. */
internal enum class Kind { APP, HOME, RECENTS }

/** [visible] also while Android's recents only shows behind the app that a swipe is taking away. */
internal data class TopTask(val id: Int, val kind: Kind, val visible: Boolean)

/** Android's own recents on the top screen. [under]: the app it is over, or [RecentTasks.HOME] for the home screen. */
internal data class Overview(val showing: Boolean, val under: Int, val finger: Finger)

/** Android's side of the recent apps screen. Any call may throw. */
internal interface TaskSystem {
    /** The player's own apps on both screens, the one used last first. */
    fun tasks(): List<OpenTask>
    /** Home apps, and keyboards that are nothing else: see [RecentTasks.leftOut]. */
    fun homesAndKeyboards(): Set<String>
    /** Null for an app that has no picture. Without a buffer for one that forbids them. */
    fun picture(id: Int, visible: Boolean): TaskPicture?
    fun moveTo(id: Int, display: Int)
    /** Starts it as Android's own recent apps does. This also brings the home screen in front of the app on the top screen. */
    fun start(id: Int, display: Int)
    /** As [start], for the player: without a movement of Android's own, and it returns once the app is there to be seen. */
    fun open(id: Int, display: Int) = start(id, display)
    fun toFront(id: Int)
    fun remove(id: Int): Boolean
    /** The screen the buttons go to. */
    fun focusedDisplay(): Int
    /** All on the top screen, the one in front first. */
    fun onTop(): List<TopTask>
    fun finger(): Finger
    /** Dismisses Android's recents task when it sits above Home on the top screen. */
    fun dismissOverview(): Boolean = false
    /** Ends the swipe that Android is showing and puts the app or the home screen back as it was. False when no swipe was going on. */
    fun endSwipe(): Boolean = false
    /** For the swipe that goes on: whether a pause may lead to Android's own recent apps. */
    fun holdOverview(hold: Boolean): Boolean = false
    /** Starts or stops watching for swipes up on the top screen, in the root helper. */
    fun setGestureMonitor(enabled: Boolean, callback: IBinder?): Boolean = false
    /** Reads Android's wallpaper dim amount (0..1), or null on failure. */
    fun getWallpaperDim(): Float? = null
    /** Quietly sets Android's wallpaper dim amount (0..1), ending Quickstep first if needed. */
    fun setWallpaperDim(amount: Float): Boolean = false
    /** True if [homePkg]'s Display-0 window has FLAG_SHOW_WALLPAPER, false if opaque, null if not found. */
    fun homeShowsWallpaper(homePkg: String): Boolean? = null
}

/**
 * The root side of the recent apps screen, for the root helper and for the worker. The app only names a task: every call reads
 * Android's list again and touches nothing that isn't in it. Keeps nothing but [soon], because the helper also drives the fan.
 */
internal class RecentTasks(private val system: TaskSystem) {
    /** Null when it can't tell which apps are home apps or keyboards. */
    fun list(): List<OpenTask>? {
        val spare = system.homesAndKeyboards().ifEmpty { return null } - OWN + NEVER
        return system.tasks().filter { it.app !in spare && it.display in SCREENS + NO_DISPLAY }.take(MAX)
    }

    fun picture(id: Int): TaskPicture? = find(id)?.let { task ->
        val soon = synchronized(this) { soon.also { soon = null } }
        soon?.takeIf { it.id == id }?.take() ?: system.picture(id, task.visible).also { soon?.drop() }
    }

    /** The picture of the app in front, taken before anyone asks for it. */
    private var soon: Soon? = null

    private inner class Soon(val id: Int) {
        private val task = FutureTask { system.picture(id, true) }
        fun begin() = Thread(task, "voima-picture").apply { isDaemon = true }.start()
        fun take(): TaskPicture? = runCatching { task.get(SOON_MS, TimeUnit.MILLISECONDS) }.getOrNull()
        fun drop() = Thread({ take()?.buffer?.close() }, "voima-picture-drop").apply { isDaemon = true }.start()
    }

    /**
     * A swipe up began over the app in front. Its picture takes Android longer than anything else ours needs, so it is taken while the app
     * still makes its window. A game may have moved on by the time ours shows, but by a few frames only.
     */
    fun pictureSoon() {
        val id = topTask()
        val next = if (id >= 0) Soon(id) else null
        synchronized(this) { soon.also { soon = next } }?.drop()
        next?.begin()
    }

    /** Nobody asked for it. A picture is 8 MB. */
    fun forgetPicture() { synchronized(this) { soon.also { soon = null } }?.drop() }

    fun open(id: Int): Int {
        val task = find(id) ?: return FAILED
        // Starting it would send the game on the top screen behind the home screen.
        if (task.running && task.display == Thor.BOTTOM_DISPLAY) system.toFront(id) else system.open(id, Thor.TOP_DISPLAY)
        return DONE
    }

    fun move(id: Int, display: Int): Int {
        if (display !in SCREENS) return FAILED
        val task = find(id) ?: return FAILED
        if (task.display == display) return focusTop()
        val before = topTask()
        if (!task.running || task.display !in SCREENS || runCatching { system.moveTo(id, display) }.isFailure) system.start(id, display)
        return focusTop(before)
    }

    fun close(id: Int): Int {
        val task = find(id) ?: return FAILED
        // Android would end the process with it when nothing holds on, and the panel and power live there. The app does it itself.
        if (task.app == OWN) return FAILED
        val before = topTask()
        if (!system.remove(id)) return FAILED
        return focusTop(before)
    }

    /** Gives the buttons back to the top screen. [before]: what was in front there, for when the home screen came over it. */
    fun focusTop(before: Int = -1): Int {
        if (system.focusedDisplay() != Thor.BOTTOM_DISPLAY) return DONE
        val top = topTask().takeIf { it >= 0 }
            ?: system.tasks().firstOrNull { it.id == before && it.running && it.display == Thor.TOP_DISPLAY }?.id
            ?: return NEEDS_HOME
        system.start(top, Thor.TOP_DISPLAY)
        return DONE
    }

    private fun find(id: Int): OpenTask? = list()?.firstOrNull { it.id == id }

    fun topTask(): Int = system.tasks().firstOrNull { it.visible && it.display == Thor.TOP_DISPLAY }?.id ?: -1

    fun homeInFront(): Boolean = system.onTop().firstOrNull { it.kind != Kind.RECENTS || it.visible }?.kind == Kind.HOME

    /** Android's recents shows with an app behind it. After a swipe up that goes on only when its menu opened: the app stays the front task. */
    fun androidsShows(): Boolean {
        val tasks = system.onTop()
        return tasks.any { it.kind == Kind.RECENTS && it.visible } && tasks.firstOrNull { it.kind != Kind.RECENTS }?.kind == Kind.APP
    }

    fun overview(): Overview {
        val tasks = system.onTop()
        val under = tasks.firstOrNull { it.kind != Kind.RECENTS }
        return Overview(tasks.any { it.kind == Kind.RECENTS && it.visible }, if (under?.kind == Kind.APP) under.id else HOME, system.finger())
    }

    /** Reads one request behind the interface token and always writes an answer. */
    fun serve(data: Parcel, reply: Parcel?) {
        val op = data.readInt()
        val id = data.readInt()
        val display = data.readInt()
        fun attempt(act: () -> Int) = runCatching(act).onFailure { Log.w(TAG, "request $op", it) }.getOrDefault(FAILED)
        when (op) {
            LIST -> {
                val apps = runCatching { list() }.onFailure { Log.w(TAG, "list", it) }.getOrNull()
                reply?.writeNoException()
                reply?.writeInt(apps?.size ?: -1)
                apps?.forEach {
                    reply?.writeInt(it.id)
                    reply?.writeString(it.app)
                    reply?.writeInt(it.display)
                    reply?.writeInt(if (it.running) 1 else 0)
                    reply?.writeInt(if (it.visible) 1 else 0)
                }
            }
            PICTURE -> {
                val picture = runCatching { picture(id) }.onFailure { Log.w(TAG, "picture", it) }.getOrNull()
                reply?.writeNoException()
                reply?.writeInt(picture?.colorSpace ?: -1)
                reply?.writeTypedObject(picture?.buffer, 0)
                reply?.writeInt(picture?.how ?: PICTURE_NONE)
                // The parcel holds its own reference, and the app needs no copy left here.
                picture?.buffer?.close()
            }
            OVERVIEW -> {
                val now = runCatching { overview() }.onFailure { Log.w(TAG, "overview", it) }.getOrNull()
                val at = now?.finger as? Finger.Down
                reply?.writeNoException()
                reply?.writeInt(when (now?.showing) { true -> 1; false -> 0; null -> -1 })
                reply?.writeInt(now?.under ?: HOME)
                reply?.writeInt(when (now?.finger) { is Finger.Down -> 1; Finger.Up -> 0; else -> -1 })
                reply?.writeInt(at?.x ?: 0)
                reply?.writeInt(at?.y ?: 0)
            }
            DISMISS_OVERVIEW -> {
                val ok = runCatching { system.dismissOverview() }.onFailure { Log.w(TAG, "dismiss overview", it) }.getOrDefault(false)
                reply?.writeNoException()
                reply?.writeInt(if (ok) 1 else 0)
            }
            END_SWIPE -> {
                val ok = runCatching { system.endSwipe() }.onFailure { Log.w(TAG, "end swipe", it) }.getOrDefault(false)
                reply?.writeNoException()
                reply?.writeInt(if (ok) 1 else 0)
            }
            HOLD_OVERVIEW -> {
                val ok = runCatching { system.holdOverview(id != 0) }.onFailure { Log.w(TAG, "hold overview", it) }.getOrDefault(false)
                reply?.writeNoException()
                reply?.writeInt(if (ok) 1 else 0)
            }
            ANDROIDS_SHOWS -> {
                val front = runCatching { androidsShows() }.getOrDefault(false)
                reply?.writeNoException()
                reply?.writeInt(if (front) 1 else 0)
            }
            SET_GESTURE_MONITOR -> {
                val cb = if (id != 0) data.readStrongBinder() else null
                val ok = runCatching { system.setGestureMonitor(id != 0, cb) }.onFailure { Log.w(TAG, "gesture monitor", it) }.getOrDefault(false)
                reply?.writeNoException()
                reply?.writeInt(if (ok) 1 else 0)
            }
            GET_WALLPAPER_DIM -> {
                val dim = runCatching { system.getWallpaperDim() }.onFailure { Log.w(TAG, "get wallpaper dim", it) }.getOrNull()
                reply?.writeNoException()
                reply?.writeInt(if (dim != null) (dim * 1000f).toInt() else -1)
            }
            SET_WALLPAPER_DIM -> {
                val ok = runCatching { system.setWallpaperDim((id / 1000f).coerceIn(0f, 1f)) }.onFailure { Log.w(TAG, "set wallpaper dim", it) }.getOrDefault(false)
                reply?.writeNoException()
                reply?.writeInt(if (ok) 1 else 0)
            }
            HOME_SHOWS_WALLPAPER -> {
                val pkg = data.readString().orEmpty()
                val res = runCatching { system.homeShowsWallpaper(pkg) }.onFailure { Log.w(TAG, "home shows wallpaper", it) }.getOrNull()
                reply?.writeNoException()
                reply?.writeInt(when (res) { true -> 1; false -> 0; null -> -1 })
            }
            else -> {
                val result = attempt {
                    when (op) {
                        OPEN -> open(id)
                        MOVE -> move(id, display)
                        CLOSE -> close(id)
                        FOCUS_TOP -> focusTop(id)
                        else -> FAILED
                    }
                }
                val top = runCatching { topTask() }.getOrDefault(-1)
                reply?.writeNoException()
                reply?.writeInt(result)
                reply?.writeInt(top)
                reply?.writeInt(runCatching { system.focusedDisplay() }.getOrDefault(-1))
            }
        }
    }

    companion object {
        private const val TAG = "VoimaRecentTasks"
        private const val MAX = 64
        private const val SOON_MS = 700L
        private const val NO_DISPLAY = -1
        private val SCREENS = setOf(Thor.TOP_DISPLAY, Thor.BOTTOM_DISPLAY)
        const val OWN = fi.voima.thor.BuildConfig.APPLICATION_ID
        private val NEVER = setOf(
            "android",
            "com.android.systemui",
            Thor.STOCK_ASSISTANT,
            "com.odin.gameassistant",
            "com.odin.mapping",
            Thor.profile.mappingPackage,
        )

        const val LIST = 1
        const val PICTURE = 2
        const val OPEN = 3
        const val MOVE = 4
        const val CLOSE = 5
        const val FOCUS_TOP = 6
        const val OVERVIEW = 7
        const val DISMISS_OVERVIEW = 8
        const val SET_GESTURE_MONITOR = 9
        const val END_SWIPE = 10
        const val ANDROIDS_SHOWS = 11
        const val HOLD_OVERVIEW = 12
        const val GET_WALLPAPER_DIM = 13
        const val SET_WALLPAPER_DIM = 14
        const val HOME_SHOWS_WALLPAPER = 15

        const val HOME = -2

        const val PICTURE_NONE = 0
        /** Taken for this request. */
        const val PICTURE_NEW = 1
        /** From when the player left the app. */
        const val PICTURE_STORED = 2
        const val PICTURE_FORBIDDEN = 3

        const val FAILED = -1
        const val DONE = 0
        /** Done, but the buttons still go to the bottom screen and only the home screen is left to give them to. */
        const val NEEDS_HOME = 1

        /**
         * Of the apps with a [homes] or [keyboards] entry, those that have no card. An app that brings a keyboard along and can be opened by
         * itself, such as Wayfinder, is an app like any other. Empty without [homes], when nothing can be told.
         */
        internal fun leftOut(homes: Set<String>, keyboards: Set<String>, launchable: Set<String>): Set<String> =
            if (homes.isEmpty()) emptySet() else homes + (keyboards - launchable)

        val android: RecentTasks by lazy { RecentTasks(AndroidTasks) }
    }
}

/** [TaskSystem] through Android's hidden interfaces, which a root process may call. */
private object AndroidTasks : TaskSystem {
    private const val RECENT_WITH_EXCLUDED = 1
    private const val RECENT_IGNORE_UNAVAILABLE = 2
    private const val ACTIVITY_TYPE_STANDARD = 1
    private const val ACTIVITY_TYPE_HOME = 2
    private const val ACTIVITY_TYPE_RECENTS = 3
    private const val WINDOWING_MODE_PINNED = 2
    private const val ANIM_CUSTOM = 1
    private const val MAX_TASKS = 64
    private const val SWIPE_STARTS_MS = 600L
    /** A game that starts from nothing shows its first picture later than this, and then its own black is what there is to see. */
    private const val DRAWN_MS = 900L
    private val int = Int::class.javaPrimitiveType!!
    private val bool = Boolean::class.javaPrimitiveType!!
    private val long = Long::class.javaPrimitiveType!!

    private fun service(name: String, type: String): Any {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, name) as IBinder?
            ?: error("$name is not running")
        return Class.forName("$type\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
    }

    private val atm get() = service("activity_task", "android.app.IActivityTaskManager")

    private fun items(slice: Any?): List<*> = slice!!.javaClass.getMethod("getList").invoke(slice) as List<*>

    override fun tasks(): List<OpenTask> {
        val service = atm
        val found = items(service.javaClass.getMethod("getRecentTasks", int, int, int).invoke(service, MAX_TASKS, RECENT_IGNORE_UNAVAILABLE or RECENT_WITH_EXCLUDED, 0))
        return found.mapNotNull { task ->
            val type = task!!.javaClass
            if (type.getMethod("getActivityType").invoke(task) as Int != ACTIVITY_TYPE_STANDARD) return@mapNotNull null
            val intent = type.getField("baseIntent").get(task) as Intent?
            val app = intent?.component?.packageName ?: intent?.`package` ?: return@mapNotNull null
            val visible = type.getField("isVisible").getBoolean(task)
            val display = type.getField("displayId").getInt(task)
            // Android's own shows an app that stays out of recents only while it is in front. Voimathor stays out of Android's, not of this one.
            val hides = intent!!.flags and Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS != 0
            if (hides && app != RecentTasks.OWN && !(visible && display == Thor.TOP_DISPLAY)) return@mapNotNull null
            OpenTask(
                // taskId is missing for an app that doesn't run.
                id = type.getField("persistentId").getInt(task),
                app = app,
                display = display,
                running = type.getField("isRunning").getBoolean(task),
                visible = visible,
            )
        }
    }

    override fun homesAndKeyboards(): Set<String> {
        val packages = service("package", "android.content.pm.IPackageManager")
        fun query(what: String, intent: Intent) =
            items(packages.javaClass.getMethod(what, Intent::class.java, String::class.java, long, int).invoke(packages, intent, null, 0L, 0))
                .map { it as ResolveInfo }
        val homes = listOf(Intent.CATEGORY_HOME, Intent.CATEGORY_SECONDARY_HOME).flatMap { category ->
            query("queryIntentActivities", Intent(Intent.ACTION_MAIN).addCategory(category))
                // Android's Settings has a stand-in home screen for while the Thor starts, below every real one.
                .filter { it.priority >= 0 }.map { it.activityInfo.packageName }
        }
        val keyboards = query("queryIntentServices", Intent(InputMethod.SERVICE_INTERFACE)).mapTo(mutableSetOf()) { it.serviceInfo.packageName }
        val launchable = query("queryIntentActivities", Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)).mapTo(mutableSetOf()) { it.activityInfo.packageName }
        return RecentTasks.leftOut(homes.toSet(), keyboards, launchable)
    }

    override fun picture(id: Int, visible: Boolean): TaskPicture? {
        val service = atm
        // The stored one shows when the player left the app, so an app in sight needs a new one.
        val fresh = if (visible) runCatching { service.javaClass.getMethod("takeTaskSnapshot", int).invoke(service, id) }
            .onFailure { Log.w("VoimaRecentTasks", "new picture", it) }.getOrNull() else null
        val shot = fresh ?: runCatching {
            service.javaClass.getMethod("getTaskSnapshot", int, bool, bool).invoke(service, id, false, false)
        }.recoverCatching {
            service.javaClass.getMethod("getTaskSnapshot", int, bool).invoke(service, id, false)
        }.getOrNull() ?: return null
        val type = shot.javaClass
        val buffer = type.getMethod("getHardwareBuffer").invoke(shot) as HardwareBuffer? ?: return null
        // For an app that forbids screenshots Android makes up a plain one.
        if (type.getMethod("isRealSnapshot").invoke(shot) != true) {
            buffer.close()
            return TaskPicture(null, -1, RecentTasks.PICTURE_FORBIDDEN)
        }
        val how = if (fresh != null) RecentTasks.PICTURE_NEW else RecentTasks.PICTURE_STORED
        return TaskPicture(buffer, (type.getMethod("getColorSpace").invoke(shot) as ColorSpace?)?.id ?: -1, how)
    }

    override fun moveTo(id: Int, display: Int) {
        val service = atm
        service.javaClass.getMethod("moveRootTaskToDisplay", int, int).invoke(service, id, display)
    }

    override fun start(id: Int, display: Int) {
        val service = atm
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(display).toBundle().apply {
            // Suppress Android's own launch zoom/fade so our card-to-fullscreen zoom doesn't double-animate (hitch).
            putInt("android:activity.animType", ANIM_CUSTOM)
            putString("android:activity.packageName", "android")
            putInt("android:activity.animEnterRes", 0)
            putInt("android:activity.animExitRes", 0)
        }
        service.javaClass.getMethod("startActivityFromRecents", int, Bundle::class.java).invoke(service, id, options)
    }

    override fun open(id: Int, display: Int) {
        val service = atm
        val there = CountDownLatch(1)
        // Android calls it as the change of apps starts, which is when the new one has drawn itself.
        val listener = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = true.also { there.countDown() }
        }
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(display).toBundle().apply {
            putString("android:activity.packageName", "android")
            putInt("android:activity.animType", ANIM_CUSTOM)
            putInt("android:activity.animEnterRes", 0)
            putInt("android:activity.animExitRes", 0)
            putBinder("android:activity.animStartListener", listener)
        }
        service.javaClass.getMethod("startActivityFromRecents", int, Bundle::class.java).invoke(service, id, options)
        there.await(DRAWN_MS, TimeUnit.MILLISECONDS)
    }

    override fun toFront(id: Int) {
        val service = atm
        val thread = Class.forName("android.app.IApplicationThread")
        service.javaClass.getMethod("moveTaskToFront", thread, String::class.java, int, int, Bundle::class.java)
            .invoke(service, null, "com.android.shell", id, 0, null)
    }

    override fun remove(id: Int): Boolean {
        val service = atm
        return service.javaClass.getMethod("removeTask", int).invoke(service, id) as Boolean
    }

    override fun focusedDisplay(): Int {
        val service = atm
        val task = service.javaClass.getMethod("getFocusedRootTaskInfo").invoke(service) ?: return -1
        return task.javaClass.getField("displayId").getInt(task)
    }

    override fun finger() = TopFinger.now()

    override fun dismissOverview(): Boolean {
        onTop().firstOrNull { it.kind == Kind.HOME }?.let { runCatching { toFront(it.id) } }
        if (onTop().none { it.kind == Kind.RECENTS && it.visible }) return true
        // Android 13 keeps type=recents visible above Home on startActivity(CATEGORY_HOME); KEYCODE_HOME dismisses it cleanly.
        return runCatching {
            val proc = ProcessBuilder("/system/bin/input", "-d", Thor.TOP_DISPLAY.toString(), "keyevent", "KEYCODE_HOME").start()
            proc.waitFor(1_500, java.util.concurrent.TimeUnit.MILLISECONDS)
            true
        }.getOrDefault(false)
    }

    override fun endSwipe(): Boolean {
        val service = atm
        val end = service.javaClass.getMethod("cancelRecentsAnimation", bool)
        fun shows() = onTop().any { it.kind == Kind.RECENTS && it.visible }
        // Android starts its swipe a moment after it takes the touch.
        val until = SystemClock.uptimeMillis() + SWIPE_STARTS_MS
        while (!shows()) {
            if (SystemClock.uptimeMillis() > until) return false
            Thread.sleep(6)
        }
        end.invoke(service, true)
        return !shows()
    }

    override fun holdOverview(hold: Boolean): Boolean =
        if (hold) OverviewSwitch.android.hold() else true.also { OverviewSwitch.android.release() }

    override fun setGestureMonitor(enabled: Boolean, callback: IBinder?): Boolean =
        GestureMonitor.set(enabled, callback)

    override fun getWallpaperDim(): Float? = WallpaperDimBridge.get()

    override fun setWallpaperDim(amount: Float): Boolean = WallpaperDimBridge.setQuiet(amount)

    override fun homeShowsWallpaper(homePkg: String): Boolean? = WallpaperDimBridge.homeShowsWallpaper(homePkg)

    override fun onTop(): List<TopTask> {
        val service = atm
        val found = service.javaClass.getMethod("getAllRootTaskInfosOnDisplay", int).invoke(service, Thor.TOP_DISPLAY) as List<*>
        return found.filterNotNull()
            // Picture in picture floats over whatever is in front.
            .filter { it.javaClass.getMethod("getWindowingMode").invoke(it) != WINDOWING_MODE_PINNED }
            .sortedByDescending { it.javaClass.getField("position").getInt(it) }
            .map { task ->
                val kind = when (task.javaClass.getMethod("getActivityType").invoke(task)) {
                    ACTIVITY_TYPE_HOME -> Kind.HOME
                    ACTIVITY_TYPE_RECENTS -> Kind.RECENTS
                    else -> Kind.APP
                }
                TopTask(task.javaClass.getField("taskId").getInt(task), kind, task.javaClass.getField("visible").getBoolean(task))
            }
    }
}
