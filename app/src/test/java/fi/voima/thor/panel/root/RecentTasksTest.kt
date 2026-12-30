package fi.voima.thor.panel.root

import android.os.Parcel
import android.os.Process
import fi.voima.thor.core.Thor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RecentTasksTest {
    private val top = Thor.TOP_DISPLAY
    private val bottom = Thor.BOTTOM_DISPLAY

    /** Android with two screens. The home screen shows on one where no app does. */
    private inner class Phone(vararg open: OpenTask) : TaskSystem {
        var open = open.toList()
        var focus = top
        var keepOut = setOf("home", "keyboard")
        var refuseMoves = false
        val calls = mutableListOf<String>()

        private fun inFront(id: Int, display: Int) {
            val task = open.first { it.id == id }.copy(display = display, running = true, visible = true)
            open = listOf(task) + (open.filter { it.id != id }).map { if (it.display == display) it.copy(visible = false) else it }
            focus = display
        }

        override fun tasks() = open
        override fun homesAndKeyboards() = keepOut
        override fun picture(id: Int, visible: Boolean): TaskPicture? = null.also { calls += "picture $id $visible" }
        override fun moveTo(id: Int, display: Int) {
            calls += "move $id $display"
            if (refuseMoves) error("not attached")
            inFront(id, display)
        }
        override fun start(id: Int, display: Int) {
            calls += "start $id $display"
            open = open.map { if (it.display == top) it.copy(visible = false) else it }
            inFront(id, display)
        }
        override fun toFront(id: Int) { calls += "front $id"; inFront(id, open.first { it.id == id }.display) }
        override fun remove(id: Int): Boolean { calls += "remove $id"; open = open.filter { it.id != id }; return true }
        override fun focusedDisplay() = focus
        var inOrder = emptyList<TopTask>()
        var touch: Finger = Finger.Up
        override fun onTop() = inOrder
        override fun finger() = touch
    }

    private fun app(id: Int, display: Int = top, visible: Boolean = false, name: String = "app$id") =
        OpenTask(id, name, display, running = display >= 0, visible = visible)

    @Test fun theAppInFrontIsPhotographedOnceAndBeforeItIsAskedFor() {
        val phone = Phone(app(1, visible = true), app(2))
        val tasks = RecentTasks(phone)
        tasks.pictureSoon()
        val end = System.nanoTime() + 5_000_000_000
        while (phone.calls.isEmpty() && System.nanoTime() < end) Thread.sleep(5)
        assertEquals(listOf("picture 1 true"), phone.calls.toList())
        tasks.picture(2)
        assertEquals("another app's picture isn't it", "picture 2 false", phone.calls.last())
    }

    @Test fun homeKeyboardAndPanelAreNeverListedOrTouched() {
        val own = listOf("home", "keyboard", "com.android.systemui", Thor.STOCK_ASSISTANT)
        val phone = Phone(app(1), *own.mapIndexed { i, name -> app(10 + i, name = name) }.toTypedArray(), app(2, bottom))
        val tasks = RecentTasks(phone)
        assertEquals(listOf(1, 2), tasks.list()!!.map { it.id })
        for (i in own.indices) {
            assertEquals(RecentTasks.FAILED, tasks.close(10 + i))
            assertEquals(RecentTasks.FAILED, tasks.move(10 + i, bottom))
            assertEquals(RecentTasks.FAILED, tasks.open(10 + i))
            assertNull(tasks.picture(10 + i))
        }
        assertEquals(emptyList<String>(), phone.calls)
    }

    @Test fun anAppWithAKeyboardIsListedWhenItOpensByItself() {
        val out = RecentTasks.leftOut(homes = setOf("home"), keyboards = setOf("keyboard", "launcher.with.keyboard"), launchable = setOf("home", "launcher.with.keyboard", "game"))
        assertEquals(setOf("home", "keyboard"), out)
        assertEquals("without a home app nothing is known", emptySet<String>(), RecentTasks.leftOut(emptySet(), setOf("keyboard"), setOf("game")))
    }

    /** It is a keyboard as well. Closing it takes the app itself: Android can end the process, and the panel is in it. */
    @Test fun voimathorIsAnAppThatRootNeverCloses() {
        val phone = Phone(app(1), app(2, visible = true, name = "fi.voima.thor")).apply { keepOut = setOf("home", "fi.voima.thor") }
        val tasks = RecentTasks(phone)
        assertEquals(listOf(1, 2), tasks.list()!!.map { it.id })
        assertEquals(RecentTasks.FAILED, tasks.close(2))
        assertEquals(emptyList<String>(), phone.calls)
        assertEquals(RecentTasks.NEEDS_HOME, tasks.move(2, bottom))
    }

    @Test fun withoutAKnownHomeAppNothingIsListedOrClosed() {
        val phone = Phone(app(1)).apply { keepOut = emptySet() }
        assertNull(RecentTasks(phone).list())
        assertEquals(RecentTasks.FAILED, RecentTasks(phone).close(1))
        assertEquals(emptyList<String>(), phone.calls)
    }

    @Test fun onlyTheTwoScreensAndTasksInTheListAreAccepted() {
        val phone = Phone(app(1, visible = true), app(2, display = 7))
        val tasks = RecentTasks(phone)
        assertEquals(RecentTasks.FAILED, tasks.move(1, 7))
        assertEquals(RecentTasks.FAILED, tasks.move(1, -1))
        assertEquals(RecentTasks.FAILED, tasks.close(2))
        assertEquals(RecentTasks.FAILED, tasks.close(99))
        assertEquals(emptyList<String>(), phone.calls)
    }

    /** Otherwise the bottom screen has the buttons after X and the screen above can't be used any more. */
    @Test fun aMoveDownGivesTheButtonsBackToTheTop() {
        val phone = Phone(app(1, visible = true), app(2))
        assertEquals(RecentTasks.DONE, RecentTasks(phone).move(2, bottom))
        assertEquals(listOf("move 2 $bottom", "start 1 $top"), phone.calls)
        assertEquals(top, phone.focus)
    }

    @Test fun movingTheOnlyAppDownLeavesTheHomeScreenToTakeTheButtons() {
        val phone = Phone(app(1, visible = true))
        assertEquals(RecentTasks.NEEDS_HOME, RecentTasks(phone).move(1, bottom))
        assertEquals(bottom, phone.open.single().display)
    }

    /** An app that moved can take the buttons a while later, with the home screen over the game by then. */
    @Test fun askingForTheButtonsBringsTheAppThatWasInFrontBack() {
        val phone = Phone(app(1), app(2, bottom, visible = true)).apply { focus = bottom }
        assertEquals(RecentTasks.DONE, RecentTasks(phone).focusTop(1))
        assertEquals(listOf("start 1 $top"), phone.calls)
        assertEquals(top, phone.focus)
    }

    @Test fun aMoveToWhereItIsMovesNothing() {
        val phone = Phone(app(1, visible = true))
        assertEquals(RecentTasks.DONE, RecentTasks(phone).move(1, top))
        assertEquals(emptyList<String>(), phone.calls)
    }

    /** Android can't move an app that doesn't run. Starting it there puts the home screen over the game, which has to come back. */
    @Test fun anAppThatDoesNotRunIsStartedOnTheOtherScreen() {
        val phone = Phone(app(1, visible = true), app(2, display = -1))
        assertEquals(RecentTasks.DONE, RecentTasks(phone).move(2, bottom))
        assertEquals(listOf("start 2 $bottom", "start 1 $top"), phone.calls)
        assertEquals(1, RecentTasks(phone).topTask())
    }

    @Test fun aMoveAndroidRefusesIsStartedThereInstead() {
        val phone = Phone(app(1, visible = true), app(2, bottom, visible = true)).apply { refuseMoves = true; focus = bottom }
        assertEquals(RecentTasks.DONE, RecentTasks(phone).move(2, top))
        assertEquals(top, phone.open.first { it.id == 2 }.display)
    }

    @Test fun openingABottomAppLeavesTheTopScreenAlone() {
        val phone = Phone(app(1, visible = true), app(2, bottom))
        assertEquals(RecentTasks.DONE, RecentTasks(phone).open(2))
        assertEquals(listOf("front 2"), phone.calls)
        assertTrue(phone.open.first { it.id == 1 }.visible)
    }

    @Test fun openingStartsATopAppAndOneThatDoesNotRun() {
        val phone = Phone(app(1, visible = true), app(2), app(3, display = -1))
        RecentTasks(phone).open(2)
        RecentTasks(phone).open(3)
        assertEquals(listOf("start 2 $top", "start 3 $top"), phone.calls)
    }

    @Test fun onlyAnAppInSightGetsANewPicture() {
        val phone = Phone(app(1, visible = true), app(2))
        RecentTasks(phone).picture(1)
        RecentTasks(phone).picture(2)
        assertEquals(listOf("picture 1 true", "picture 2 false"), phone.calls)
    }

    private fun ask(relay: HelperWindowRelay, op: Int, id: Int = -1, display: Int = -1): Parcel? {
        val data = Parcel.obtain().apply { writeInterfaceToken(WorkerProtocol.DESCRIPTOR); writeInt(op); writeInt(id); writeInt(display) }
        val reply = Parcel.obtain()
        if (!relay.transact(WorkerProtocol.TX_RECENT_TASKS, data, reply, 0)) return null
        reply.setDataPosition(0)
        reply.readException()
        return reply
    }

    @Test fun theHelperAnswersTheAppAndNobodyElse() {
        val phone = Phone(app(1, visible = true), app(2, bottom))
        assertNull(ask(HelperWindowRelay(Process.myUid() + 1, recentTasks = RecentTasks(phone)), RecentTasks.CLOSE, 1))
        assertEquals(emptyList<String>(), phone.calls)
        val own = HelperWindowRelay(Process.myUid(), recentTasks = RecentTasks(phone))
        assertEquals(2, ask(own, RecentTasks.LIST)!!.readInt())
        val closed = ask(own, RecentTasks.CLOSE, 2)!!
        assertEquals(RecentTasks.DONE, closed.readInt())
        assertEquals("the app in front on top", 1, closed.readInt())
        assertEquals("the screen with the buttons", top, closed.readInt())
        assertEquals(RecentTasks.FAILED, ask(own, 99)!!.readInt())
    }

    @Test fun theHelperTellsWhatAndroidsRecentsIsOver() {
        val phone = Phone()
        val relay = HelperWindowRelay(Process.myUid(), recentTasks = RecentTasks(phone))
        fun answer() = ask(relay, RecentTasks.OVERVIEW)!!.let { r -> List(5) { r.readInt() } }
        // During the swipe it shows behind the app.
        phone.inOrder = listOf(TopTask(5, Kind.APP, true), TopTask(9, Kind.RECENTS, true), TopTask(1, Kind.HOME, false))
        phone.touch = Finger.Down(1070, 905)
        assertEquals(listOf(1, 5, 1, 1070, 905), answer())
        phone.inOrder = listOf(TopTask(9, Kind.RECENTS, true), TopTask(1, Kind.HOME, false), TopTask(5, Kind.APP, false))
        phone.touch = Finger.Unknown
        assertEquals(listOf(1, RecentTasks.HOME, -1, 0, 0), answer())
        phone.inOrder = listOf(TopTask(5, Kind.APP, true), TopTask(9, Kind.RECENTS, false))
        phone.touch = Finger.Up
        assertEquals(listOf(0, 5, 0, 0, 0), answer())
    }

    @Test fun nothingLeavesTheHelperAsAnException() {
        val broken = object : TaskSystem by Phone() {
            override fun tasks(): List<OpenTask> = throw IllegalStateException("Android is gone")
            override fun homesAndKeyboards(): Set<String> = throw NoSuchMethodException("queryIntentActivities")
            override fun onTop(): List<TopTask> = throw NoSuchMethodException("getAllRootTaskInfosOnDisplay")
        }
        val relay = HelperWindowRelay(Process.myUid(), recentTasks = RecentTasks(broken))
        assertEquals(-1, ask(relay, RecentTasks.LIST)!!.readInt())
        assertEquals(RecentTasks.FAILED, ask(relay, RecentTasks.CLOSE, 1)!!.readInt())
        assertEquals(-1, ask(relay, RecentTasks.PICTURE, 1)!!.readInt())
        assertEquals(-1, ask(relay, RecentTasks.OVERVIEW)!!.readInt())
        assertFalse(relay.transact(WorkerProtocol.TX_RECENT_TASKS, Parcel.obtain().apply { writeInt(7) }, Parcel.obtain(), 0))
    }

    /** Read on a Thor: after a swipe up the app stays the front task under Android's open menu, and home doesn't. */
    @Test fun androidsMenuIsToldFromGoingHome() {
        val phone = Phone()
        val tasks = RecentTasks(phone)
        fun order(vararg kinds: Pair<Kind, Boolean>) { phone.inOrder = kinds.mapIndexed { i, (kind, visible) -> TopTask(i, kind, visible) } }
        order(Kind.APP to true, Kind.RECENTS to true, Kind.HOME to false)
        assertTrue(tasks.androidsShows())
        assertFalse(tasks.homeInFront())
        order(Kind.HOME to true, Kind.APP to false, Kind.RECENTS to true)
        assertFalse(tasks.androidsShows())
        assertTrue(tasks.homeInFront())
        order(Kind.APP to true, Kind.RECENTS to false, Kind.HOME to false)
        assertFalse(tasks.androidsShows())
    }
}
