package fi.voima.thor.panel.root

import android.app.ActivityManager.RunningAppProcessInfo
import android.content.pm.ApplicationInfo
import android.os.Parcel
import android.os.Process
import fi.voima.thor.core.Thor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Root's side of a game that runs on after its card was closed. The app's side is in `ClosedGamesTest`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ClosedGameTest {
    private fun process(pid: Int, vararg packages: String, uid: Int = UID, importance: Int = RunningAppProcessInfo.IMPORTANCE_CACHED) =
        RunningAppProcessInfo(packages.first(), pid, arrayOf(*packages)).also { it.uid = uid; it.importance = importance }

    private val own = process(1, RecentTasks.OWN, uid = 10_001)

    /** The game as it was seen on a Thor: no task, no service, cached, at 260 % of a core and with its sound on. */
    private inner class Android : TaskSystem {
        var tasks = listOf(OpenTask(1, "other", Thor.TOP_DISPLAY, running = true, visible = true))
        var info: ApplicationInfo? = ApplicationInfo().also { it.uid = UID; it.category = ApplicationInfo.CATEGORY_GAME }
        var processes = listOf(process(7, GAME), own)
        var foregroundService = false
        var sharesUid = false
        var playing = true
        var percent = 260
        var onTasks: () -> Unit = {}
        var onRemains: () -> Unit = {}
        var onCpu: () -> Unit = {}
        val calls = mutableListOf<String>()

        override fun tasks(): List<OpenTask> { onTasks(); return tasks }
        override fun remains(app: String): Remains {
            onRemains()
            return Remains(info, processes, foregroundService, setOf("home", "keyboard"), sharesUid, playing)
        }
        override fun cpuMs(pid: Int): Long { onCpu(); return System.nanoTime() / 1_000_000 * percent / 100 }
        override fun endBackground(app: String) { calls += "end $app" }
        override fun forceStop(app: String) { calls += "force-stop $app" }

        override fun homesAndKeyboards() = setOf("home", "keyboard")
        override fun isFirmwares(app: String) = false
        override fun picture(id: Int, visible: Boolean): TaskPicture? = null
        override fun moveTo(id: Int, display: Int) = Unit
        override fun start(id: Int, display: Int) = Unit
        override fun toFront(id: Int) = Unit
        override fun remove(id: Int) = true
        override fun focusedDisplay() = Thor.TOP_DISPLAY
        override fun onTop() = emptyList<TopTask>()
        override fun finger() = Finger.Up
    }

    private val android = Android()
    private val root = RecentTasks(android)
    private val seen = listOf(7)

    /** None of the three requests does anything. */
    private fun leftAlone(why: String, app: String = GAME) {
        assertEquals(why, emptyList<Int>(), root.runsOn(app))
        assertEquals(why, false, root.endGame(app, seen))
        assertEquals(why, false, root.forceStop(app, seen))
        assertEquals(why, emptyList<String>(), android.calls)
    }

    @Test fun aGameThatRunsOnIsStopped() {
        assertEquals(seen, root.runsOn(GAME))
        assertEquals(true, root.endGame(GAME, seen))
        assertEquals(true, root.forceStop(GAME, seen))
        assertEquals(listOf("end $GAME", "force-stop $GAME"), android.calls)
    }

    @Test fun soundOrWorkIsEnough() {
        android.percent = 0
        assertEquals("sound", seen, root.runsOn(GAME))
        android.percent = 260
        android.playing = false
        assertEquals("work", seen, root.runsOn(GAME))
    }

    @Test fun aQuietGameStaysForAFasterStart() {
        android.playing = false
        android.percent = 5
        assertEquals(emptyList<Int>(), root.runsOn(GAME))
    }

    @Test fun aGameThatWasOpenedAgainStays() {
        // In sight, behind another app, and in the list only.
        for (display in listOf(Thor.TOP_DISPLAY, Thor.BOTTOM_DISPLAY, -1)) for (visible in listOf(true, false)) {
            android.tasks = listOf(OpenTask(2, GAME, display, running = display >= 0, visible = visible))
            leftAlone("display $display, visible $visible")
        }
        android.tasks = listOf(OpenTask(2, GAME, Thor.TOP_DISPLAY, running = true, visible = false, hides = true))
        leftAlone("one that stays out of recent apps")
    }

    @Test fun aGameThatOpensBetweenTheStepsStays() {
        assertEquals(seen, root.runsOn(GAME))
        assertEquals(true, root.endGame(GAME, seen))
        android.tasks = listOf(OpenTask(2, GAME, Thor.TOP_DISPLAY, running = true, visible = true))
        assertEquals(false, root.forceStop(GAME, seen))
        assertEquals(listOf("end $GAME"), android.calls)
    }

    @Test fun aGameWithAForegroundServiceStays() {
        android.foregroundService = true
        leftAlone("foreground service")
    }

    /** Music, calls and downloads hold on to their process, also of an app in the player's games. */
    @Test fun whatAndroidStillUsesStays() {
        for (importance in listOf(
            RunningAppProcessInfo.IMPORTANCE_FOREGROUND, RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE,
            RunningAppProcessInfo.IMPORTANCE_VISIBLE, RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE,
            RunningAppProcessInfo.IMPORTANCE_SERVICE, RunningAppProcessInfo.IMPORTANCE_CANT_SAVE_STATE, 0,
        )) {
            android.processes = listOf(process(7, GAME), process(8, GAME, importance = importance), own)
            leftAlone("importance $importance")
        }
    }

    @Test fun musicVideoAndMessengersStay() {
        for (category in listOf(
            ApplicationInfo.CATEGORY_AUDIO, ApplicationInfo.CATEGORY_VIDEO, ApplicationInfo.CATEGORY_SOCIAL,
            ApplicationInfo.CATEGORY_PRODUCTIVITY, ApplicationInfo.CATEGORY_MAPS,
        )) {
            android.info!!.category = category
            leftAlone("category $category")
        }
        android.info!!.category = ApplicationInfo.CATEGORY_UNDEFINED
        assertEquals("most emulators don't say", seen, root.runsOn(GAME))
    }

    /** Under one uid and with nothing else against it, so that only its name spares it. */
    @Test fun voimathorItselfStays() {
        android.processes = listOf(process(7, RecentTasks.OWN))
        leftAlone("Voimathor", RecentTasks.OWN)
    }

    @Test fun launchersKeyboardsAndSystemAppsStay() {
        for (app in listOf("home", "keyboard", "com.android.systemui", Thor.STOCK_ASSISTANT)) {
            android.processes = listOf(process(7, app), own)
            leftAlone(app, app)
        }
        android.processes = listOf(process(7, GAME), own)
        android.info!!.flags = ApplicationInfo.FLAG_SYSTEM
        leftAlone("system app")
        android.info = null
        leftAlone("an app Android doesn't know")
    }

    @Test fun anotherAppIsNeverBlamedOrStopped() {
        android.sharesUid = true
        leftAlone("the sound could be the other app's")
        android.sharesUid = false
        android.processes = listOf(process(7, GAME, "other"), own)
        leftAlone("a process with another app in it")
        android.processes = listOf(process(7, GAME, uid = 1_000_000 + UID), own)
        leftAlone("another profile's copy")
    }

    @Test fun allProcessesOfTheGameCountAndNoOther() {
        android.playing = false
        android.percent = 30
        android.processes = listOf(process(7, GAME), process(9, "other", uid = 10_300), own)
        assertEquals("30 % without the other app", emptyList<Int>(), root.runsOn(GAME))
        android.processes += process(8, GAME)
        assertEquals("60 % together", listOf(7, 8), root.runsOn(GAME))
    }

    @Test fun aGameThatIsGoneOrStartedAnewIsNotStopped() {
        android.processes = listOf(own)
        leftAlone("gone by itself")
        for (now in listOf(listOf(process(70, GAME), own), listOf(process(7, GAME), process(70, GAME), own))) {
            android.processes = now
            assertEquals(false, root.endGame(GAME, seen))
            assertEquals(false, root.forceStop(GAME, seen))
        }
        assertEquals(emptyList<String>(), android.calls)
    }

    private fun ask(op: Int, app: String, pids: List<Int>? = null): Parcel {
        val data = Parcel.obtain().apply {
            writeInt(op)
            writeInt(-1)
            writeInt(-1)
            writeString(app)
            pids?.let { writeIntArray(it.toIntArray()) }
            setDataPosition(0)
        }
        return Parcel.obtain().also { root.serve(data, it); it.setDataPosition(0); it.readException() }
    }

    private fun askRunsOn() = ask(RecentTasks.RUNS_ON, GAME).createIntArray()!!.toList()

    @Test fun theRequestsAndTheirAnswers() {
        assertEquals(seen, askRunsOn())
        assertEquals(0, ask(RecentTasks.END_GAME, GAME, listOf(3)).readInt())
        assertEquals(emptyList<String>(), android.calls)
        assertEquals(1, ask(RecentTasks.END_GAME, GAME, seen).readInt())
        assertEquals(1, ask(RecentTasks.FORCE_STOP, GAME, seen).readInt())
        assertEquals(listOf("end $GAME", "force-stop $GAME"), android.calls)
    }

    @Test fun whatCannotBeReadIsLeftAlone() {
        fun nothing(why: String) {
            assertEquals(why, emptyList<Int>(), askRunsOn())
            assertEquals(why, 0, ask(RecentTasks.END_GAME, GAME, seen).readInt())
            assertEquals(why, 0, ask(RecentTasks.FORCE_STOP, GAME, seen).readInt())
            assertEquals(why, emptyList<String>(), android.calls)
        }
        android.processes = listOf(process(7, GAME))
        nothing("a list of processes without Voimathor isn't whole")
        android.processes += own
        android.onTasks = { error("Android is gone") }
        nothing("tasks")
        android.onTasks = {}
        android.onRemains = { throw NoSuchMethodException("getServices") }
        nothing("services")
        android.onRemains = {}
        android.onCpu = { error("no such process") }
        assertEquals("processor time", emptyList<Int>(), askRunsOn())
    }

    @Test fun cpuTimeOfAProcess() {
        val stat = "7 (a) b (c) S 1 7 0 0 -1 4194560 100 0 0 0 1234 66 9 9 20 0 30 0 5000 1 2"
        assertEquals("1234 and 66 ticks of 10 ms", 13_000L, cpuMs(stat))
        for (odd in listOf("", "7 (a) S 1 7", stat.replace("1234", "x"))) {
            assertThrows(odd, RuntimeException::class.java) { cpuMs(odd) }
        }
    }

    /** The helper finds these by name, and only on a Thor would a wrong one show. */
    @Test fun android13HasTheHiddenCalls() {
        val int = Int::class.javaPrimitiveType!!
        val activity = Class.forName("android.app.IActivityManager")
        activity.getMethod("getRunningAppProcesses")
        activity.getMethod("getServices", int, int)
        activity.getMethod("killBackgroundProcesses", String::class.java, int)
        activity.getMethod("forceStopPackage", String::class.java, int)
        val packages = Class.forName("android.content.pm.IPackageManager")
        packages.getMethod("getApplicationInfo", String::class.java, Long::class.javaPrimitiveType, int)
        assertEquals(Array<String>::class.java, packages.getMethod("getPackagesForUid", int).returnType)
    }

    private companion object {
        const val GAME = "chat.buku.skate3"
        const val UID = Process.FIRST_APPLICATION_UID + 100
    }
}
