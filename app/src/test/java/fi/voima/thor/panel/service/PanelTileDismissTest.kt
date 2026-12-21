package fi.voima.thor.panel.service

import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.model.PanelTile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper

/** Tile actions keep the panel open; only a capture of the bottom screen steps it aside, and only for that moment. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelTileDismissTest {
    private val runtime = PanelRuntime.get(ApplicationProvider.getApplicationContext())
    private val dismissed = mutableListOf<Boolean>()
    private val started = mutableListOf<Int>()

    private var nextGen = 0L

    @Before fun hook() {
        runtime.onRequestDismissOverlay = { dismissed += it }
        runtime.onRequestReserveScreenRecord = { ++nextGen }
        runtime.onRequestStartScreenRecord = { _, target, _, _ -> started += target }
        runtime.onOverlayVisibilityChanged(true)
    }

    @After fun unhook() {
        runtime.onOverlayVisibilityChanged(false)
        runtime.onRequestDismissOverlay = null
        runtime.onRequestReserveScreenRecord = null
        runtime.onRequestStartScreenRecord = null
    }

    @Test fun clearAllTasksAndSwapScreensLeaveThePanelOpen() {
        runtime.callbacks.onQuickTileClick(PanelTile.CLEAR_ALL_TASKS)
        runtime.callbacks.onQuickTileClick(PanelTile.SWAP_SCREENS)
        assertEquals(emptyList<Boolean>(), dismissed)
    }

    @Test fun aTopScreenScreenshotLeavesThePanelOpen() {
        runtime.screenshotTargetMode = 0
        runtime.callbacks.onQuickTileClick(PanelTile.SCREENSHOT)
        assertEquals(emptyList<Boolean>(), dismissed)
    }

    @Test fun aBottomScreenScreenshotHidesThePanelOnlyForTheCapture() {
        runtime.screenshotTargetMode = 1
        runtime.callbacks.onQuickTileClick(PanelTile.SCREENSHOT)
        assertEquals("hidden at once, without the slide", listOf(true), dismissed)
    }

    @Test fun recordingTheTopScreenLeavesThePanelOpenAndTheBottomScreenClosesIt() {
        runtime.callbacks.onStartScreenRecord(0)
        assertEquals(emptyList<Boolean>(), dismissed)
        assertEquals(listOf(0), started)
        runtime.callbacks.onStartScreenRecord(1)
        assertEquals(listOf(false), dismissed)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(PanelRuntime.CAPTURE_HIDE_DELAY_MS))
        assertEquals(listOf(0, 1), started)
    }
}
