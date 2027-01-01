package fi.voima.thor.panel.service

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Thor
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.model.DisplayMode
import fi.voima.thor.panel.overlay.PanelOverlayHost
import fi.voima.thor.panel.overlay.ScreenBlankingHost
import fi.voima.thor.panel.root.ScreenRecordState
import fi.voima.thor.waitUntil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Root with [app] open on the bottom screen, and the property that says which screens feel touches. */
private class BottomScreen : RootTransport {
    @Volatile var app = "com.android.systemui"
    @Volatile var answers = true
    @Volatile var asked = 0
    @Volatile var pictures = 0
    @Volatile var touch = ""
    val answer = CountDownLatch(1)

    override fun call(command: String): ByteArray? = when {
        "activity stack list" in command -> {
            asked++
            answer.await(5, TimeUnit.SECONDS)
            check(answers) { "root is gone" }
            ("RootTask id=9 bounds=[0,0][1920,1080] displayId=0 userId=0|  taskId=9: com.game/.Main visible=true topActivity=ComponentInfo{com.game/.Main}|" +
                "RootTask id=8 bounds=[0,0][1240,1080] displayId=4 userId=0|  taskId=8: $app/.Main visible=true topActivity=ComponentInfo{$app/.Main}|").toByteArray()
        }
        "dumpsys window" in command -> "$pictures\n".toByteArray()
        ThorSystemControls.PROP_TEMP_DISABLED_TOUCH !in command -> error("no root in this test")
        command.startsWith("getprop") -> touch.toByteArray()
        else -> { touch = command.substringAfterLast(' ').trim('\''); null }
    }
}

/** Bottom screen off when idle, from an open panel nobody has touched for two minutes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class UnusedBottomScreenTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private var runtime = PanelRuntime.get(ctx)
    private val root = BottomScreen()
    private val transport = RootClient.shared.transport
    private lateinit var controller: ServiceController<ThorPanelService>

    private val mode get() = runtime.controls.state.value.displayMode
    private val panelUp get() = ReflectionHelpers.getField<PanelOverlayHost>(controller.get(), "overlayHost").staysOpen
    private val covers get() = ReflectionHelpers.getField<ScreenBlankingHost>(controller.get(), "blankingHost")

    @Before fun start() {
        var id = 0
        while (id < Thor.BOTTOM_DISPLAY) id = ShadowDisplayManager.addDisplay("w1240dp-h1080dp")
        shadowOf(ctx as Application).grantPermissions(Manifest.permission.DUMP)
        RootClient.shared.transport = root
        DirectBootOnboarding.setDone(ctx, true)
        OverlayMemory.set(ctx, false)
        runtime.bottomOffWhenIdle = true
        controller = Robolectric.buildService(ThorPanelService::class.java).create()
        pass(1_000)
        runtime.onRequestShowForApp!!(false)
        pass(1_000)
        assertTrue(panelUp)
        assertEquals(DisplayMode.DUAL, mode)
    }

    @After fun stop() {
        root.answer.countDown()
        runtime.prefs.putBoolean(PanelRuntime.KEY_REPLACE_STOCK_ASSISTANT, true)
        runtime.updateRecordingState(ScreenRecordState())
        runtime.bottomOffWhenIdle = false
        runtime.controls.setDisplayMode(DisplayMode.DUAL)
        runtime.controls.setTouchLock(false)
        controller.destroy()
        pass(100)
        RootClient.shared.transport = transport
        OverlayMemory.set(ctx, false)
        DirectBootOnboarding.clear(ctx)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun waitFor(wanted: Int) {
        waitUntil("display mode $wanted", between = { pass(50) }) { mode == wanted }
        pass(1_000)
    }

    private fun goOff() {
        root.answer.countDown()
        runtime.onPanelUnusedChanged(true)
        waitFor(DisplayMode.TOP_ONLY)
        assertTrue(covers.isBottomBlanked)
        assertFalse(panelUp)
    }

    private fun goOffWithTheTouchLock() {
        runtime.onRequestDismissOverlay!!(true)
        runtime.controls.setTouchLock(true)
        runtime.onRequestShowForApp!!(false)
        pass(1_000)
        waitForTouch(ThorSystemControls.TOUCH_ENABLE_BOTH)
        goOff()
        waitForTouch(ThorSystemControls.TOUCH_DISABLE_BOTTOM)
    }

    private fun waitForTouch(wanted: String) = waitUntil("touch $wanted", between = { pass(50) }) { root.touch == wanted }

    private fun assertStaysOn() {
        Thread.sleep(300)
        val written = CountDownLatch(1)
        runtime.prefs.writeAsync(written::countDown)
        assertTrue(written.await(10, TimeUnit.SECONDS))
        pass(1_000)
        assertEquals(DisplayMode.DUAL, mode)
        assertFalse(covers.isBottomBlanked)
    }

    private fun assertBack() {
        waitFor(DisplayMode.DUAL)
        assertFalse(covers.isBottomBlanked)
        assertTrue("the panel is there again", panelUp)
    }

    private fun tapCover() {
        val cover: View = ReflectionHelpers.getField(ReflectionHelpers.getField(covers, "bottomEntry"), "view")
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(0, 0, action, 100f, 100f, 0)
            cover.dispatchTouchEvent(event)
            event.recycle()
        }
    }

    @Test fun aTapOnTheDarkScreenBringsThePanelBack() {
        goOff()
        assertEquals("it still feels a touch", ThorSystemControls.TOUCH_ENABLE_BOTH, root.touch)
        tapCover()
        assertBack()
    }

    @Test fun theAynButtonBringsThePanelBack() {
        goOff()
        for (down in listOf(true, false)) {
            controller.get().onStartCommand(
                Intent(ctx, ThorPanelService::class.java).setAction(ThorPanelService.ACTION_HARDWARE_KEY)
                    .putExtra(ThorPanelService.EXTRA_KEY_ACTION_DOWN, down),
                0, 1,
            )
        }
        assertBack()
    }

    @Test fun aPanelOpenedWithoutTheAynButtonFeelsTouchesWithTheTouchLockOn() {
        goOffWithTheTouchLock()
        runtime.onRequestShowForApp!!(false)
        assertBack()
        Thread.sleep(300)
        assertEquals(ThorSystemControls.TOUCH_ENABLE_BOTH, root.touch)
        assertTrue(runtime.controls.state.value.touchLock)

        runtime.onRequestDismissOverlay!!(true)
        waitForTouch(ThorSystemControls.TOUCH_DISABLE_BOTTOM)
    }

    @Test fun theTouchLockOutlivesTurnOffDisplays() {
        goOffWithTheTouchLock()
        covers.setDisplaysOff(true)
        waitForTouch(ThorSystemControls.TOUCH_ENABLE_BOTH)
        covers.setDisplaysOff(false)
        waitForTouch(ThorSystemControls.TOUCH_DISABLE_BOTTOM)
        assertEquals(DisplayMode.TOP_ONLY, mode)
    }

    @Test fun wakingTheThorBringsThePanelBack() {
        goOff()
        ctx.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        assertBack()
    }

    @Test fun aRestartFindsBothScreensOn() {
        goOff()
        ctx.sendBroadcast(Intent(Intent.ACTION_SHUTDOWN))
        waitFor(DisplayMode.DUAL)
    }

    /** As after an update or a crash: nothing in memory is left. */
    private fun startVoimathorAgain() {
        controller.destroy()
        ReflectionHelpers.setStaticField(PanelRuntime::class.java, "instance", null)
        runtime = PanelRuntime.get(ctx)
        controller = Robolectric.buildService(ThorPanelService::class.java).create()
        pass(1_000)
    }

    @Test fun aNewStartOfVoimathorTurnsItOnWithTheTouchLock() {
        goOffWithTheTouchLock()
        startVoimathorAgain()
        waitFor(DisplayMode.DUAL)
        assertFalse(covers.isBottomBlanked)
        assertTrue(runtime.controls.state.value.touchLock)
        assertEquals(ThorSystemControls.TOUCH_DISABLE_BOTTOM, root.touch)
    }

    @Test fun aNewStartOfVoimathorLeavesAScreenThePlayerTurnedOff() {
        runtime.controls.setDisplayMode(DisplayMode.TOP_ONLY)
        pass(1_000)
        startVoimathorAgain()
        // Longer than the way back takes in the test above.
        Thread.sleep(300)
        pass(1_000)
        assertEquals(DisplayMode.TOP_ONLY, mode)
        assertTrue(covers.isBottomBlanked)
    }

    @Test fun aScreenThePlayerTurnedOffStaysOff() {
        runtime.controls.setDisplayMode(DisplayMode.TOP_ONLY)
        pass(1_000)
        assertEquals(ThorSystemControls.TOUCH_DISABLE_BOTTOM, root.touch)
        tapCover()
        ctx.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        Thread.sleep(300)
        pass(1_000)
        assertEquals(DisplayMode.TOP_ONLY, mode)
        assertTrue(covers.isBottomBlanked)
    }

    @Test fun anAppUnderThePanelKeepsItOn() {
        root.answer.countDown()
        root.app = "com.video"
        runtime.onPanelUnusedChanged(true)
        waitUntil("the question for the app") { root.asked == 1 }
        assertStaysOn()
        assertTrue(panelUp)
    }

    @Test fun aSecondPictureOfTheGameOnTopKeepsItOn() {
        root.answer.countDown()
        root.pictures = 1
        runtime.onPanelUnusedChanged(true)
        waitUntil("the question for the app") { root.asked == 1 }
        assertStaysOn()
        assertTrue(panelUp)
    }

    @Test fun withoutAnAnswerItStaysOn() {
        root.answer.countDown()
        root.answers = false
        runtime.onPanelUnusedChanged(true)
        waitUntil("the question for the app") { root.asked == 1 }
        assertStaysOn()
    }

    @Test fun aTouchBeforeTheAnswerKeepsItOn() {
        runtime.onPanelUnusedChanged(true)
        waitUntil("the question for the app") { root.asked == 1 }
        runtime.onPanelUnusedChanged(false)
        root.answer.countDown()
        assertStaysOn()
    }

    @Test fun aPanelClosedBeforeTheAnswerKeepsItOn() {
        runtime.onPanelUnusedChanged(true)
        waitUntil("the question for the app") { root.asked == 1 }
        runtime.onRequestDismissOverlay!!(true)
        root.answer.countDown()
        assertStaysOn()
    }

    @Test fun aPanelSlidingAwayAtTheAnswerKeepsItOn() {
        runtime.onPanelUnusedChanged(true)
        waitUntil("the question for the app") { root.asked == 1 }
        runtime.onRequestDismissOverlay!!(false)
        root.answer.countDown()
        assertStaysOn()
    }

    @Test fun itStaysOnWhileTheStockPanelHasTheButton() {
        root.answer.countDown()
        runtime.prefs.putBoolean(PanelRuntime.KEY_REPLACE_STOCK_ASSISTANT, false)
        runtime.onPanelUnusedChanged(true)
        assertStaysOn()
        assertEquals(0, root.asked)
    }

    @Test fun itStaysOnWhileItIsRecorded() {
        root.answer.countDown()
        runtime.updateRecordingState(ScreenRecordState(recording = true, targetMode = ScreenRecordState.RECORD_TARGET_BOTH))
        runtime.onPanelUnusedChanged(true)
        assertStaysOn()
        assertEquals(0, root.asked)
    }
}
