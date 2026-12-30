package fi.voima.thor.panel.overlay

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Looper
import android.view.Surface
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Thor
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w1920dp-h1080dp-land-mdpi")
class DisplaySizeTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val displays = app.getSystemService(DisplayManager::class.java)
    private val top get() = displays.getDisplay(Thor.TOP_DISPLAY)

    @Test fun theSizeComesFromThePanelAndHowItIsTurned() {
        setTopPanel()
        PoisonedConfiguration.bottomScreen(app).use {
            assertEquals(1240 to 1080, realSize(top, 0 to 0))
            val sizes = listOf(Surface.ROTATION_0, Surface.ROTATION_90, Surface.ROTATION_180, Surface.ROTATION_270).map { turn ->
                physicalSize(top.also { shadowOf(it).setRotation(turn) }, 0 to 0)
            }
            assertEquals(listOf(1080 to 1920, 1920 to 1080, 1080 to 1920, 1920 to 1080), sizes)
        }
    }

    @Test fun withoutAPanelSizeAndroidsAnswerCounts() {
        setTopPanel(0, 0)
        assertEquals(realSize(top, 0 to 0), physicalSize(top, 0 to 0))
    }

    @Test fun theWatchTellsOnlyOfARealTurnAndOnlyUntilItStops() {
        val told = mutableListOf<Pair<Int, Int>>()
        val watch = DisplaySizeWatch(displays, Thor.TOP_DISPLAY, 0 to 0, ::physicalSize) { w, h -> told += w to h }
        fun hear() = shadowOf(Looper.getMainLooper()).idle()
        fun turn(qualifiers: String) {
            ShadowDisplayManager.changeDisplay(Thor.TOP_DISPLAY, qualifiers)
            setTopPanel()
            hear()
        }
        setTopPanel()
        assertEquals(1920 to 1080, physicalSize(top, 0 to 0))
        watch.start(1920 to 1080)
        PoisonedConfiguration.bottomScreen(app).use {
            setTopPanel()
            hear()
        }
        assertEquals("the app's own configuration is no turn", emptyList<Pair<Int, Int>>(), told)
        turn("w1080dp-h1920dp-port-mdpi")
        assertEquals(1080 to 1920, told.last())
        watch.stop()
        told.clear()
        turn("w1920dp-h1080dp-land-mdpi")
        assertEquals(emptyList<Pair<Int, Int>>(), told)
    }
}
