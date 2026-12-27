package fi.voima.thor.panel.service

import android.content.Context
import android.os.Looper
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.panel.controls.ScreenshotTarget
import fi.voima.thor.panel.controls.ThorSystemControls
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A capture of the bottom screen closes the panel for a moment and opens it again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ScreenshotReshowTest {
    private val runtime = PanelRuntime.get(ApplicationProvider.getApplicationContext<Context>())
    private var closed = 0
    private var reopened = 0

    @Before fun openPanel() {
        runtime.screenshotTargetMode = ScreenshotTarget.BOTTOM.value
        runtime.onRequestDismissOverlay = { closed++; runtime.onOverlayVisibilityChanged(false) }
        runtime.onRequestReshowOverlay = { reopened++; runtime.onOverlayVisibilityChanged(true) }
        runtime.onOverlayVisibilityChanged(true)
    }

    @After fun release() {
        runtime.onOverlayVisibilityChanged(false)
        runtime.onRequestDismissOverlay = null
        runtime.onRequestReshowOverlay = null
    }

    /** Past the delay before a capture, then the captures themselves, then what they post back. */
    private fun finishCaptures() {
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(PanelRuntime.CAPTURE_HIDE_DELAY_MS + 50, TimeUnit.MILLISECONDS)
        val done = CountDownLatch(1)
        runtime.prefs.writeAsync(done::countDown)
        assertTrue(done.await(20, TimeUnit.SECONDS))
        main.idle()
    }

    @Test fun aSecondScreenshotDoesNotKeepThePanelClosed() {
        runtime.takeScreenshot()
        runtime.takeScreenshot()
        finishCaptures()
        assertEquals("the second finds it closed already", 1, closed)
        assertEquals(1, reopened)
    }

    private fun displayMode(mode: Int) {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        Settings.System.putInt(resolver, ThorSystemControls.KEY_DUAL_SCREEN_DISPLAY_MODE, mode)
        runtime.controls.refreshDisplayAndBrightness()
    }

    /** Only a capture of the bottom screen makes the panel step aside. */
    @Test fun theShortcutTakesTheScreenThatIsOn() {
        runtime.screenshotTargetMode = ScreenshotTarget.ASK.value
        try {
            runtime.takeScreenshot()
            finishCaptures()
            assertEquals("both on: the top one", 0, closed)

            displayMode(ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY)
            runtime.takeScreenshot()
            finishCaptures()
            assertEquals("only the bottom one on", 1, closed)
        } finally {
            displayMode(ThorSystemControls.DISPLAY_MODE_DUAL)
        }
    }

    /** Recent apps closes the panel first and brings it back when it can't open, which a slow root says seconds later. */
    private fun recentsFail(meanwhile: () -> Unit) {
        val before = RootClient.shared.transport
        val answer = CountDownLatch(1)
        RootClient.shared.transport = RootTransport { answer.await(10, TimeUnit.SECONDS); throw IllegalStateException("root failed") }
        try {
            runtime.callbacks.onTasksClick()
            meanwhile()
            answer.countDown()
            finishCaptures()
        } finally {
            RootClient.shared.transport = before
        }
        assertEquals(1, closed)
    }

    @Test fun recentAppsThatDoNotOpenBringThePanelBack() {
        recentsFail {}
        assertEquals(1, reopened)
    }

    @Test fun recentAppsThatFailAfterTheScreenWentOffDoNot() {
        recentsFail { runtime.cancelPendingScreenshotReshow() }
        assertEquals(0, reopened)
    }

    @Test fun theScreenGoingOffKeepsItClosed() {
        runtime.takeScreenshot()
        runtime.cancelPendingScreenshotReshow()
        finishCaptures()
        assertEquals(0, reopened)
    }
}
