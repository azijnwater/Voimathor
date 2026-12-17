package fi.voima.thor.panel.service

import android.graphics.PixelFormat
import android.view.Gravity
import android.view.WindowManager
import fi.voima.thor.panel.overlay.PanelOverlayHost
import fi.voima.thor.panel.overlay.PanelToastHost
import fi.voima.thor.panel.overlay.ScreenBlankingHost
import fi.voima.thor.panel.root.PanelWorkerMain
import fi.voima.thor.panel.theme.ThorMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelOverlayHostParamsTest {

    @Test
    @Suppress("DEPRECATION")
    fun overlayParamsUseExactDisplay4PixelsNotFocusableAndNeverLayoutNoLimits() {
        val lp = PanelOverlayHost.buildOverlayLayoutParams(
            widthPx = ThorMetrics.THOR_BOTTOM_WIDTH_PX,
            heightPx = ThorMetrics.THOR_BOTTOM_HEIGHT_PX,
            windowType = PanelOverlayHost.TYPE_BOOT_PROGRESS,
            blurRadiusPx = 0,
            animatingBlurIn = false,
        )

        assertEquals(1240, lp.width)
        assertEquals(1080, lp.height)
        assertEquals(2021, lp.type)
        assertEquals(PixelFormat.TRANSLUCENT, lp.format)
        assertEquals(Gravity.CENTER, lp.gravity)
        assertEquals(0, lp.fitInsetsTypes)
        assertEquals(
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES,
            lp.layoutInDisplayCutoutMode,
        )
        assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING, lp.softInputMode)

        assertTrue((lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0)
        assertFalse((lp.flags and WindowManager.LayoutParams.FLAG_LOCAL_FOCUS_MODE) != 0)
        assertTrue((lp.flags and WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN) != 0)
        assertTrue((lp.flags and WindowManager.LayoutParams.FLAG_FULLSCREEN) != 0)
        assertTrue((lp.flags and WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS) != 0)
        assertTrue((lp.flags and WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM) != 0)
        // CRITICAL: FLAG_LAYOUT_NO_LIMITS must NEVER be set on Display 4 overlay.
        assertFalse((lp.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS) != 0)

        // Blur == 0 -> blur & dim flags cleared, dimAmount == 0f.
        assertFalse((lp.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND) != 0)
        assertFalse((lp.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0)
        assertEquals(0, lp.blurBehindRadius)
        assertEquals(0f, lp.dimAmount, 0.0001f)
    }

    @Test
    fun overlayParamsEnableBlurAndDimKeepAliveWhenBlurPositiveOrAnimatingIn() {
        val lpWithBlur = PanelOverlayHost.buildOverlayLayoutParams(
            blurRadiusPx = 45,
            animatingBlurIn = false,
        )
        assertTrue((lpWithBlur.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND) != 0)
        assertTrue((lpWithBlur.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0)
        assertEquals(45, lpWithBlur.blurBehindRadius)
        assertEquals(0.004f, lpWithBlur.dimAmount, 0.0001f)

        // Clearing blur back to 0 clears both flags and resets dimAmount.
        PanelOverlayHost.applyBlurToLayoutParams(lpWithBlur, blurRadiusPx = 0, animatingBlurIn = false)
        assertFalse((lpWithBlur.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND) != 0)
        assertFalse((lpWithBlur.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0)
        assertEquals(0, lpWithBlur.blurBehindRadius)
        assertEquals(0f, lpWithBlur.dimAmount, 0.0001f)

        // Animating blur in from 0 keeps dimAmount = 0.004f attached.
        PanelOverlayHost.applyBlurToLayoutParams(lpWithBlur, blurRadiusPx = 0, animatingBlurIn = true)
        assertTrue((lpWithBlur.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND) != 0)
        assertTrue((lpWithBlur.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0)
        assertEquals(0.004f, lpWithBlur.dimAmount, 0.0001f)
    }

    @Test
    fun blankingParamsMatchTopAndBottomDisplayConstraints() {
        val topLp = ScreenBlankingHost.buildTopBlankingLayoutParams()
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, topLp.width)
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, topLp.height)
        assertTrue((topLp.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS) != 0)
        assertFalse((topLp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0)
        assertFalse((topLp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL) != 0)
        assertEquals(ScreenBlankingHost.TITLE_TOP_BLANK, topLp.title)

        val bottomLp = ScreenBlankingHost.buildBottomBlankingLayoutParams()
        assertEquals(1240, bottomLp.width)
        assertEquals(1080, bottomLp.height)
        assertFalse((bottomLp.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS) != 0)
        assertFalse((bottomLp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0)
        assertFalse((bottomLp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL) != 0)
        assertEquals(ScreenBlankingHost.TITLE_BOTTOM_BLANK, bottomLp.title)
    }

    @Test
    fun workerCoverMarksTrustedOverlaySoTouchesReachBlankingCover() {
        val lp = WindowManager.LayoutParams()
        PanelWorkerMain.applyTrustedOverlay(lp)
        val privateFlags = WindowManager.LayoutParams::class.java.getField("privateFlags").getInt(lp)
        assertTrue((privateFlags and 0x20000000) != 0)
    }

    @Test
    fun toastParamsMatchThorVisualMetrics() {
        val lp = PanelToastHost.buildToastLayoutParams(normalizedDensity = 1.5f)
        assertEquals(WindowManager.LayoutParams.WRAP_CONTENT, lp.width)
        assertEquals(WindowManager.LayoutParams.WRAP_CONTENT, lp.height)
        assertEquals(2021, lp.type)
        assertEquals(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, lp.gravity)
        assertEquals(185, lp.y)
        assertTrue((lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0)
        assertTrue((lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0)
    }
}
