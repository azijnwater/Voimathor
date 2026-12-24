package fi.voima.thor.panel.service

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.overlay.PanelOverlayHost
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
import java.time.Duration

/** The panel stays closed on the lock screen, and the first press after unlocking opens it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LockScreenPanelTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val runtime = PanelRuntime.get(ctx)
    private lateinit var controller: ServiceController<ThorPanelService>
    private val service get() = controller.get()

    private val panelUp: Boolean
        get() {
            val host = ThorPanelService::class.java.getDeclaredField("overlayHost").apply { isAccessible = true }.get(service)
            return (host as PanelOverlayHost).isShowing
        }

    @Before fun start() {
        var id = 0
        while (id < Thor.BOTTOM_DISPLAY) id = ShadowDisplayManager.addDisplay("w1240dp-h1080dp")
        // The service takes the screen and unlock broadcasts only from a sender that holds this, as Android does.
        shadowOf(ctx as Application).grantPermissions(Manifest.permission.DUMP)
        DirectBootOnboarding.setDone(ctx, true)
        OverlayMemory.set(ctx, false)
        lock(false)
        controller = Robolectric.buildService(ThorPanelService::class.java).create()
        pass(1_000)
    }

    @After fun stop() {
        runtime.hwDoublePressAction = null
        lock(false)
        controller.destroy()
        pass(100)
        OverlayMemory.set(ctx, false)
        DirectBootOnboarding.clear(ctx)
    }

    private fun lock(on: Boolean, pin: Boolean = false) = shadowOf(ctx.getSystemService(KeyguardManager::class.java)).run {
        setKeyguardLocked(on)
        setIsDeviceSecure(pin)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun send(action: String) = service.onStartCommand(Intent(ctx, ThorPanelService::class.java).setAction(action), 0, 1)

    private fun press() {
        for (down in listOf(true, false)) {
            service.onStartCommand(
                Intent(ctx, ThorPanelService::class.java).setAction(ThorPanelService.ACTION_HARDWARE_KEY)
                    .putExtra(ThorPanelService.EXTRA_KEY_ACTION_DOWN, down),
                0, 1,
            )
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun broadcast(action: String) {
        ctx.sendBroadcast(Intent(action))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun awake(on: Boolean) = shadowOf(ctx.getSystemService(PowerManager::class.java)).setIsInteractive(on)

    private fun screenOff() {
        awake(false)
        broadcast(Intent.ACTION_SCREEN_OFF)
        awake(true)
    }

    @Test fun aLateScreenOffLeavesAPanelOpenedAfterTheWake() {
        press()
        assertTrue(panelUp)
        broadcast(Intent.ACTION_SCREEN_OFF)
        assertTrue(panelUp)
        screenOff()
        assertFalse(panelUp)
    }

    private fun aPressOnTheLockScreenIsDropped(pin: Boolean) {
        lock(true, pin)
        press()
        assertFalse("on the lock screen", panelUp)
        pass(5_000)
        lock(false, pin)
        broadcast(Intent.ACTION_USER_PRESENT)
        pass(5_000)
        assertFalse("by itself after unlocking", panelUp)
        press()
        assertTrue("the first press after unlocking", panelUp)
        pass(1_000)
        press()
        pass(1_000)
        assertFalse("the next one closes it", panelUp)
    }

    @Test fun aPressOnTheLockScreenIsDroppedWithoutAPin() = aPressOnTheLockScreenIsDropped(pin = false)

    @Test fun aPressOnTheLockScreenIsDroppedWithAPin() = aPressOnTheLockScreenIsDropped(pin = true)

    @Test fun aPressRightAfterADroppedOneOpensThePanel() {
        lock(true)
        press()
        pass(10)
        lock(false)
        press()
        assertTrue(panelUp)
        pass(1_000)
        assertTrue("and the dropped one doesn't close it", panelUp)
    }

    /** Android says locked until the unlock animation ends. */
    @Test fun aPressDuringTheUnlockAnimationOpensThePanel() {
        lock(true)
        press()
        pass(200)
        assertFalse(panelUp)
        lock(false)
        pass(50)
        assertTrue(panelUp)
    }

    @Test fun aPressFromBeforeTheUnlockDoesNot() {
        lock(true)
        press()
        pass(ThorPanelService.UNLOCK_ANIMATION_MS + 100)
        lock(false)
        pass(5_000)
        assertFalse(panelUp)
    }

    @Test fun aThorThatSleepsRightAfterAPressForgetsIt() {
        lock(true)
        press()
        screenOff()
        lock(false)
        pass(5_000)
        assertFalse(panelUp)
    }

    @Test fun withPressTwiceSetToo() {
        runtime.hwDoublePressAction = ShortcutPick(ShortcutAction.NOTHING)
        lock(true)
        press()
        pass(5_000)
        assertFalse(panelUp)
        lock(false)
        press()
        pass(300)
        assertTrue(panelUp)
    }

    @Test fun withoutALockScreenItOpensRightAfterWaking() {
        screenOff()
        broadcast(Intent.ACTION_SCREEN_ON)
        press()
        assertTrue(panelUp)
    }

    @Test fun noOtherWayOpensItOnTheLockScreen() {
        lock(true)
        val ways = mapOf(
            "toggle" to { send(ThorPanelService.ACTION_TOGGLE_OVERLAY) },
            "show" to { send(ThorPanelService.ACTION_SHOW_OVERLAY) },
            "mode" to { send(ThorPanelService.ACTION_SHOW_MODE) },
            "settings" to { send(ThorPanelService.ACTION_SHOW_SETTINGS) },
            "shortcut" to { runtime.onRequestTogglePanel!!() },
            "after a capture" to { runtime.onRequestReshowOverlay!!(1) },
            "app" to { runtime.onRequestShowForApp!!(true) },
        )
        val opened = ways.filter { (_, open) ->
            open()
            pass(1_000)
            panelUp
        }.keys
        assertEquals(emptySet<String>(), opened)
    }

    /** Unlocking brings the app's window back before Android says the lock screen is gone. */
    @Test fun thePanelTheAppAskedForWaitsForTheUnlock() {
        lock(true)
        runtime.setSetupPreviewMode(true)
        pass(5_000)
        assertFalse(panelUp)
        lock(false)
        broadcast(Intent.ACTION_USER_PRESENT)
        assertTrue(panelUp)
        assertTrue("setup still has it", runtime.setupPreviewActive.value)
    }

    @Test fun anOpenPanelClosesWhenTheThorLocks() {
        press()
        assertTrue(panelUp)
        screenOff()
        assertFalse("screen off", panelUp)

        pass(1_000)
        press()
        assertTrue(panelUp)
        lock(true)
        val end = System.nanoTime() + 10_000_000_000L
        // The check runs on a background thread, every 2 s of real time.
        while (panelUp && System.nanoTime() < end) {
            Thread.sleep(50)
            pass(50)
        }
        assertFalse("locked with the screen on", panelUp)
        lock(false)
        press()
        assertTrue("one press opens it again", panelUp)
    }

    /** After a crash or an update the service opens a panel that was open. */
    @Test fun aRestartOnTheLockScreenLeavesItClosed() {
        controller.destroy()
        OverlayMemory.set(ctx, true)
        lock(true, pin = true)
        controller = Robolectric.buildService(ThorPanelService::class.java).create()
        send(ThorPanelService.ACTION_START)
        pass(1_000)
        assertFalse(panelUp)
        lock(false, pin = true)
        broadcast(Intent.ACTION_USER_PRESENT)
        pass(1_000)
        assertFalse(panelUp)
        press()
        assertTrue("the service runs, so the first press works", panelUp)
        assertTrue("and it comes back after the next crash", OverlayMemory.takeRestore(ctx))
    }

    @Test fun otherActionsOfTheButtonStillRun() {
        val ran = mutableListOf<ShortcutAction>()
        val before = runtime.onShortcutAction
        runtime.onShortcutAction = { ran += it.action }
        runtime.hwPressAction = ShortcutPick(ShortcutAction.SCREENSHOT)
        try {
            lock(true)
            press()
            assertEquals(listOf(ShortcutAction.SCREENSHOT), ran)
        } finally {
            runtime.onShortcutAction = before
            runtime.hwPressAction = ShortcutPick(ShortcutAction.PANEL)
        }
    }
}
