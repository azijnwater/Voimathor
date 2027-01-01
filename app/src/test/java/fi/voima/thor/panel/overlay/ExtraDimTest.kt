package fi.voima.thor.panel.overlay

import android.content.Context
import android.graphics.Rect
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
import android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
import android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Thor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ExtraDimTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val failed = mutableListOf<Int>()
    private val host = ExtraDimHost(ctx, installSession = {}, onFailed = { failed += it })

    @Before fun addScreens() {
        var id = 0
        while (id < Thor.BOTTOM_DISPLAY) id = ShadowDisplayManager.addDisplay("w1240dp-h1080dp")
    }

    @After fun release() = host.release()

    /** Android 12 and later: an overlay lets touches through only with this type and a window alpha up to 0.8. */
    @Test fun touchesReachWhatIsUnderTheLayer() {
        for (display in listOf(Thor.TOP_DISPLAY, Thor.BOTTOM_DISPLAY)) {
            host.set(display, ExtraDim.DARKEST)
            val lp = host.paramsOf(display)!!
            assertEquals(TYPE_APPLICATION_OVERLAY, lp.type)
            assertTrue(lp.flags and FLAG_NOT_TOUCHABLE != 0 && lp.flags and FLAG_NOT_FOCUSABLE != 0)
            assertEquals(ExtraDim.DARKEST, lp.alpha, 0.001f)
        }
        val bottom = host.paramsOf(Thor.BOTTOM_DISPLAY)!!
        assertEquals(1240 to 1080, bottom.width to bottom.height)
        assertEquals(0, bottom.flags and FLAG_LAYOUT_NO_LIMITS)
        assertTrue(failed.isEmpty())
    }

    /** Voimathor's own window is on the bottom screen, and Android 13 hands that size to the whole process. */
    @Test @Config(qualifiers = "w1920dp-h1080dp-land-mdpi")
    fun theTopLayerKeepsItsOwnScreensBounds() {
        PoisonedConfiguration.bottomScreen(ctx).use {
            host.set(Thor.TOP_DISPLAY, 0.2f)
            assertEquals(Rect(0, 0, 1920, 1080), boundsOf(windowTitled(ExtraDimHost.TITLE)!!))
        }
    }

    @Test fun eachScreenHasItsOwnAndNothingStays() {
        host.set(Thor.TOP_DISPLAY, 0.2f)
        assertNull(host.paramsOf(Thor.BOTTOM_DISPLAY))
        host.set(Thor.TOP_DISPLAY, 0.4f)
        assertEquals(0.4f, host.paramsOf(Thor.TOP_DISPLAY)!!.alpha, 0.001f)
        host.set(Thor.TOP_DISPLAY, 0f)
        assertNull(host.paramsOf(Thor.TOP_DISPLAY))
        host.set(Thor.BOTTOM_DISPLAY, 0.2f)
        host.release()
        assertNull(host.paramsOf(Thor.BOTTOM_DISPLAY))
    }
}
