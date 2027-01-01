package fi.voima.thor.panel.root

import android.content.pm.ApplicationInfo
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
        override fun isFirmwares(app: String) = app == "firmware"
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
        /** What each screen has, the front first, before and after an app is closed. */
        var before = mapOf<Int, List<TopTask>>()
        var after = mapOf<Int, List<TopTask>>()
        override fun on(display: Int) = (if (calls.any { it.startsWith("remove") }) after else before).getValue(display)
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

    /** Such an app would otherwise fill the bottom screen while the row shows nothing but Home. */
    @Test fun anAppThatStaysOutOfRecentsIsListedWhileItIsInFront() {
        fun hidden(id: Int, display: Int, visible: Boolean, name: String = "app$id") = app(id, display, visible, name).copy(hides = true)
        val phone = Phone(
            hidden(1, bottom, visible = true), hidden(2, top, visible = true), hidden(3, bottom, visible = false), hidden(4, top, visible = false),
            hidden(5, -1, visible = false), hidden(6, bottom, visible = true, name = "firmware"), hidden(7, bottom, visible = true, name = "home"),
            app(8, bottom, name = "firmware"),
        )
        val tasks = RecentTasks(phone)
        assertEquals(listOf(1, 2, 8), tasks.list()!!.map { it.id })
        assertEquals(RecentTasks.FAILED, tasks.close(6))
        assertEquals(emptyList<String>(), phone.calls)
        assertEquals(RecentTasks.DONE, tasks.open(1))
        assertEquals(RecentTasks.DONE, tasks.move(1, top))
        assertEquals(RecentTasks.NEEDS_HOME, tasks.move(1, bottom))
        tasks.close(1)
        assertEquals(listOf("front 1", "move 1 $top", "move 1 $bottom", "remove 1"), phone.calls)
    }

    @Test fun onlyTheFirmwaresOwnPartsAreFirmware() {
        fun info(system: Boolean) = ApplicationInfo().apply { uid = 10_123; flags = if (system) ApplicationInfo.FLAG_SYSTEM else 0 }
        val players = info(system = false)
        val systems = info(system = true)
        assertFalse(RecentTasks.firmwares("com.droiddeck.launcher", players, icon = true))
        assertFalse("a player's app without an icon", RecentTasks.firmwares("no.icon", players, icon = false))
        assertFalse("a system app that opens by itself", RecentTasks.firmwares("com.android.chrome", systems, icon = true))
        assertTrue(RecentTasks.firmwares("com.android.permissioncontroller", systems, icon = false))
        assertTrue(RecentTasks.firmwares("com.odin.settings", systems, icon = true))
        assertFalse("Android doesn't tell", RecentTasks.firmwares("com.droiddeck.launcher", null, icon = true))
    }

    @Test fun anAppWithAKeyboardIsListedWhenItOpensByItself() {
        val out = RecentTasks.leftOut(
            homes = setOf("home"), keyboards = setOf("keyboard", "app.with.keyboard"),
            launchable = setOf("home", "app.with.keyboard", "game"), inUse = "home", system = emptySet(),
        )
        assertEquals(setOf("home", "keyboard"), out)
        assertEquals(
            "without a home app nothing is known", emptySet<String>(),
            RecentTasks.leftOut(emptySet(), setOf("keyboard"), setOf("game"), inUse = null, system = emptySet()),
        )
    }

    @Test fun anAppWithAHomeScreenThatIsNotInUseIsListed() {
        val thors = setOf("com.android.launcher3", "com.odin.home")
        val homes = thors + setOf("rip.moth.cocoonshell", "com.droiddeck", "no.icon")
        fun out(inUse: String?) =
            RecentTasks.leftOut(homes, keyboards = setOf("com.droiddeck"), launchable = homes - "no.icon", inUse = inUse, system = thors)
        assertEquals(homes - "com.droiddeck", out("rip.moth.cocoonshell"))
        assertEquals("the Thor's own stay out when another is in use", homes, out("com.droiddeck"))
        assertEquals("nobody knows which one is in use", homes, out(null))
    }

    /** The types of `WindowConfiguration`. */
    @Test fun anAppOpenedAsTheAssistantIsAnAppToo() {
        for ((type, name) in listOf(0 to "unknown", 2 to "home", 3 to "recents", 5 to "dream")) assertFalse(name, RecentTasks.isApp(type))
        assertTrue("normal", RecentTasks.isApp(1))
        assertTrue("assistant", RecentTasks.isApp(4))
    }

    /** What else it brings along, or how it was opened, must not matter. */
    @Test fun anAppWithAnIconInFrontHasACardOnEitherScreen() {
        val apps = listOf("game", "with.keyboard", "with.home", "with.both")
        val thors = setOf("com.android.launcher3", "com.odin.home")
        val homes = thors + setOf("rip.moth.cocoonshell", "with.home", "with.both")
        val out = RecentTasks.leftOut(
            homes, keyboards = setOf("keyboard", "with.keyboard", "with.both"), launchable = homes + apps,
            inUse = "rip.moth.cocoonshell", system = thors,
        )
        for (screen in listOf(top, bottom)) for (hides in listOf(false, true)) {
            fun cards(names: Collection<String>) = names.filter { name ->
                val phone = Phone(app(1, screen, visible = true, name = name).copy(hides = hides)).apply { keepOut = out }
                RecentTasks(phone).list()!!.isNotEmpty()
            }
            val case = "screen $screen, hides $hides"
            assertEquals(case, apps, cards(apps))
            assertEquals(case, emptyList<String>(), cards(thors + listOf("rip.moth.cocoonshell", "keyboard", Thor.STOCK_ASSISTANT)))
        }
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

    private val appInFront = TopTask(1, Kind.APP, true)
    private val androidsRecents = TopTask(9, Kind.RECENTS, true)
    private val home = TopTask(5, Kind.HOME, true)

    /** The screen that closing app 1 on [screen] left bare, or -1, as the app hears it. */
    private fun emptied(before: List<TopTask>?, after: List<TopTask>?, screen: Int = top, change: Phone.() -> Unit = {}): Int {
        val phone = Phone(app(1, screen, visible = true)).apply {
            this.before = before?.let { mapOf(screen to it) }.orEmpty()
            this.after = after?.let { mapOf(screen to it) }.orEmpty()
            change()
        }
        val answer = ask(HelperWindowRelay(Process.myUid(), recentTasks = RecentTasks(phone)), RecentTasks.CLOSE, 1)!!
        repeat(3) { answer.readInt() }
        return answer.readInt() - 1
    }

    /** From a Thor's log: Android had thrown the top screen's home away, as the same home app covered it on the bottom one. */
    @Test fun closingTheLastAppWithoutAHomeUnderItLeavesTheScreenBare() {
        assertEquals("Android's recents", top, emptied(listOf(appInFront), listOf(androidsRecents)))
        assertEquals("before it shows", top, emptied(listOf(appInFront), listOf(androidsRecents.copy(visible = false))))
        assertEquals("nothing", top, emptied(listOf(appInFront), emptyList()))
        assertEquals("a home without a window", top, emptied(listOf(appInFront), listOf(home.copy(visible = false, empty = true))))
        assertEquals("the closed app still goes", top, emptied(listOf(appInFront), listOf(appInFront, androidsRecents)))
        assertEquals("the bottom screen", bottom, emptied(listOf(appInFront), emptyList(), bottom))
    }

    @Test fun aScreenWithSomethingInFrontIsNotBare() {
        assertEquals("home", -1, emptied(listOf(appInFront, home), listOf(home)))
        assertEquals("home that comes", -1, emptied(listOf(appInFront), listOf(home.copy(visible = false), androidsRecents)))
        assertEquals("an app that opens", -1, emptied(listOf(appInFront), listOf(TopTask(3, Kind.APP, false), androidsRecents)))
        assertEquals("another app", -1, emptied(listOf(appInFront), listOf(TopTask(3, Kind.APP, true))))
    }

    @Test fun androidsRecentsThatThePlayerHadOpenIsLeftAlone() {
        assertEquals(-1, emptied(listOf(androidsRecents, appInFront), listOf(androidsRecents)))
    }

    @Test fun aFailedCloseOrOneThatCannotBeReadLeavesNothingBare() {
        assertEquals("before", -1, emptied(null, listOf(androidsRecents)))
        assertEquals("after", -1, emptied(listOf(appInFront), null))
        assertEquals("not running", -1, emptied(emptyList(), emptyList(), screen = -1))
        assertEquals("failed", -1, emptied(listOf(appInFront), listOf(androidsRecents)) { keepOut = emptySet() })
    }

    @Test fun aLookAtAScreenThatHasSettled() {
        val phone = Phone()
        val relay = HelperWindowRelay(Process.myUid(), recentTasks = RecentTasks(phone))
        fun look(vararg tasks: TopTask): Int {
            phone.before = mapOf(top to tasks.toList())
            return ask(relay, RecentTasks.BARE, display = top)!!.readInt()
        }
        assertEquals(1, look())
        assertEquals(1, look(androidsRecents))
        assertEquals("behind it a hidden home that is not in front", 1, look(androidsRecents, home.copy(visible = false)))
        assertEquals("an app opens", 0, look(TopTask(3, Kind.APP, false), androidsRecents))
        assertEquals("home comes", 0, look(home.copy(visible = false), androidsRecents))
        assertEquals("the screen is off", 0, look(androidsRecents.copy(visible = false)))
        assertEquals("unreadable", -1, ask(relay, RecentTasks.BARE, display = bottom)!!.readInt())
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
