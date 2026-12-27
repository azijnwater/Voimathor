package fi.voima.thor.panel.service

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.inputmethod.InputMethodInfo
import android.view.inputmethod.InputMethodManager
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Thor
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.panel.controls.RootShellControlBackend
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.keyboard.InputMethodSwitch
import fi.voima.thor.panel.keyboard.KeyboardHost
import fi.voima.thor.panel.overlay.PanelOverlayHost
import fi.voima.thor.panel.root.DaemonConnection
import fi.voima.thor.panel.root.PanelDaemonClient
import fi.voima.thor.panel.root.PanelPrivilegedBridge
import fi.voima.thor.panel.ui.ThorPanelCallbacks
import fi.voima.thor.panel.ui.ThorPanelUiState
import fi.voima.thor.waitUntil
import kotlinx.coroutines.flow.MutableStateFlow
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** Root that only keeps the touch lock's property, and every value written to it. */
private class TouchProperty : RootTransport {
    val writes = CopyOnWriteArrayList<String>()

    override fun call(command: String): ByteArray? {
        check(ThorSystemControls.PROP_TEMP_DISABLED_TOUCH in command) { "no root in this test" }
        if (command.startsWith("getprop")) return writes.lastOrNull().orEmpty().toByteArray()
        writes += command.substringAfterLast(' ').trim('\'')
        return null
    }
}

/** The keyboard next to the panel's service, while the daemon is still making the virtual keyboard. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class KeyboardWithPanelTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val runtime = PanelRuntime.get(ctx)
    private val touch = TouchProperty()
    private val transport = RootClient.shared.transport
    private val connect = PanelDaemonClient::class.java.getDeclaredField("connect").apply { isAccessible = true }
    private val realConnect = connect.get(runtime.bridge.daemon)
    private val answer = CountDownLatch(1)
    private lateinit var controller: ServiceController<ThorPanelService>

    private val keyboard get() = KeyboardHost.current!!
    private val panelUp get() = ReflectionHelpers.getField<PanelOverlayHost>(controller.get(), "overlayHost").isShowing

    @Before fun start() {
        var id = 0
        while (id < Thor.BOTTOM_DISPLAY) id = ShadowDisplayManager.addDisplay("w1240dp-h1080dp")
        shadowOf(ctx as Application).grantPermissions(Manifest.permission.DUMP)
        RootClient.shared.transport = touch
        // Only the keyboard's own thread waits for the daemon.
        val slow: (Int) -> DaemonConnection? = {
            if (Thread.currentThread().name == "voima-keyboard") answer.await(20, TimeUnit.SECONDS)
            null
        }
        connect.set(runtime.bridge.daemon, slow)
        val theirs = "com.example.board/.Ime"
        shadowOf(ctx.getSystemService(InputMethodManager::class.java)).setInputMethodInfoList(
            listOf(theirs, InputMethodSwitch(ctx).ours).map { ime ->
                val (pkg, cls) = ime.split('/')
                InputMethodInfo(pkg, pkg + cls, pkg, null)
            },
        )
        Settings.Secure.putString(ctx.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD, theirs)
        DirectBootOnboarding.setDone(ctx, true)
        OverlayMemory.set(ctx, false)
        controller = Robolectric.buildService(ThorPanelService::class.java).create()
        pass(1_000)
    }

    @After fun stop() {
        answer.countDown()
        runtime.controls.setTouchLock(false)
        controller.destroy()
        pass(100)
        connect.set(runtime.bridge.daemon, realConnect)
        RootClient.shared.transport = transport
        OverlayMemory.set(ctx, false)
        DirectBootOnboarding.clear(ctx)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun awake(on: Boolean) = shadowOf(ctx.getSystemService(PowerManager::class.java)).setIsInteractive(on)

    private fun screenOffMessage() {
        ctx.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun thePanelTheAppOpensOverTheKeyboardCanBeTouched() {
        assertTrue(runtime.controls.setTouchLock(true))
        runtime.onRequestKeyboard!!()
        assertTrue(keyboard.isOpen)
        waitUntil("the keyboard to lift the lock") { touch.writes.lastOrNull() == ThorSystemControls.TOUCH_ENABLE_BOTH }
        val before = touch.writes.size
        val io = ReflectionHelpers.getField<ExecutorService>(keyboard, "io")

        runtime.onRequestShowForApp!!(false)
        assertTrue(panelUp)
        assertFalse(keyboard.isOpen)
        waitUntil("the panel to lift the lock") { touch.writes.size > before }
        answer.countDown()
        val done = CountDownLatch(1)
        io.execute(done::countDown)
        assertTrue(done.await(20, TimeUnit.SECONDS))
        assertEquals("with the panel open", ThorSystemControls.TOUCH_ENABLE_BOTH, touch.writes.last())

        runtime.onRequestDismissOverlay!!(true)
        waitUntil("the lock to come back with the panel closed") { touch.writes.last() == ThorSystemControls.TOUCH_DISABLE_BOTTOM }
        assertTrue(runtime.controls.state.value.touchLock)
    }

    @Test fun aLateScreenOffLeavesAKeyboardOpenedAfterTheWake() {
        runtime.onRequestKeyboard!!()
        assertTrue(keyboard.isOpen)
        screenOffMessage()
        assertTrue("awake again", keyboard.isOpen)
        awake(false)
        try {
            screenOffMessage()
            assertFalse("asleep", keyboard.isOpen)
        } finally {
            awake(true)
        }
    }
}

/** The keyboard leaves the touch lock to the panel, so a panel that can't open has to put it back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelWithoutBottomScreenTest {
    @Test fun aPanelThatCannotOpenLeavesTheTouchLockOn() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val touch = TouchProperty()
        var bypassed: Boolean? = null
        var failed = false
        val host = PanelOverlayHost(
            context = ctx,
            bridge = PanelPrivilegedBridge(ctx, shellFallback = RootShellControlBackend(RootClient(touch))),
            uiState = MutableStateFlow(ThorPanelUiState()),
            callbacks = ThorPanelCallbacks(),
            onVisibilityChanged = {},
            onTouchLockBypassChanged = { bypassed = it },
            ipcExecutor = { it.run() },
        )
        host.show(blurPercent = 0, backgroundTransparencyPercent = 0, dualModeTouchLocked = true, onFailed = { failed = true })
        assertTrue(failed)
        assertFalse(host.isShowing)
        assertEquals(ThorSystemControls.TOUCH_DISABLE_BOTTOM, touch.writes.lastOrNull())
        assertEquals(false, bypassed)
    }
}
