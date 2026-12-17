package fi.voima.thor.panel.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import fi.voima.thor.core.Thor
import androidx.compose.ui.graphics.toArgb
import fi.voima.thor.panel.ui.ThorPanelUiState
import fi.voima.thor.panel.root.PanelPrivilegedBridge
import fi.voima.thor.panel.theme.ThorMetrics
import kotlin.math.roundToInt

/**
 * Custom bottom toast window.
 *
 * - Shown on Display 4, or falls back to Display 0 when the bottom screen is blanked (Mode 1).
 * - Stock background `#CC272727`, corner radius `30.75 × normalizedDensity` px, text `#FFFFFFFF` at
 *   `21.5 × normalizedDensity` px, padding `30.75 × normalizedDensity` H × `15.4 × normalizedDensity` V,
 *   vertical offset `y = round(123 × normalizedDensity)` px.
 * - Auto-dismisses after `2200 ms`; showing a new toast immediately dismisses any active toast.
 */
class PanelToastHost(
    private val context: Context,
    private val bridge: PanelPrivilegedBridge,
    private val panelState: () -> ThorPanelUiState,
    private val isBottomBlanked: () -> Boolean,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val displayManager = context.applicationContext.getSystemService(DisplayManager::class.java)

    private var activeWm: WindowManager? = null
    private var activeView: View? = null

    private val dismissRunnable = Runnable { dismissInternal() }

    fun show(message: String) {
        val text = message.trim()
        if (text.isEmpty()) return

        runOnMain {
            dismissInternal()

            val targetDisplayId = if (isBottomBlanked()) Thor.TOP_DISPLAY else Thor.BOTTOM_DISPLAY
            val display = displayManager?.getDisplay(targetDisplayId)
                ?: displayManager?.getDisplay(Thor.TOP_DISPLAY)
                ?: return@runOnMain

            val displayContext = context.applicationContext.createDisplayContext(display)
            val wm = displayContext.getSystemService(WindowManager::class.java) ?: return@runOnMain

            val (w, h) = resolveDisplayRealSize(display, targetDisplayId)
            val normalizedDensity = ThorMetrics.normalizedDensity(w, h)
            val lp = buildToastLayoutParams(
                normalizedDensity = normalizedDensity,
                windowType = TYPE_BOOT_PROGRESS,
            )

            val padH = (PADDING_H_FACTOR * normalizedDensity).roundToInt()
            val padV = (PADDING_V_FACTOR * normalizedDensity).roundToInt()
            val radiusPx = CORNER_RADIUS_FACTOR * normalizedDensity
            val textSizePx = TEXT_SIZE_FACTOR * normalizedDensity

            val state = panelState()
            val tv = TextView(displayContext).apply {
                this.text = text
                setTextColor(state.palette.toastText.toArgb())
                gravity = Gravity.CENTER
                maxWidth = w - 2 * padH
                setTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx)
                setPadding(padH, padV, padH, padV)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    setColor(state.palette.toastBackground(state.cardTransparencyPercent).toArgb())
                    cornerRadius = radiusPx
                }
            }

            bridge.installWindowSessionProxy()
            val attached = attachPreferringPrivilegedType(wm, tv, lp, TAG, "Panel toast")
            if (!attached) return@runOnMain

            activeWm = wm
            activeView = tv
            mainHandler.postDelayed(dismissRunnable, AUTO_DISMISS_MS)
        }
    }

    fun dismiss() {
        runOnMain { dismissInternal() }
    }

    private fun dismissInternal() {
        mainHandler.removeCallbacks(dismissRunnable)
        val wm = activeWm
        val view = activeView
        activeWm = null
        activeView = null
        if (wm != null && view != null) {
            runCatching { wm.removeViewImmediate(view) }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveDisplayRealSize(display: Display, displayId: Int): Pair<Int, Int> {
        val pt = Point()
        val fallback = if (displayId == Thor.TOP_DISPLAY) {
            ScreenBlankingHost.TOP_WIDTH_PX to ScreenBlankingHost.TOP_HEIGHT_PX
        } else {
            ThorMetrics.THOR_BOTTOM_WIDTH_PX to ThorMetrics.THOR_BOTTOM_HEIGHT_PX
        }
        return runCatching {
            display.getRealSize(pt)
            if (pt.x > 0 && pt.y > 0) pt.x to pt.y else fallback
        }.getOrDefault(fallback)
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    companion object {
        private const val TAG = "PanelToastHost"

        const val TYPE_BOOT_PROGRESS: Int = 2021
        const val AUTO_DISMISS_MS: Long = 2_200L

        const val Y_OFFSET_FACTOR: Float = 123f
        const val CORNER_RADIUS_FACTOR: Float = 30.75f
        const val TEXT_SIZE_FACTOR: Float = 21.5f
        const val PADDING_H_FACTOR: Float = 30.75f
        const val PADDING_V_FACTOR: Float = 15.4f

        fun buildToastLayoutParams(
            normalizedDensity: Float = 1.5f,
            windowType: Int = TYPE_BOOT_PROGRESS,
        ): WindowManager.LayoutParams {
            return WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = (Y_OFFSET_FACTOR * normalizedDensity).roundToInt()
                title = "VoimathorPanelToast"
            }
        }
    }
}
