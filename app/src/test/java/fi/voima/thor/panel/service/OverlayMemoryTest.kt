package fi.voima.thor.panel.service

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Thor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager
import java.time.Duration

/** The panel comes back after an update or a kill, but not again and again when it is what ends the process. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class OverlayMemoryTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    @Test fun startupWithNoPanelHistoryLeavesPreferencesEmpty() {
        val memory = ctx.createDeviceProtectedStorageContext().getSharedPreferences("voima_panel_overlay", Context.MODE_PRIVATE)
        memory.edit().clear().commit()
        assertFalse(OverlayMemory.takeRestore(ctx))
        assertTrue(memory.all.isEmpty())
    }

    @Test fun aPanelThatWasUpComesBackOnce() {
        OverlayMemory.set(ctx, true)
        assertTrue(OverlayMemory.takeRestore(ctx))
        OverlayMemory.set(ctx, true) // shown again, and the process dies with it
        assertFalse(OverlayMemory.takeRestore(ctx))
        assertFalse(OverlayMemory.takeRestore(ctx))

        // The player opens it: a new chance.
        OverlayMemory.set(ctx, true)
        assertTrue(OverlayMemory.takeRestore(ctx))
    }

    @Test fun aPanelThatStayedUpIsTrustedAgain() {
        OverlayMemory.set(ctx, true)
        assertTrue(OverlayMemory.takeRestore(ctx))
        OverlayMemory.set(ctx, true)
        OverlayMemory.proven(ctx)
        assertTrue(OverlayMemory.takeRestore(ctx))
    }

    @Test fun aClosedPanelStaysClosed() {
        OverlayMemory.set(ctx, true)
        OverlayMemory.set(ctx, false)
        assertFalse(OverlayMemory.takeRestore(ctx))
    }

    @Test fun theServiceTrustsItAfterTenSeconds() {
        var id = 0
        while (id < Thor.BOTTOM_DISPLAY) id = ShadowDisplayManager.addDisplay("w1240dp-h1080dp")
        fun startAndDie(upFor: Duration): Boolean {
            val service = Robolectric.buildService(ThorPanelService::class.java).create()
            service.get().onStartCommand(Intent(ctx, ThorPanelService::class.java).setAction(ThorPanelService.ACTION_START), 0, 1)
            shadowOf(Looper.getMainLooper()).idleFor(upFor)
            val shown = service.get().isPanelUp()
            // A dying process hides nothing, but this one has to clean up after itself without clearing the memory.
            val memory = ctx.createDeviceProtectedStorageContext().getSharedPreferences("voima_panel_overlay", Context.MODE_PRIVATE)
            val left = memory.all.toMap()
            service.destroy()
            shadowOf(Looper.getMainLooper()).idle()
            memory.edit().clear().apply { left.forEach { (k, v) -> putBoolean(k, v as Boolean) } }.commit()
            return shown
        }
        OverlayMemory.set(ctx, true)
        assertTrue("after an update", startAndDie(Duration.ofSeconds(1)))
        assertFalse("died right away", startAndDie(Duration.ofSeconds(1)))
        OverlayMemory.set(ctx, true)
        assertTrue(startAndDie(Duration.ofSeconds(11)))
        assertTrue("had been up long enough", startAndDie(Duration.ofSeconds(1)))
    }

    private fun ThorPanelService.isPanelUp(): Boolean {
        val host = ThorPanelService::class.java.getDeclaredField("overlayHost").apply { isAccessible = true }.get(this)
        return (host as fi.voima.thor.panel.overlay.PanelOverlayHost).isShowing
    }
}
