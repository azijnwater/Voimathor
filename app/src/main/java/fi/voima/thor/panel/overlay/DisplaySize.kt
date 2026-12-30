package fi.voima.thor.panel.overlay

import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Surface

/** [display]'s size as it is turned now, or [fallback] when Android doesn't say. */
@Suppress("DEPRECATION")
internal fun realSize(display: Display, fallback: Pair<Int, Int>): Pair<Int, Int> = runCatching {
    val pt = Point()
    display.getRealSize(pt)
    if (pt.x > 0 && pt.y > 0) pt.x to pt.y else fallback
}.getOrDefault(fallback)

/**
 * [display]'s size as it is turned now, from the panel itself. [realSize] can be the other screen's: on Android 13 the top
 * screen shares the app's own configuration, which has the size of the screen that Voimathor's activity or keyboard is on.
 */
internal fun physicalSize(display: Display, fallback: Pair<Int, Int>): Pair<Int, Int> {
    val (w, h) = runCatching { display.mode.run { physicalWidth to physicalHeight } }.getOrDefault(0 to 0)
    if (w <= 0 || h <= 0) return realSize(display, fallback)
    val onItsSide = display.rotation == Surface.ROTATION_90 || display.rotation == Surface.ROTATION_270
    return if (onItsSide) h to w else w to h
}

/**
 * Tells a window with a fixed size when its screen turns while the window is open: an upright app turns the bottom
 * screen when AYN's Force landscape is off. Main thread only; it listens between [start] and [stop].
 */
internal class DisplaySizeWatch(
    private val displays: DisplayManager?,
    private val displayId: Int,
    private val fallback: Pair<Int, Int>,
    private val sizeOf: (Display, Pair<Int, Int>) -> Pair<Int, Int> = ::realSize,
    private val onSize: (width: Int, height: Int) -> Unit,
) {
    private var size: Pair<Int, Int>? = null

    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) = Unit
        override fun onDisplayRemoved(id: Int) = Unit
        override fun onDisplayChanged(id: Int) {
            if (id != displayId || size == null) return
            val now = displays?.getDisplay(id)?.let { sizeOf(it, fallback) } ?: return
            if (now == size) return
            size = now
            onSize(now.first, now.second)
        }
    }

    /** [now] is the size the window was made with. */
    fun start(now: Pair<Int, Int>) {
        if (size == null) displays?.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        size = now
    }

    fun stop() {
        if (size == null) return
        size = null
        displays?.unregisterDisplayListener(listener)
    }
}
