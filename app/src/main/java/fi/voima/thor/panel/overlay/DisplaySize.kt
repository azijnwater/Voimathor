package fi.voima.thor.panel.overlay

import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display

/** [display]'s size as it is turned now, or [fallback] when Android doesn't say. */
@Suppress("DEPRECATION")
internal fun realSize(display: Display, fallback: Pair<Int, Int>): Pair<Int, Int> = runCatching {
    val pt = Point()
    display.getRealSize(pt)
    if (pt.x > 0 && pt.y > 0) pt.x to pt.y else fallback
}.getOrDefault(fallback)

/**
 * Tells a window with a fixed size when its screen turns while the window is open: an upright app turns the bottom
 * screen when AYN's Force landscape is off. Main thread only; it listens between [start] and [stop].
 */
internal class DisplaySizeWatch(
    private val displays: DisplayManager?,
    private val displayId: Int,
    private val fallback: Pair<Int, Int>,
    private val onSize: (width: Int, height: Int) -> Unit,
) {
    private var size: Pair<Int, Int>? = null

    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) = Unit
        override fun onDisplayRemoved(id: Int) = Unit
        override fun onDisplayChanged(id: Int) {
            if (id != displayId || size == null) return
            val now = displays?.getDisplay(id)?.let { realSize(it, fallback) } ?: return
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
