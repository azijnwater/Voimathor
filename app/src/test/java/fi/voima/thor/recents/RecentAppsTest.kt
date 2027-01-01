package fi.voima.thor.recents

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.controls.FocusLock
import fi.voima.thor.panel.controls.FocusLockHold
import fi.voima.thor.panel.controls.FocusLockOutcome
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.overlay.PoisonedConfiguration
import fi.voima.thor.panel.overlay.boundsOf
import fi.voima.thor.panel.overlay.realSize
import fi.voima.thor.panel.overlay.setTopPanel
import fi.voima.thor.panel.overlay.windowTitled
import fi.voima.thor.panel.root.Finger
import fi.voima.thor.panel.root.OpenTask
import fi.voima.thor.panel.root.Overview
import fi.voima.thor.panel.root.RecentTasks
import fi.voima.thor.ui.components.FaceButtons
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.shadows.ShadowSettings
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The real window and the real threads, with a root process that is made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RecentAppsTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val asked = CopyOnWriteArrayList<String>()
    private val never = CountDownLatch(1)
    private var androids = 0
    private var panelClosed = 0

    private inner class Root : RecentsRoot {
        @Volatile var tasks: List<OpenTask>? = listOf(OpenTask(1, "game", Thor.TOP_DISPLAY, true, true), OpenTask(2, "music", Thor.BOTTOM_DISPLAY, true, true))
        @Volatile var result = RecentTasks.DONE
        @Volatile var hangs = false
        @Volatile var dead = false
        @Volatile var inFront = 1
        @Volatile var onList: () -> Unit = {}
        override val ready = true
        override fun list(): List<OpenTask>? { if (hangs) never.await(); onList(); return tasks }
        @Volatile var picture: Bitmap? = null
        @Volatile var slowMs = 0L
        @Volatile var pictureOf = 0
        override fun picture(id: Int): RootPicture {
            pictureOf = id
            return RootPicture(picture, if (picture == null) RecentTasks.PICTURE_NONE else RecentTasks.PICTURE_NEW)
        }
        @Volatile var overview: Overview? = Overview(true, 1, Finger.Up)
        override fun androidsShows(): Boolean = overview?.showing == true
        @Volatile var dismisses = 0
        override fun overview() = overview
        override fun dismissOverview(): Boolean {
            dismisses++
            overview = overview?.copy(showing = false)
            return true
        }
        @Volatile var swipes = 0
        /** Android's swipe still goes on, so it can end. */
        @Volatile var swiping = true
        override fun endSwipe(): Boolean { swipes++; return swiping }
        @Volatile var holds = false
        /** The helper is there and can keep Android's own away. */
        @Volatile var canHold = false
        val held = CopyOnWriteArrayList<Boolean>()
        override fun holdOverview(hold: Boolean): Boolean { held += hold; holds = hold && canHold; return canHold }
        @Volatile var helpers = 1
        @Volatile var refusals = 0
        val watched = CopyOnWriteArrayList<Int>()
        @Volatile var heard: android.os.IBinder? = null
        override val helper: Any? get() = helpers
        /** How long the helper takes to start or stop watching. */
        @Volatile var watchTakesMs = 0L
        @Volatile var watchesNow = false
        /** One request after the other, as in the helper. */
        @Synchronized override fun setGestureMonitor(enabled: Boolean, callback: android.os.IBinder?): Boolean {
            if (watchTakesMs > 0) Thread.sleep(watchTakesMs)
            if (enabled && refusals > 0) { refusals--; return false }
            watchesNow = enabled
            if (!enabled) return true
            watched += helpers
            heard = callback
            return true
        }
        @Volatile var opens: CountDownLatch? = null
        override fun act(op: Int, id: Int, display: Int): RootAnswer? {
            if (op == RecentTasks.OPEN) opens?.await(3, TimeUnit.SECONDS)
            if (hangs) never.await()
            if (slowMs > 0) Thread.sleep(slowMs)
            asked += "$op $id $display"
            return if (dead) null else RootAnswer(result, inFront, emptied = if (op == RecentTasks.CLOSE && id == lastOne) emptied else -1)
        }
        /** The screen that closing [lastOne] leaves bare. */
        @Volatile var emptied = -1
        @Volatile var lastOne = 1
        @Volatile var bare: Boolean? = true
        val looks = CopyOnWriteArrayList<Int>()
        @Volatile var afterLook: () -> Unit = {}
        override fun bare(display: Int): Boolean? { looks += display; return bare.also { afterLook() } }
    }

    private class FakeFocusLock : RecentsFocusLock {
        var current = FocusLock(ThorSystemControls.FOCUS_LOCK_AUTO, 0)
        var playerChangedTo: FocusLock? = null
        val holds = mutableListOf<FocusLockHold>()
        val releases = mutableListOf<FocusLockOutcome>()

        /** The write to the setting hangs until this opens. */
        @Volatile var gate: CountDownLatch? = null
        @Volatile var asking = false

        override fun acquire(): FocusLockHold {
            asking = true
            gate?.await(5, TimeUnit.SECONDS)
            val before = current
            val overridden = before.mode == ThorSystemControls.FOCUS_LOCK_BOTTOM
            val during = if (overridden) FocusLock(ThorSystemControls.FOCUS_LOCK_TOP, 1) else before
            current = during
            return FocusLockHold(before, during, overridden).also { holds += it }
        }

        override fun release(hold: FocusLockHold): FocusLockOutcome {
            val changed = playerChangedTo
            if (changed != null) {
                current = changed
                playerChangedTo = null
                return FocusLockOutcome(changed, "player changed it").also { releases += it }
            }
            val target = hold.before
            val reason = if (hold.overridden) "restored" else "unchanged"
            current = target
            return FocusLockOutcome(target, reason).also { releases += it }
        }
    }

    private val root = Root()
    private val focusLock = FakeFocusLock()
    private var stayOnSwap = emptySet<String>()
    private var swapCalls = 0
    private var swapResult = 1
    private val recents = RecentApps(
        app, root, onBottomApp = { panelClosed++ }, say = { said += it }, bottomScreenOn = { bottomOn },
        buttonsStayBelow = { lockedBelow }, homeApp = { picked[it] }, focusLock = focusLock, swapStayApps = { stayOnSwap },
        swapScreens = {
            swapCalls++
            if (swapResult == 1) {
                root.tasks = root.tasks?.map {
                    if (it.visible && it.app !in stayOnSwap && (it.display == Thor.TOP_DISPLAY || it.display == Thor.BOTTOM_DISPLAY)) {
                        it.copy(display = if (it.display == Thor.TOP_DISPLAY) Thor.BOTTOM_DISPLAY else Thor.TOP_DISPLAY)
                    } else {
                        it
                    }
                }
            }
            swapResult
        },
        onClosed = { closed += it },
        buttons = { FaceButtons() },
    )
    private val closed = CopyOnWriteArrayList<String>()
    private val said = mutableListOf<String>()
    private var bottomOn = true
    private var lockedBelow = false
    private val picked = mutableMapOf<Int, String>()

    @Before fun allow() = ShadowSettings.setCanDrawOverlays(true)

    @After fun clear() {
        never.countDown()
        recents.dismiss()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun window(): View? = windowTitled("Voimathor recent apps")

    /** Lets the main thread and the threads behind it work until [done]. */
    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!done()) {
            assertTrue("never: $what", System.nanoTime() < end)
            frame()
        }
    }

    /**
     * Android's clock here is made up, and root's threads are real. So the clock goes no faster than they do: ahead of them, on
     * a busy computer, the time limit on root's answer passes before root had a turn, and the screen closes.
     */
    private fun frame() {
        shadowOf(Looper.getMainLooper()).idleFor(FRAME_MS, TimeUnit.MILLISECONDS)
        Thread.sleep(FRAME_MS)
    }

    private fun open() {
        recents.toggle { androids++ }
        until("the window opens") { window() != null }
        until("the buttons come up") { asked.isNotEmpty() }
        windowFocus(true)
        asked.clear()
    }

    /** As Android says it to a window. */
    private fun windowFocus(has: Boolean) {
        val observer = window()!!.viewTreeObserver
        observer.javaClass.getDeclaredMethod("dispatchOnWindowFocusChange", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(observer, has)
    }

    private fun pause(ms: Long) = repeat((ms / FRAME_MS).toInt() + 1) { frame() }

    private fun press(key: Int) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) window()!!.dispatchKeyEvent(KeyEvent(action, key))
    }

    @Test fun theButtonsReachRootAndMoveCloses() {
        open()
        press(KeyEvent.KEYCODE_BUTTON_X)
        until("the move") { asked.contains("${RecentTasks.MOVE} 1 ${Thor.BOTTOM_DISPLAY}") }
        until("it closes after move") { window() == null }
        assertEquals(0, androids)
    }

    @Test fun anAppOnTheBottomScreenOpensUnderAClosedPanel() {
        open()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_BUTTON_A)
        until("the app opens") { asked.contains("${RecentTasks.OPEN} 2 -1") }
        assertEquals(1, panelClosed)
        until("it is gone") { window() == null }
    }

    /** All that was asked is still done when the player leaves at once. */
    @Test fun closeAllIsCarriedOutAfterLeaving() {
        open()
        window()!!.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_Y))
        shadowOf(Looper.getMainLooper()).idleFor(700, TimeUnit.MILLISECONDS)
        recents.dismiss()
        until("both are closed") { asked.containsAll(listOf("${RecentTasks.CLOSE} 1 -1", "${RecentTasks.CLOSE} 2 -1")) }
    }

    @Test fun onlyWhatRootClosedCountsAsClosed() {
        fun closeAll(answer: Int) {
            root.result = answer
            open()
            window()!!.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_Y))
            shadowOf(Looper.getMainLooper()).idleFor(700, TimeUnit.MILLISECONDS)
            recents.dismiss()
            until("both are asked for") { asked.count { it.startsWith("${RecentTasks.CLOSE} ") } == 2 }
            pause(200)
        }
        closeAll(RecentTasks.FAILED)
        assertEquals("refused", emptyList<String>(), closed)
        closeAll(RecentTasks.DONE)
        assertEquals(setOf("game", "music"), closed.toSet())
    }

    private val phone get() = shadowOf(app as android.app.Application)

    /** The screens home was opened on, in order. */
    private fun homes(): List<Int> = generateSequence { phone.nextStartedActivityForResult }
        .filter { it.intent.hasCategory(Intent.CATEGORY_HOME) || it.intent.hasCategory(Intent.CATEGORY_SECONDARY_HOME) }
        .map { screenOf(it.options) }.toList()

    /** What `ActivityOptions.setLaunchDisplayId` wrote; reading it back is hidden. */
    private fun screenOf(options: android.os.Bundle?): Int = options!!.getInt("android.activity.launchDisplayId", -1)

    @Test fun homeOpensOnAScreenThatACloseLeftBare() {
        root.emptied = Thor.TOP_DISPLAY
        open()
        press(KeyEvent.KEYCODE_BUTTON_Y)
        until("Android's recents is put away") { root.dismisses == 1 }
        pause(600)
        assertEquals("one look, on that screen only", listOf(Thor.TOP_DISPLAY), root.looks)
        assertEquals(listOf(Thor.TOP_DISPLAY), homes())
    }

    /** Without the row, whose animation runs the clock ahead. */
    @Test fun aBareScreenIsLookedAtOnceItHasSettled() {
        recents.homeIfBare(Thor.TOP_DISPLAY)
        shadowOf(Looper.getMainLooper()).idleFor(240, TimeUnit.MILLISECONDS)
        Thread.sleep(100)
        assertEquals("Android may still bring something", emptyList<Int>(), root.looks)
        until("the look") { root.looks.size == 1 }
        until("home") { homes() == listOf(Thor.TOP_DISPLAY) }
    }

    @Test fun closeAllThatLeavesItBareOpensHomeOnce() {
        root.emptied = Thor.TOP_DISPLAY
        root.lastOne = 2
        open()
        window()!!.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_Y))
        shadowOf(Looper.getMainLooper()).idleFor(700, TimeUnit.MILLISECONDS)
        until("Android's recents is put away") { root.dismisses == 1 }
        pause(600)
        assertEquals(listOf(Thor.TOP_DISPLAY), root.looks)
        assertEquals(listOf(Thor.TOP_DISPLAY), homes())
    }

    /** The home app that is on the bottom screen too opens on the top one, and stays where it is below. */
    @Test fun theHomeAppPickedForBothScreensOpensOnTheBareOne() {
        val name = ComponentName("launcher", "launcher.Home")
        shadowOf(app.packageManager).run {
            installPackage(android.content.pm.PackageInfo().apply {
                packageName = "launcher"
                applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = "launcher" }
            })
            addActivityIfNotPresent(name)
            addIntentFilterForActivity(name, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER); addCategory(Intent.CATEGORY_DEFAULT) })
        }
        picked[Thor.TOP_DISPLAY] = "launcher"
        picked[Thor.BOTTOM_DISPLAY] = "launcher"
        recents.homeIfBare(Thor.TOP_DISPLAY)
        until("Android's recents is put away") { root.dismisses == 1 }
        val start = phone.nextStartedActivityForResult
        assertEquals("launcher", start.intent.component?.packageName ?: start.intent.`package`)
        assertEquals(Thor.TOP_DISPLAY, screenOf(start.options))
        assertEquals(emptyList<Int>(), homes())
    }

    @Test fun homeOnTheBottomScreenLeavesTheTopOneItsButtons() {
        recents.homeIfBare(Thor.BOTTOM_DISPLAY)
        until("the buttons go back") { asked.contains("${RecentTasks.FOCUS_TOP} -1 -1") }
        assertEquals(listOf(Thor.BOTTOM_DISPLAY), homes())
        assertEquals("the top screen's recents is not touched", 0, root.dismisses)
        root.looks.clear()
        bottomOn = false
        recents.homeIfBare(Thor.BOTTOM_DISPLAY)
        pause(600)
        assertEquals("a screen that is off", emptyList<Int>(), homes())
    }

    /** Something came to the front meanwhile, or root can't tell. */
    @Test fun homeStaysAwayFromAScreenThatIsNotBareAnyMore() {
        for (now in listOf(false, null)) {
            root.looks.clear()
            root.bare = now
            recents.homeIfBare(Thor.TOP_DISPLAY)
            until("the look") { root.looks.isNotEmpty() }
            pause(300)
            assertEquals("$now", emptyList<Int>(), homes())
            assertEquals("$now", 0, root.dismisses)
        }
    }

    @Test fun aCloseThatLeavesSomethingInFrontIsNotLookedAt() {
        open()
        press(KeyEvent.KEYCODE_BUTTON_Y)
        until("it is closed") { closed.isNotEmpty() }
        pause(600)
        assertEquals(emptyList<Int>(), root.looks)
        assertEquals(emptyList<Int>(), homes())
    }

    /** It is not closed by root, so what was there before is asked first. */
    @Test fun voimathorsOwnWindowCanLeaveTheScreenBareToo() {
        fun closeOwn(bareBefore: Boolean?) {
            root.tasks = listOf(OpenTask(7, app.packageName, Thor.TOP_DISPLAY, true, true))
            root.bare = bareBefore
            root.afterLook = { root.bare = true }
            open()
            root.looks.clear()
            press(KeyEvent.KEYCODE_BUTTON_Y)
            until("the buttons come back") { asked.contains("${RecentTasks.FOCUS_TOP} -1 -1") }
            pause(700)
        }
        for (before in listOf(true, null)) {
            closeOwn(bareBefore = before)
            assertEquals("$before before", 0, root.dismisses)
        }
        closeOwn(bareBefore = false)
        assertEquals(1, root.dismisses)
        assertEquals(listOf(Thor.TOP_DISPLAY, Thor.TOP_DISPLAY), root.looks)
    }

    @Test fun aCloseWithoutAnAnswerDoesNotCount() {
        open()
        root.dead = true
        press(KeyEvent.KEYCODE_BUTTON_Y)
        until("it is asked for") { asked.contains("${RecentTasks.CLOSE} 1 -1") }
        pause(200)
        assertEquals(emptyList<String>(), closed)
    }

    @Test fun oneClosedCardCountsAndAMovedOneDoesNot() {
        open()
        press(KeyEvent.KEYCODE_BUTTON_Y)
        until("it is closed") { closed.isNotEmpty() }
        press(KeyEvent.KEYCODE_BUTTON_X)
        until("the move") { asked.any { it.startsWith("${RecentTasks.MOVE} ") } }
        pause(100)
        assertEquals(listOf("game"), closed)
    }

    @Test fun withoutAnAnswerAndroidsOwnOpens() {
        root.tasks = null
        recents.toggle { androids++ }
        until("Android's own") { androids == 1 }
        assertEquals(null, window())
    }

    @Test fun aRootThatHangsGivesWayToAndroidsOwn() {
        root.hangs = true
        recents.toggle { androids++ }
        until("Android's own") { androids == 1 }
        assertEquals(null, window())
    }

    @Test fun withoutTheOverlayPermissionAndroidsOwnOpensAtOnce() {
        ShadowSettings.setCanDrawOverlays(false)
        recents.toggle { androids++ }
        assertEquals(1, androids)
    }

    @Test fun aRootThatHangsLaterLetsThePlayerOut() {
        open()
        root.hangs = true
        press(KeyEvent.KEYCODE_BUTTON_X)
        // Still alive while root is not.
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        until("it lets go") { window() == null }
    }

    @Test fun aRootThatIsGoneLetsThePlayerOut() {
        open()
        root.dead = true
        press(KeyEvent.KEYCODE_BUTTON_Y)
        until("it lets go") { window() == null }
    }

    @Test fun homeAndTheScreenGoingOffCloseIt() {
        open()
        app.sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS).putExtra("reason", "homekey"))
        until("home") { window() == null }
        open()
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        until("screen off") { window() == null }
        open()
        recents.dismiss()
        until("the picked Home app") { window() == null }
    }

    @Test fun theShortcutAgainClosesIt() {
        open()
        recents.toggle { androids++ }
        until("it is gone") { window() == null }
        assertEquals(0, androids)
    }

    @Test fun buttonsThatWentToTheOtherScreenAreAskedBack() {
        open()
        windowFocus(false)
        pause(500)
        until("it asks") { asked.contains("${RecentTasks.FOCUS_TOP} 1 -1") }
        windowFocus(true)
        pause(5_000)
        assertTrue("it stays", window() != null)
        assertTrue(RecentsLog.text().contains("has the buttons, after"))
    }

    @Test fun withoutTheButtonsItClosesByItself() {
        lockedBelow = true
        open()
        windowFocus(false)
        until("it lets go") { window() == null }
        assertEquals(2, asked.count { it.startsWith("${RecentTasks.FOCUS_TOP} ") })
        assertEquals("it says why", 1, said.size)
    }

    @Test fun aPlayerWhoTouchesItNeedsNoButtons() {
        open()
        pause(500)
        windowFocus(false)
        val now = android.os.SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_CANCEL)) {
            window()!!.dispatchTouchEvent(android.view.MotionEvent.obtain(now, now, action, 5f, 5f, 0))
        }
        pause(5_000)
        assertTrue("also a touch that Android took away leaves it open", window() != null)
    }

    @Test fun bGetsOutBeforeAnythingShows() {
        recents.toggle { androids++ }
        // No frame is drawn in between: the main thread stops at the window.
        while (window() == null) { shadowOf(Looper.getMainLooper()).runOneTask(); Thread.sleep(1) }
        window()!!.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_B))
        until("it is gone") { window() == null }
        assertEquals(0, androids)
    }

    @Test fun theHomeCardOpensThePlayersHomeAndClosesNothing() {
        open()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        press(KeyEvent.KEYCODE_BUTTON_X)
        press(KeyEvent.KEYCODE_BUTTON_A)
        val phone = shadowOf(app as android.app.Application)
        until("home") { phone.nextStartedActivity?.hasCategory(Intent.CATEGORY_HOME) == true }
        until("it is gone") { window() == null }
        assertTrue("$asked", asked.isEmpty())
    }

    private fun installLauncher() {
        val launcher = ComponentName("launcher", "launcher.Home")
        shadowOf(app.packageManager).run {
            addActivityIfNotPresent(launcher)
            addIntentFilterForActivity(launcher, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_HOME) })
        }
    }

    /** Root doesn't know the picks. "music" has no home screen, so it is an app like any other. */
    @Test fun aLauncherPickedAsHomeIsNoAppInTheRow() {
        installLauncher()
        root.tasks = root.tasks!! + OpenTask(3, "launcher", Thor.TOP_DISPLAY, true, false)
        fun closedByCloseAll(): Set<String> {
            open()
            window()!!.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_Y))
            shadowOf(Looper.getMainLooper()).idleFor(700, TimeUnit.MILLISECONDS)
            recents.dismiss()
            until("the last one is closed") { asked.contains("${RecentTasks.CLOSE} 2 -1") }
            pause(500)
            return asked.filter { it.startsWith("${RecentTasks.CLOSE} ") }.toSet()
        }
        fun close(vararg ids: Int) = ids.map { "${RecentTasks.CLOSE} $it -1" }.toSet()
        assertEquals(close(1, 2, 3), closedByCloseAll())
        picked[Thor.TOP_DISPLAY] = "launcher"
        picked[Thor.BOTTOM_DISPLAY] = "music"
        assertEquals(close(1, 2), closedByCloseAll())
    }

    /** For the stick lights' screen area. "game" has no home screen, so it stays an app like any other. */
    @Test fun theLastTopPictureIsNotThatOfALauncherPickedAsHome() {
        installLauncher()
        root.tasks = listOf(OpenTask(3, "launcher", Thor.TOP_DISPLAY, true, true)) + root.tasks!!
        recents.lastTopPicture()
        assertEquals(3, root.pictureOf)
        picked[Thor.TOP_DISPLAY] = "launcher"
        picked[Thor.BOTTOM_DISPLAY] = "game"
        recents.lastTopPicture()
        assertEquals(1, root.pictureOf)
    }

    /** Root is never asked to: that can end the process, with the panel in it. */
    @Test fun voimathorClosesItsOwnWindow() {
        root.tasks = listOf(OpenTask(7, app.packageName, Thor.TOP_DISPLAY, true, true), OpenTask(1, "game", Thor.TOP_DISPLAY, true, false))
        open()
        press(KeyEvent.KEYCODE_BUTTON_Y)
        until("it is closed") { RecentsLog.text().contains("Voimathor's window closed") }
        until("the buttons come back") { asked.contains("${RecentTasks.FOCUS_TOP} -1 -1") }
        assertTrue("$asked", asked.none { it.startsWith("${RecentTasks.CLOSE} ") })
    }

    /** The move would otherwise bring the game back over the home screen. */
    @Test fun homeRightAfterAMoveStillEndsAtHome() {
        open()
        root.slowMs = 200
        press(KeyEvent.KEYCODE_BUTTON_X)
        recents.dismiss()
        until("the move") { asked.contains("${RecentTasks.MOVE} 1 ${Thor.BOTTOM_DISPLAY}") }
        val phone = shadowOf(app as android.app.Application)
        until("home") { phone.nextStartedActivity?.hasCategory(Intent.CATEGORY_HOME) == true }
        assertEquals(null, window())
    }

    @Test fun nothingMovesToAScreenThatIsOff() {
        bottomOn = false
        open()
        press(KeyEvent.KEYCODE_BUTTON_X)
        pause(300)
        assertTrue(asked.isEmpty())
        assertEquals(1, said.size)
        // An app that is down there comes up instead.
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_BUTTON_A)
        until("it comes up") { asked.contains("${RecentTasks.MOVE} 2 ${Thor.TOP_DISPLAY}") }
    }

    @Test fun aBlackPictureGivesWayToTheIconAndTheReportSaysSo() {
        root.picture = Bitmap.createBitmap(192, 108, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.BLACK) }
        open()
        until("both are looked at") { RecentsLog.text().contains("picture of app 2") }
        assertTrue(RecentsLog.text(), RecentsLog.text().contains("picture of app 1: new 192x108, black"))
        assertTrue("no app is named", "game" !in RecentsLog.text() && "music" !in RecentsLog.text())
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun onlyAnEmptyPictureIsBlank() {
        fun picture(color: Int, lit: Int = 0) = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888).apply {
            eraseColor(color)
            if (lit > 0) android.graphics.Canvas(this).drawRect(0f, 0f, lit.toFloat(), lit.toFloat(), android.graphics.Paint().apply { this.color = android.graphics.Color.WHITE })
        }
        assertTrue(Blur.blank(picture(android.graphics.Color.BLACK)))
        assertTrue(Blur.blank(picture(android.graphics.Color.TRANSPARENT)))
        assertTrue("a dark game with something in it", !Blur.blank(picture(android.graphics.Color.BLACK, lit = 40)))
        assertTrue("a dark blue one", !Blur.blank(picture(0xFF101830.toInt())))
    }

    @Test fun cropKeepsMatchingPicturesUncroppedForBothScreens() {
        assertEquals(android.graphics.Rect(0, 0, 1920, 1080), Blur.crop(1920, 1080, 16f / 9f))
        assertEquals(android.graphics.Rect(0, 0, 1240, 1080), Blur.crop(1240, 1080, 1240f / 1080f))
        // Moving a 16:9 picture into a bottom-screen card center-crops horizontally.
        val movedDown = Blur.crop(1920, 1080, 1240f / 1080f)
        assertEquals(1080, movedDown.height())
        assertEquals(1240, movedDown.width())
        assertEquals(340, movedDown.left)
    }

    @Test fun nothingIsLeftOfItWhenItIsClosed() {
        val before = shadowOf(app as android.app.Application).registeredReceivers.size
        open()
        press(KeyEvent.KEYCODE_BUTTON_B)
        until("it is gone") { window() == null }
        until("no threads") { Thread.getAllStackTraces().keys.none { it.name.startsWith("recents") } }
        assertEquals(before, shadowOf(app).registeredReceivers.size)
    }

    private var replaces = true
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main)
    private var gestures = false
    private val androidsRecents = AndroidsRecents(scope, root, { replaces }, gestures = { gestures }, recents)

    /** What Android and the panel's service do when its Recents button is pressed. */
    private fun androidsOpens() {
        app.sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS).putExtra("reason", "recentapps"))
        shadowOf(Looper.getMainLooper()).idle()
        androidsRecents.swipeStarted()
    }

    /** Ours covers Android's, and only then the game comes back in front of it. */
    @Test fun oursComesInThePlaceOfAndroids() {
        androidsOpens()
        until("the window opens") { window() != null }
        windowFocus(true)
        until("Android's is put away") { asked.contains("${RecentTasks.OPEN} 1 -1") }
        pause(500)
        assertTrue("it stays", window() != null)
        assertEquals(listOf("${RecentTasks.OPEN} 1 -1"), asked.toList())
        press(KeyEvent.KEYCODE_BUTTON_B)
        until("it is gone") { window() == null }
    }

    @Test fun overHomeItIsHomeThatComesBack() {
        root.overview = Overview(true, RecentTasks.HOME, Finger.Up)
        androidsOpens()
        until("the window opens") { window() != null }
        val phone = shadowOf(app as android.app.Application)
        until("home") { phone.nextStartedActivity?.hasCategory(Intent.CATEGORY_HOME) == true }
        until("overview dismissed") { root.dismisses > 0 }
        assertTrue("$asked", asked.isEmpty())
        // Our own synthetic homekey from dismissOverview does not close the window.
        app.sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS).putExtra("reason", "homekey"))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("still open after own dismiss homekey", window() != null)
        press(KeyEvent.KEYCODE_BUTTON_B)
        until("it is gone") { window() == null }
    }

    @Test fun overSettingsLeavesAndroidsRecentsAloneImmediately() {
        root.tasks = listOf(OpenTask(1, "com.android.settings", Thor.TOP_DISPLAY, true, true))
        root.overview = Overview(true, 1, Finger.Up)
        androidsOpens()
        pause(200)
        assertEquals("no overlay opened over Settings", null, window())
        assertTrue("nothing asked of Android: $asked", asked.isEmpty())
    }

    @Test fun withPrivilegedWindowOpensOverSettingsAndPermissionController() {
        val privRecents = RecentApps(
            app, root, onBottomApp = {}, say = {},
            installSession = { true },
        )
        root.tasks = listOf(OpenTask(1, "com.android.settings", Thor.TOP_DISPLAY, true, true))
        privRecents.swipeTaken(false) {}
        until("privileged swipe prewarmed") { window() != null }
        privRecents.swipePaused()
        until("privileged window shown over Settings") { seen() }
        privRecents.dismiss(top = false)
        until("closed") { window() == null }
    }

    /** Voimathor's own window or keyboard is on the bottom screen, and Android 13 hands that size to the whole process. */
    @Test @Config(qualifiers = "w1920dp-h1080dp-land-mdpi")
    fun itFillsTheTopScreenWhileTheAppIsConfiguredForTheBottomOne() {
        setTopPanel()
        PoisonedConfiguration.bottomScreen(app).use {
            val display = app.getSystemService(DisplayManager::class.java).getDisplay(Thor.TOP_DISPLAY)
            assertEquals("Android gives the wrong size", 1240 to 1080, realSize(display, 0 to 0))
            val recents = RecentApps(app, root, onBottomApp = {}, say = {}, installSession = { true })
            recents.toggle {}
            until("the window opens") { window() != null }

            val lp = window()!!.layoutParams as WindowManager.LayoutParams
            assertEquals(1920 to 1080, lp.width to lp.height)
            assertEquals(0, lp.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            val fullScreen = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_FULLSCREEN or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            assertEquals(fullScreen, lp.flags and fullScreen)
            assertEquals(0, lp.fitInsetsTypes)
            assertEquals(WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS, lp.layoutInDisplayCutoutMode)

            val shown = window()!!.context
            assertEquals(Thor.TOP_DISPLAY, shown.display!!.displayId)
            assertEquals(1920 to 1080, shown.resources.configuration.run { screenWidthDp to screenHeightDp })
            assertEquals("the bottom screen's bounds cut the window off", Rect(0, 0, 1920, 1080), boundsOf(window()!!))
            assertTrue(RecentsLog.text(), RecentsLog.text().contains("mBounds=Rect(0, 0 - 1920, 1080)"))

            recents.dismiss(top = false)
            until("closed") { window() == null }
        }
    }

    @Test @Config(qualifiers = "w1920dp-h1080dp-land-mdpi")
    fun itFollowsTheTopScreenWhenThatTurnsUntilItCloses() {
        setTopPanel()
        open()
        val view = window()!!
        val lp = view.layoutParams as WindowManager.LayoutParams
        assertEquals(1920 to 1080, lp.width to lp.height)
        ShadowDisplayManager.changeDisplay(Thor.TOP_DISPLAY, "w1080dp-h1920dp-port-mdpi")
        setTopPanel()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1080 to 1920, lp.width to lp.height)

        press(KeyEvent.KEYCODE_BUTTON_B)
        until("it is gone") { window() == null }
        ShadowDisplayManager.changeDisplay(Thor.TOP_DISPLAY, "w1920dp-h1080dp-land-mdpi")
        setTopPanel()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("nothing listens for a closed window", 1080 to 1920, lp.width to lp.height)
    }

    @Test fun selfTakenHomeSwipeShowsImmediatelyWithoutCallingEndSwipeOrHold() {
        root.tasks = emptyList()
        recents.swipeTaken(overHome = true, selfTaken = true) { androids++ }
        until("prewarmed window attached") { window() != null }
        recents.swipeMoved(120f)
        recents.swipePaused()
        until("shown over home with 0 apps") { seen() }
        assertEquals("endSwipe not called for self-taken home swipe", 0, root.swipes)
        assertTrue("holdOverview not called for self-taken home swipe", !root.holds)
        recents.dismiss(top = false)
        until("closed") { window() == null }
    }

    @Test fun swipingUpWhileOpenClosesInsteadOfReopening() {
        open()
        until("shown") { seen() }
        recents.swipeTaken(overHome = true, selfTaken = true) {}
        until("closed by swipe up") { window() == null }
        pause(150)
        assertEquals("must stay closed and not reopen", null, window())
    }

    @Test fun neverStaysAboveLockScreenOrAfterScreenOff() {
        // 1. Open, then screen turns off -> closes immediately.
        open()
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        until("closed on screen off") { window() == null }

        // 2. Open, then screen wakes locked (even if SCREEN_OFF were missed) -> closes immediately.
        open()
        shadowOf(app.getSystemService(android.app.KeyguardManager::class.java)).setKeyguardLocked(true)
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        until("closed when waking locked") { window() == null }
        shadowOf(app.getSystemService(android.app.KeyguardManager::class.java)).setKeyguardLocked(false)

        // 3. Locked during open() before show() -> window is never attached.
        root.onList = {
            shadowOf(app.getSystemService(android.app.KeyguardManager::class.java)).setKeyguardLocked(true)
        }
        recents.toggle {}
        pause(200)
        assertEquals("must not attach above lock screen", null, window())
        root.onList = {}
        shadowOf(app.getSystemService(android.app.KeyguardManager::class.java)).setKeyguardLocked(false)
    }

    @Test fun theSameButtonClosesOursAndAndroidsToo() {
        androidsOpens()
        until("the window opens") { asked.isNotEmpty() }
        asked.clear()
        androidsOpens()
        until("ours is gone") { window() == null }
        until("and Android's") { asked.contains("${RecentTasks.OPEN} 1 -1") }
        pause(1_500)
        assertEquals("it doesn't open again", null, window())
    }

    /** Each time Android's recents simply stays, and nothing is asked of it. */
    @Test fun androidsStaysWhenOursCantOrMayNot() {
        fun stays(why: String) {
            androidsOpens()
            pause(2_500)
            assertEquals(why, null, window())
            assertTrue("$why: $asked", asked.isEmpty())
        }
        replaces = false
        stays("turned off")
        replaces = true
        root.tasks = null
        stays("no list")
        root.tasks = emptyList()
        ShadowSettings.setCanDrawOverlays(false)
        stays("no permission")
        ShadowSettings.setCanDrawOverlays(true)
        root.overview = null
        stays("root is gone")
        root.overview = Overview(true, 1, Finger.Up)
        androidsRecents.leaveAlone()
        stays("ours asked for Android's itself")
    }

    private fun seen() = window()?.let { (it.layoutParams as WindowManager.LayoutParams).alpha == 1f } == true

    private fun swipe(overHome: Boolean = false) {
        recents.swipeTaken(overHome) { androids++ }
        until("it is made ready") { window() != null }
    }

    @Test fun aSwipeMakesItReadyOutOfSightAndOnlyAPauseShowsIt() {
        swipe()
        pause(100)
        assertEquals("nothing shows, takes touches or has the buttons before the pause", false, seen())
        val flags = (window()!!.layoutParams as WindowManager.LayoutParams).flags
        assertTrue(flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0 && flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
        assertEquals(false, recents.isOpen.value)
        assertEquals("Android's swipe goes on", 0, root.swipes)
        recents.swipePaused()
        until("it shows") { seen() }
        assertEquals(true, recents.isOpen.value)
        until("Android's swipe ends behind it") { root.swipes == 1 }
        val shown = (window()!!.layoutParams as WindowManager.LayoutParams).flags
        assertTrue(shown and (WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0)
    }

    @Test fun aSwipeWithoutAPauseLeavesNothingAndAsksNothing() {
        for (home in listOf(true, false)) {
            swipe()
            recents.swipeEnded(home)
            assertEquals(null, window())
        }
        pause(300)
        assertEquals("Android goes home by itself", null, shadowOf(app as android.app.Application).nextStartedActivity)
        assertTrue("$asked", asked.isEmpty() && root.swipes == 0 && androids == 0)
    }

    /** Android's own cards show from the first move there. */
    @Test fun overHomeAndroidsSwipeEndsAtOnceAndHomeIsOpenedHere() {
        root.tasks = listOf(OpenTask(1, "game", Thor.TOP_DISPLAY, true, false))
        swipe(overHome = true)
        until("Android's swipe ends") { root.swipes == 1 }
        recents.swipeEnded(home = true)
        until("it is gone") { window() == null }
        assertTrue(shadowOf(app as android.app.Application).nextStartedActivity!!.hasCategory(Intent.CATEGORY_HOME))
    }

    private fun blur() = (window()!!.layoutParams as WindowManager.LayoutParams).let { if (it.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND != 0) it.blurBehindRadius else 0 }

    @Test fun overHomeItComesUpFromNothingAndHomeFadesItAway() {
        root.inFront = -1
        root.tasks = listOf(OpenTask(1, "game", Thor.TOP_DISPLAY, false, false))
        swipe(overHome = true)
        until("Android's swipe ends") { root.swipes == 1 }
        pause(200)
        assertEquals("no blur before it shows", 0, blur())
        recents.swipePaused()
        until("it shows") { seen() }
        until("the blur is there at once, Android lets it come") { blur() == 60 }
        pause(400)
        recents.swipedOver()
        assertTrue("it fades instead of going at once", window() != null)
        until("then it is gone") { window() == null }
        assertEquals(false, recents.isOpen.value)
    }

    /** Ours may not be see-through while Android's cards can be behind it. */
    @Test fun overHomeItCoversAndroidsWhenTheSwipeCouldNotEnd() {
        root.swiping = false
        root.tasks = listOf(OpenTask(1, "game", Thor.TOP_DISPLAY, false, false))
        swipe(overHome = true)
        recents.swipePaused()
        until("it shows") { seen() }
        assertEquals(0, blur())
    }

    @Test fun aSwipeAfterThePauseCanStillGoHomeOrBack() {
        swipe()
        recents.swipePaused()
        until("it shows") { seen() }
        recents.swipeEnded(home = false)
        until("back to the app") { window() == null }
        swipe()
        recents.swipePaused()
        until("it shows") { seen() }
        recents.swipeEnded(home = true)
        assertEquals(null, window())
        assertTrue(shadowOf(app as android.app.Application).nextStartedActivity!!.hasCategory(Intent.CATEGORY_HOME))
    }

    /** The first swipe after a start: Android's cards may not slide in meanwhile. */
    @Test fun aPauseBeforeItIsReadyEndsAndroidsSwipeFirst() {
        recents.swipeTaken(false) { androids++ }
        recents.swipePausing()
        until("Android's swipe ends") { root.swipes == 1 }
        recents.swipePaused()
        until("it shows") { seen() }
        pause(200)
        assertEquals(1, root.swipes)
    }

    @Test fun androidsOwnOpensWhenItsSwipeHasEndedAndOursCant() {
        root.tasks = null
        recents.swipeTaken(true) { androids++ }
        until("Android's swipe ends") { root.swipes == 1 }
        recents.swipePaused()
        until("Android's own") { androids == 1 }
        assertEquals(null, window())
    }

    @Test fun overSettingsASwipeStaysAndroids() {
        root.tasks = listOf(OpenTask(1, "com.android.settings", Thor.TOP_DISPLAY, true, true))
        recents.swipeTaken(false) { androids++ }
        pause(200)
        recents.swipePausing()
        recents.swipePaused()
        pause(200)
        assertEquals(null, window())
        assertTrue(root.swipes == 0 && androids == 0)
    }

    // ---- Android's own can't come up any more ----

    @Test fun everySwipeKeepsAndroidsMenuAwayAndOneThatCantOpenLetsItCome() {
        root.canHold = true
        swipe()
        until("held") { root.holds && recents.menuHeld }
        recents.swipeEnded(home = true)
        root.tasks = listOf(OpenTask(1, "com.android.settings", Thor.TOP_DISPLAY, true, true))
        recents.swipeTaken(false) { androids++ }
        until("Android's own may open over Settings") { root.held.size >= 3 && !root.holds }
        assertEquals(null, window())
    }

    /** On a busy Thor Android starts its swipe so late that it can't be ended. Starting the app again then only disturbs it. */
    @Test fun aHeldSwipeThatCouldNotEndIsLeftToEndByItself() {
        root.canHold = true
        root.swiping = false
        root.overview = Overview(false, 1, Finger.Up)
        swipe()
        until("held") { recents.menuHeld }
        recents.swipePaused()
        until("it shows") { seen() }
        windowFocus(true)
        pause(500)
        assertTrue("$asked", asked.none { it.startsWith("${RecentTasks.OPEN} ") })
        press(KeyEvent.KEYCODE_BUTTON_B)
        until("it is gone") { window() == null }
        pause(200)
        assertTrue("$asked", asked.none { it.startsWith("${RecentTasks.OPEN} ") })
    }

    private fun tell(what: Int, more: String = "", up: Float = 0f) {
        val data = android.os.Parcel.obtain()
        data.writeInterfaceToken(fi.voima.thor.panel.root.GestureMonitor.DESCRIPTOR)
        data.writeInt(what); data.writeString(more); data.writeFloat(up)
        root.heard!!.transact(fi.voima.thor.panel.root.GestureMonitor.TX_GESTURE, data, null, android.os.IBinder.FLAG_ONEWAY)
        data.recycle()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun watches() {
        gestures = true
        androidsRecents.sync()
        until("it watches") { root.heard != null }
    }

    /** The helper dies and is back before the app gets to look: then nobody watched any more, and Android's menu came every time. */
    @Test fun aNewHelperIsAskedToWatchToo() {
        watches()
        root.helpers = 2
        androidsRecents.sync()
        until("the new one watches") { root.watched.contains(2) }
        pause(100)
        androidsRecents.sync()
        pause(200)
        assertEquals(listOf(1, 2), root.watched.toList())
    }

    @Test fun aHelperTooBusyToWatchIsAskedAgain() {
        root.refusals = 1
        watches()
        assertEquals(listOf(1), root.watched.toList())
    }

    /** Else the helper takes a swipe up over some home screens, and nothing opens. */
    @Test fun switchedOffWhileTheHelperStillStartsToWatch() {
        root.watchTakesMs = 300
        gestures = true
        androidsRecents.sync()
        pause(60)
        replaces = false
        androidsRecents.sync()
        until("it watched after all") { root.watched.isNotEmpty() }
        until("it stops") { !root.watchesNow }
    }

    @Test fun switchedOffAndLookedAtAgainAtOnceTheHelperStops() {
        watches()
        pause(100)
        replaces = false
        repeat(3) { androidsRecents.sync() }
        until("it stops") { !root.watchesNow }
    }

    /** Another look at the settings while it waits to ask a busy helper again: it goes on asking. */
    @Test fun lookedAtAgainWhileItWaitsToAsk() {
        root.refusals = 1
        gestures = true
        androidsRecents.sync()
        until("refused once") { root.refusals == 0 }
        pause(100)
        androidsRecents.sync()
        until("it watches") { root.watchesNow }
    }

    @Test fun aPauseOnlyAndroidSawStillOpensOurs() {
        root.canHold = true
        watches()
        tell(fi.voima.thor.panel.root.GestureMonitor.TAKEN)
        until("ready") { window() != null && recents.menuHeld }
        root.overview = Overview(true, 1, Finger.Up)
        tell(fi.voima.thor.panel.root.GestureMonitor.ENDS_HOME)
        assertEquals(null, window())
        pause(700)
        assertEquals("Android still moves", null, window())
        root.overview = Overview(false, 1, Finger.Up)
        until("ours opens") { window() != null && recents.isOpen.value }
    }

    /** Going home takes a busy Thor longer than 0.55 s, which used to be read as a menu that opened. */
    @Test fun aSlowWayHomeOpensNothing() {
        root.canHold = true
        watches()
        tell(fi.voima.thor.panel.root.GestureMonitor.TAKEN)
        until("ready") { window() != null && recents.menuHeld }
        root.overview = Overview(true, 1, Finger.Up)
        tell(fi.voima.thor.panel.root.GestureMonitor.ENDS_HOME)
        pause(900)
        root.overview = Overview(false, RecentTasks.HOME, Finger.Up)
        pause(500)
        assertEquals(null, window())
        assertEquals(false, recents.isOpen.value)
    }

    // ---- under the finger ----

    /** Android's "setting alpha to 0.80 to let touches pass through": the game flashed through the card as it opened. */
    private fun solid() = window()?.let {
        val now = it.layoutParams as WindowManager.LayoutParams
        assertTrue("a window that shows and lets touches through gets see-through", now.alpha == 0f || now.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE == 0)
    }

    @Test fun itStaysSolidWhileItCloses() {
        open()
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertTrue("it is still there", window() != null)
        until("it is gone") { solid(); window() == null }
    }

    @Test fun overHomeTheRowComesUpWithTheFingerAndTakesNothing() {
        root.tasks = listOf(OpenTask(1, "game", Thor.TOP_DISPLAY, false, false))
        swipe(overHome = true)
        recents.swipeMoved(200f)
        until("it shows before the pause") { seen() }
        assertTrue((window()!!.layoutParams as WindowManager.LayoutParams).flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
        assertEquals(false, recents.isOpen.value)
        recents.swipeEnded(home = false)
        until("it goes back down") { solid(); window() == null }
    }

    // ---- from a card to an app ----

    @Test fun thePictureStaysUntilTheAppIsThere() {
        root.tasks = listOf(OpenTask(1, "game", Thor.TOP_DISPLAY, true, true), OpenTask(2, "other", Thor.TOP_DISPLAY, true, false))
        open()
        root.opens = CountDownLatch(1)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_BUTTON_A)
        pause(900)
        assertTrue("the app hasn't drawn itself, so its picture stays", window() != null)
        root.opens!!.countDown()
        until("then it goes") { window() == null }
    }

    /** Our window hides the bars, and Android leaves a swipe up to an app that does. */
    @Test fun aSwipeUpOverItGoesHome() {
        open()
        recents.swipedOver()
        assertEquals(null, window())
        assertTrue(shadowOf(app as android.app.Application).nextStartedActivity!!.hasCategory(Intent.CATEGORY_HOME))
    }

    @Test fun focusLockRestoredOnEveryWayOutAndLogged() {
        fun checkExit(exit: () -> Unit) {
            focusLock.current = FocusLock(ThorSystemControls.FOCUS_LOCK_BOTTOM, 1)
            focusLock.releases.clear()
            open()
            assertEquals(FocusLock(ThorSystemControls.FOCUS_LOCK_TOP, 1), focusLock.current)
            exit()
            until("it is gone") { window() == null }
            until("lock released") { focusLock.releases.isNotEmpty() }
            assertEquals(FocusLock(ThorSystemControls.FOCUS_LOCK_BOTTOM, 1), focusLock.current)
        }
        checkExit { press(KeyEvent.KEYCODE_BUTTON_B) }
        checkExit { press(KeyEvent.KEYCODE_BUTTON_A) }
        checkExit { recents.dismiss() }
        checkExit { app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF)) }

        val log = RecentsLog.text()
        assertTrue("before in log: $log", log.contains("focus lock before: bottom (key=1)"))
        assertTrue("during in log: $log", log.contains("during: top (key=1) (temporary)"))
        assertTrue("after in log: $log", log.contains("focus lock after: bottom (key=1) (restored)"))
    }

    @Test fun focusLockNeverChangesOnMoveOrSwap() {
        // Lock on top, front app (1) moved down -> closes and lock stays on top.
        focusLock.current = FocusLock(ThorSystemControls.FOCUS_LOCK_TOP, 1)
        open()
        press(KeyEvent.KEYCODE_BUTTON_X)
        until("moved") { asked.isNotEmpty() }
        until("closed") { window() == null }
        until("released") { focusLock.releases.isNotEmpty() }
        assertEquals(FocusLock(ThorSystemControls.FOCUS_LOCK_TOP, 1), focusLock.current)

        // Lock on bottom, bottom front app (2) moved up -> closes and lock restores to bottom.
        focusLock.releases.clear()
        focusLock.current = FocusLock(ThorSystemControls.FOCUS_LOCK_BOTTOM, 1)
        open()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_BUTTON_X)
        until("closed") { window() == null }
        until("released") { focusLock.releases.isNotEmpty() }
        assertEquals(FocusLock(ThorSystemControls.FOCUS_LOCK_BOTTOM, 1), focusLock.current)

        // Auto lock: moving front app closes and changes nothing.
        focusLock.releases.clear()
        focusLock.current = FocusLock(ThorSystemControls.FOCUS_LOCK_AUTO, 0)
        open()
        press(KeyEvent.KEYCODE_BUTTON_X)
        until("closed") { window() == null }
        until("released") { focusLock.releases.isNotEmpty() }
        assertEquals(FocusLock(ThorSystemControls.FOCUS_LOCK_AUTO, 0), focusLock.current)
    }

    @Test fun swapButtonSwapsBothScreensClosesWithoutChangingFocusLockAndRevertsOnRefusal() {
        // Swap with lock on top: asks FOCUS_TOP, closes, lock stays on top.
        focusLock.current = FocusLock(ThorSystemControls.FOCUS_LOCK_TOP, 1)
        open()
        press(KeyEvent.KEYCODE_BUTTON_R1)
        until("swapped") { swapCalls == 1 && asked.contains("${RecentTasks.FOCUS_TOP} -1 -1") }
        until("closed") { window() == null }
        until("released") { focusLock.releases.isNotEmpty() }
        assertEquals(FocusLock(ThorSystemControls.FOCUS_LOCK_TOP, 1), focusLock.current)

        // Swap with lock on bottom: temporary Top during open, restored to bottom after swap.
        swapCalls = 0
        focusLock.releases.clear()
        focusLock.current = FocusLock(ThorSystemControls.FOCUS_LOCK_BOTTOM, 1)
        open()
        assertEquals(FocusLock(ThorSystemControls.FOCUS_LOCK_TOP, 1), focusLock.current)
        press(KeyEvent.KEYCODE_BUTTON_R1)
        until("second swap") { swapCalls == 1 }
        until("closed") { window() == null }
        until("released") { focusLock.releases.isNotEmpty() }
        assertEquals(FocusLock(ThorSystemControls.FOCUS_LOCK_BOTTOM, 1), focusLock.current)

        // Android refuses swap -> cards revert, screen stays open, focus lock stays on top when closed.
        swapCalls = 0
        swapResult = -1
        focusLock.releases.clear()
        root.tasks = listOf(
            OpenTask(1, "game.one", Thor.TOP_DISPLAY, running = true, visible = true),
            OpenTask(2, "chat.two", Thor.BOTTOM_DISPLAY, running = true, visible = true),
        )
        focusLock.current = FocusLock(ThorSystemControls.FOCUS_LOCK_TOP, 1)
        open()
        press(KeyEvent.KEYCODE_BUTTON_R1)
        until("swap attempted") { swapCalls == 1 }
        pause(200)
        if (window() != null) press(KeyEvent.KEYCODE_BUTTON_B)
        until("closed") { window() == null }
        until("released") { focusLock.releases.isNotEmpty() }
        assertEquals(FocusLock(ThorSystemControls.FOCUS_LOCK_TOP, 1), focusLock.current)
        swapResult = 1

        // Bottom screen off or all visible apps in stayOnSwap -> R1 does nothing.
        swapCalls = 0
        bottomOn = false
        open()
        press(KeyEvent.KEYCODE_BUTTON_R1)
        pause(150)
        assertEquals(0, swapCalls)
        press(KeyEvent.KEYCODE_BUTTON_B)
        until("closed") { window() == null }
        bottomOn = true

        stayOnSwap = setOf("game.one", "chat.two")
        open()
        press(KeyEvent.KEYCODE_BUTTON_R1)
        pause(150)
        assertEquals(0, swapCalls)
        press(KeyEvent.KEYCODE_BUTTON_B)
        until("closed") { window() == null }
        stayOnSwap = emptySet()
    }

    @Test fun minimizeButtonSendsVisibleAppToHomeAndCloses() {
        val phone = shadowOf(app as android.app.Application)
        // Minimizing the top visible app starts Home, closes recents, and never kills the task.
        open()
        press(KeyEvent.KEYCODE_BUTTON_L1)
        until("home started") { phone.nextStartedActivity?.hasCategory(Intent.CATEGORY_HOME) == true }
        until("closed") { window() == null }
        assertTrue("task not removed: $asked", asked.none { it.startsWith("${RecentTasks.CLOSE} ") })

        // Minimizing the bottom visible app starts Home and closes the bottom panel if needed.
        panelClosed = 0
        open()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_BUTTON_L1)
        until("bottom home started") { phone.nextStartedActivity?.hasCategory(Intent.CATEGORY_HOME) == true }
        until("closed again") { window() == null }
        assertEquals(1, panelClosed)

        // Background app cannot be minimized: L1 does nothing and window stays open.
        root.tasks = listOf(OpenTask(3, "bg.app", Thor.TOP_DISPLAY, running = true, visible = false))
        open()
        press(KeyEvent.KEYCODE_BUTTON_L1)
        pause(150)
        assertEquals(null, phone.nextStartedActivity)
        assertTrue("stays open for background app", window() != null)
        press(KeyEvent.KEYCODE_BUTTON_B)
        until("closed finally") { window() == null }
    }

    /** S3: an invisible pre-warmed swipe window must not stay attached forever if its end event is lost. */
    @Test fun anUnrevealedSwipePrewarmCleansItselfUpIfEndNeverArrives() {
        swipe()
        assertTrue("prewarmed window attached", window() != null)
        assertEquals(false, seen())
        pause(6_200)
        assertEquals("invisible window cleaned up after prewarm timeout", null, window())
        assertEquals(false, recents.isOpen.value)
    }

    /** S4: opening a different top-screen app holds the overlay until OPEN finishes (up to the cap) so the old app does not flash. */
    @Test fun openingAnotherAppWaitsForOpenBeforeHidingOverlay() {
        root.tasks = listOf(
            OpenTask(1, "game.front", Thor.TOP_DISPLAY, running = true, visible = true),
            OpenTask(2, "game.next", Thor.TOP_DISPLAY, running = true, visible = false),
        )
        open()
        root.slowMs = 120
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_BUTTON_A)
        until("closed cleanly after OPEN") { window() == null }
        assertTrue("OPEN finished before overlay hid: $asked", asked.any { it.startsWith("${RecentTasks.OPEN} 2 ") })
        assertEquals(false, recents.isOpen.value)
    }

    /** S1: a diagonal hold classified as ENDS_SIDEWAYS still takes over if Android's recents stays open past the sideways switch window. */
    @Test fun diagonalHoldMarkedSidewaysStillTakesOverWhenAndroidsRecentsStaysOpen() {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
        val androids = AndroidsRecents(scope, root, wanted = { true }, gestures = { true }, recents = recents)
        root.overview = Overview(showing = true, under = 1, finger = Finger.Up)
        androids.onGesture(fi.voima.thor.panel.root.GestureMonitor.TAKEN, "")
        androids.onGesture(fi.voima.thor.panel.root.GestureMonitor.ENDS_SIDEWAYS, "sideways")
        // Not taken over during the sideways switch animation window.
        pause(500)
        assertEquals(false, seen())
        // Once Android's recents stays open past SIDEWAYS_SETTLED_MS (1100 + 150 ms), ours takes over.
        until("late takeover opened ours") { seen() }
        press(KeyEvent.KEYCODE_BUTTON_B)
        until("closed") { window() == null }
        androids.stop()
    }

    /** The lock is still being written when it closes: the player's own comes back all the same. */
    @Test fun closedWhileTheFocusLockIsBeingTaken() {
        focusLock.current = FocusLock(ThorSystemControls.FOCUS_LOCK_BOTTOM, 1)
        val gate = CountDownLatch(1)
        focusLock.gate = gate
        recents.toggle { androids++ }
        until("it asks for the lock") { focusLock.asking }
        recents.dismiss()
        pause(100)
        gate.countDown()
        until("released") { focusLock.releases.isNotEmpty() }
        assertEquals(FocusLock(ThorSystemControls.FOCUS_LOCK_BOTTOM, 1), focusLock.current)
    }

    /** The same with a button whose second press comes right after the first opened it, and then it opens once more. */
    @Test fun aSecondPressWhileTheFocusLockIsBeingTaken() {
        focusLock.current = FocusLock(ThorSystemControls.FOCUS_LOCK_BOTTOM, 1)
        val gate = CountDownLatch(1)
        focusLock.gate = gate
        recents.buttonDown()
        until("the window is ready") { window() != null }
        recents.toggle(eager = true) { androids++ }
        until("it asks for the lock") { focusLock.asking }
        recents.cancelEager()
        until("it is gone") { window() == null }
        recents.toggle { androids++ }
        pause(100)
        gate.countDown()
        until("the lock is taken again") { focusLock.holds.size == 2 }
        assertEquals("the first one was given back before", 1, focusLock.releases.size)
        assertEquals("the buttons are on the top screen", ThorSystemControls.FOCUS_LOCK_TOP, focusLock.current.mode)
        recents.dismiss()
        until("released") { focusLock.releases.size == 2 }
        assertEquals(FocusLock(ThorSystemControls.FOCUS_LOCK_BOTTOM, 1), focusLock.current)
    }

    /** A press that opens nothing comes between the last one's end and the next one. */
    @Test fun aCancelledPressDoesntHideALockStillToBeReleased() {
        focusLock.current = FocusLock(ThorSystemControls.FOCUS_LOCK_BOTTOM, 1)
        open()
        until("the lock is taken") { focusLock.holds.size == 1 }
        val opening = CountDownLatch(1)
        root.opens = opening
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_BUTTON_A)
        until("it is gone") { window() == null }
        assertEquals("the app still opens", 0, focusLock.releases.size)
        recents.buttonDown()
        recents.cancelPrewarm()
        recents.toggle { androids++ }
        pause(300)
        assertEquals("it waits for the release", 1, focusLock.holds.size)
        opening.countDown()
        until("the lock is taken again") { focusLock.holds.size == 2 }
        assertEquals("the first one was given back before", 1, focusLock.releases.size)
        assertEquals("the buttons stay on the top screen", ThorSystemControls.FOCUS_LOCK_TOP, focusLock.current.mode)
    }

    private companion object {
        const val FRAME_MS = 16L
    }
}
