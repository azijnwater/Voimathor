package fi.voima.thor.panel.service

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.model.AynButtonMachine
import fi.voima.thor.panel.overlay.PanelOverlayHost
import fi.voima.thor.panel.ui.SetupCompanionKind
import fi.voima.thor.panel.ui.SetupCompanionState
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

/** While setup is on the top screen, the AYN button opens and closes the player's panel over setup's part of the bottom screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AynButtonInSetupTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val runtime = PanelRuntime.get(ctx)
    private val doublePress = runtime.hwDoublePressAction
    private val hold = runtime.hwHoldAction
    private lateinit var controller: ServiceController<ThorPanelService>
    private val service get() = controller.get()

    private val panelUp: Boolean
        get() {
            val host = ThorPanelService::class.java.getDeclaredField("overlayHost").apply { isAccessible = true }.get(service)
            return (host as PanelOverlayHost).staysOpen
        }

    @Before fun start() {
        var id = 0
        while (id < Thor.BOTTOM_DISPLAY) id = ShadowDisplayManager.addDisplay("w1240dp-h1080dp")
        shadowOf(ctx as Application).grantPermissions(Manifest.permission.DUMP)
        DirectBootOnboarding.setDone(ctx, true)
        OverlayMemory.set(ctx, false)
        controller = Robolectric.buildService(ThorPanelService::class.java).create()
        pass(1_000)
        runtime.setupInFront = true
        runtime.setSetupPreviewMode(true)
        pass(1_000)
        assertTrue("setup opened it", panelUp)
    }

    @After fun stop() {
        runtime.hwDoublePressAction = doublePress
        runtime.hwHoldAction = hold
        runtime.setupInFront = false
        runtime.setSetupPreviewMode(false)
        controller.destroy()
        pass(100)
        OverlayMemory.set(ctx, false)
        DirectBootOnboarding.clear(ctx)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun button(down: Boolean, long: Boolean = false) {
        service.onStartCommand(
            Intent(ctx, ThorPanelService::class.java).setAction(ThorPanelService.ACTION_HARDWARE_KEY)
                .putExtra(ThorPanelService.EXTRA_KEY_ACTION_DOWN, down)
                .putExtra(ThorPanelService.EXTRA_KEY_IS_LONG_PRESS, long),
            0, 1,
        )
    }

    private fun press() { button(down = true); button(down = false) }

    private val ownPanel get() = runtime.panelOverSetup.value

    /** Setup's part never goes, whether the player's panel is over it or not. */
    private fun assertBottom(what: String, own: Boolean) {
        pass(1_000)
        assertTrue(what, panelUp)
        assertTrue(what, runtime.setupPreviewActive.value)
        assertEquals(what, own, ownPanel)
        assertEquals(what, own, runtime.uiState.value.panelOverSetup)
    }

    @Test fun aPressOpensThePanelAndTheNextOneClosesIt() {
        val before = runtime.aynPressesInSetup.value
        repeat(3) {
            press()
            assertBottom("open", own = true)
            press()
            assertBottom("closed", own = false)
        }
        assertEquals(before + 6, runtime.aynPressesInSetup.value)
    }

    @Test fun everyQuickPressCounts() {
        for (presses in 1..7) {
            repeat(presses) { press(); pass(AynButtonMachine.SHORT_PRESS_DEBOUNCE_MS) }
            assertBottom("$presses presses", own = presses % 2 == 1)
            if (ownPanel) press()
            assertBottom("closed after $presses", own = false)
        }
    }

    @Test fun aHoldTurnsTheBottomScreenOff() {
        runtime.hwHoldAction = ShortcutPick(ShortcutAction.BOTTOM_SCREEN)
        button(down = true)
        button(down = true, long = true)
        button(down = false)
        pass(1_000)
        assertFalse("off", panelUp)
        assertFalse(ownPanel)
        // Setup asks for its part again, as the wizard does.
        runtime.setSetupPreviewMode(true)
        assertBottom("back", own = false)
    }

    @Test fun pressTwiceDoesWhatItIsSetTo() {
        val picked = mutableListOf<ShortcutAction>()
        val old = runtime.onShortcutAction
        runtime.onShortcutAction = { picked += it.action }
        try {
            runtime.hwDoublePressAction = ShortcutPick(ShortcutAction.SCREENSHOT)
            press()
            press()
            pass(1_000)
            assertEquals(listOf(ShortcutAction.SCREENSHOT), picked)
        } finally {
            runtime.onShortcutAction = old
        }
    }

    @Test fun aShortcutForThePanelOpensAndClosesItToo() {
        runtime.onRequestTogglePanel!!.invoke()
        assertBottom("open", own = true)
        runtime.onRequestTogglePanel!!.invoke()
        assertBottom("closed", own = false)
    }

    @Test fun aTileThatClosesThePanelLeavesSetupsPart() {
        press()
        assertBottom("open", own = true)
        runtime.onRequestDismissOverlay!!.invoke(false)
        assertBottom("closed", own = false)
    }

    @Test fun thePanelLeavesSetupOnItsOwnPage() {
        runtime.setSetupCompanion(SetupCompanionState(active = true, kind = SetupCompanionKind.LIVE_PANEL))
        runtime.showForSetupStep(1)
        press()
        assertBottom("open", own = true)
        assertFalse("the player's own, not setup's", runtime.uiState.value.setupCompanion.active)
        runtime.selectTab(0)
        press()
        assertBottom("closed", own = false)
        assertTrue(runtime.uiState.value.setupCompanion.active)
        assertEquals(1, runtime.uiState.value.activeTab)
    }

    @Test fun afterSetupAPressClosesThePanelAgain() {
        press()
        assertBottom("in setup", own = true)
        runtime.setSetupPreviewMode(false)
        runtime.setupInFront = false
        assertFalse(ownPanel)
        press()
        pass(1_000)
        assertFalse(panelUp)
        press()
        pass(1_000)
        assertTrue("one press opens it", panelUp)
    }
}
