package fi.voima.thor.panel.service

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.overlay.PanelOverlayHost
import org.junit.After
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

/** Turn off displays with the panel open, and then the Thor falls asleep. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DisplaysOffThenSleepTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val runtime = PanelRuntime.get(ctx)
    private lateinit var controller: ServiceController<ThorPanelService>
    private val panelUp get() = ReflectionHelpers.getField<PanelOverlayHost>(controller.get(), "overlayHost").isShowing

    @Before fun start() {
        var id = 0
        while (id < Thor.BOTTOM_DISPLAY) id = ShadowDisplayManager.addDisplay("w1240dp-h1080dp")
        shadowOf(ctx as Application).grantPermissions(Manifest.permission.DUMP)
        DirectBootOnboarding.setDone(ctx, true)
        OverlayMemory.set(ctx, false)
        lock(false)
        controller = Robolectric.buildService(ThorPanelService::class.java).create()
        pass()
        runtime.onRequestShowForApp!!(false)
        pass()
        assertTrue(panelUp)
        runtime.onRequestDisplaysOff!!(true)
        pass()
        assertFalse(panelUp)
        assertTrue(runtime.displaysOff.value)
        awake(false)
        broadcast(Intent.ACTION_SCREEN_OFF)
    }

    @After fun stop() {
        awake(true)
        lock(false)
        controller.destroy()
        pass()
        OverlayMemory.set(ctx, false)
        DirectBootOnboarding.clear(ctx)
    }

    private fun lock(on: Boolean) = shadowOf(ctx.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(on)

    private fun awake(on: Boolean) = shadowOf(ctx.getSystemService(PowerManager::class.java)).setIsInteractive(on)

    private fun pass() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

    private fun broadcast(action: String) {
        ctx.sendBroadcast(Intent(action))
        pass()
    }

    @Test fun thePanelStaysClosedUntilTheThorWakes() {
        assertFalse(runtime.displaysOff.value)
        assertFalse(panelUp)
        awake(true)
        broadcast(Intent.ACTION_SCREEN_ON)
        assertTrue(panelUp)
    }

    /** Android can lock a few seconds after the screen went off. */
    @Test fun withALockItWaitsUntilUnlocked() {
        lock(true)
        awake(true)
        broadcast(Intent.ACTION_SCREEN_ON)
        assertFalse(panelUp)
        lock(false)
        broadcast(Intent.ACTION_USER_PRESENT)
        assertTrue(panelUp)
    }
}
