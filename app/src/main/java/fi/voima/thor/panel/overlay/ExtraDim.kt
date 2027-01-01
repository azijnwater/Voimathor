package fi.voima.thor.panel.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
import android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
import android.view.WindowManager.LayoutParams.MATCH_PARENT
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.theme.ThorMetrics
import kotlin.math.roundToInt

/** The Extra Dim tile's black layer, for a screen that has to be darker than Android's minimum. */
object ExtraDim {
    /** How dark the layer is. A player has to be able to read their way back, and Android blocks touches from 0.8. */
    const val DARKEST = 0.6f

    /** For our own windows on the bottom screen, which are above the layer. */
    fun cover(view: View, alpha: Float) {
        view.foreground = if (alpha > 0f) ColorDrawable(Color.argb((alpha * 255).roundToInt(), 0, 0, 0)) else null
    }
}

/**
 * A black, see-through window over a screen that is dimmed. It takes no touches and no focus, and it
 * goes with the process, so nothing is left when Voimathor stops. There is no window while a screen isn't dimmed.
 *
 * The type is `TYPE_APPLICATION_OVERLAY`, not the panel's 2021: Android lets touches through another app's window only when it
 * is of this type and its window alpha is at most 0.8. The black therefore sits in the window's alpha, not in the view's.
 *
 * Main thread only.
 */
class ExtraDimHost(
    private val context: Context,
    /** The session it installs keeps the layer out of screenshots, recordings and replay. */
    private val installSession: () -> Unit,
    private val onFailed: (displayId: Int) -> Unit,
) {
    private class Layer(val wm: WindowManager, val view: View, val lp: WindowManager.LayoutParams)

    private val displays = context.getSystemService(DisplayManager::class.java)
    private val layers = mutableMapOf<Int, Layer>()

    // The top layer fills its screen by itself.
    private val bottomSize = DisplaySizeWatch(displays, Thor.BOTTOM_DISPLAY, BOTTOM_SIZE) { w, h ->
        layers[Thor.BOTTOM_DISPLAY]?.let {
            it.lp.width = w
            it.lp.height = h
            update(it)
        }
    }

    internal fun paramsOf(displayId: Int): WindowManager.LayoutParams? = layers[displayId]?.lp

    fun set(displayId: Int, alpha: Float) {
        if (alpha <= 0f) return remove(displayId)
        val allowed = minOf(alpha, touchesPassUpTo())
        val layer = layers[displayId] ?: return add(displayId, allowed)
        if (layer.lp.alpha == allowed) return
        layer.lp.alpha = allowed
        update(layer)
    }

    fun release() = layers.keys.toList().forEach(::remove)

    private fun add(displayId: Int, alpha: Float) {
        val display = displays?.getDisplay(displayId) ?: return onFailed(displayId)
        val on = context.createDisplayContext(display)
        val wm = on.getSystemService(WindowManager::class.java) ?: return onFailed(displayId)
        installSession()
        val size = realSize(display, BOTTOM_SIZE)
        val lp = layoutParams(displayId, size).also { it.alpha = alpha }
        // Only a window context always has its own screen's bounds, and the top layer takes its size from those.
        val view = View(on.createWindowContext(lp.type, null)).apply { setBackgroundColor(Color.BLACK) }
        runCatching { wm.addView(view, lp) }.onFailure {
            Log.w(TAG, "Dimming display $displayId failed", it)
            return onFailed(displayId)
        }
        layers[displayId] = Layer(wm, view, lp)
        if (displayId == Thor.BOTTOM_DISPLAY) bottomSize.start(size)
    }

    private fun update(layer: Layer) {
        runCatching { layer.wm.updateViewLayout(layer.view, layer.lp) }
    }

    private fun remove(displayId: Int) {
        val layer = layers.remove(displayId) ?: return
        if (displayId == Thor.BOTTOM_DISPLAY) bottomSize.stop()
        runCatching { layer.wm.removeViewImmediate(layer.view) }
    }

    /** Android's own limit, in case the firmware has a lower one. */
    private fun touchesPassUpTo(): Float =
        runCatching { context.getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch }.getOrDefault(ExtraDim.DARKEST)

    companion object {
        private const val TAG = "ExtraDimHost"
        const val TITLE = "Voimathor dim"
        private val BOTTOM_SIZE = ThorMetrics.THOR_BOTTOM_WIDTH_PX to ThorMetrics.THOR_BOTTOM_HEIGHT_PX

        internal fun layoutParams(displayId: Int, size: Pair<Int, Int>): WindowManager.LayoutParams {
            val top = displayId == Thor.TOP_DISPLAY
            // With FLAG_LAYOUT_NO_LIMITS the bottom screen's window would get the top one's width.
            val flags = FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCHABLE or FLAG_LAYOUT_IN_SCREEN or (if (top) FLAG_LAYOUT_NO_LIMITS else 0)
            return WindowManager.LayoutParams(
                if (top) MATCH_PARENT else size.first,
                if (top) MATCH_PARENT else size.second,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                flags,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.CENTER
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                title = TITLE
            }
        }
    }
}
