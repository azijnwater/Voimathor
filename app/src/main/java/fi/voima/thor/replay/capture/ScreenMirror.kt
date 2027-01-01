package fi.voima.thor.replay.capture

import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Surface
import android.view.SurfaceControl
import fi.voima.thor.core.Thor

/** Where a [width] x [height] screen goes in an [outWidth] x [outHeight] picture: as large as it fits, in the middle. */
internal data class Fit(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    companion object {
        fun of(width: Int, height: Int, outWidth: Int, outHeight: Int): Fit {
            val wide = width.toLong() * outHeight >= height.toLong() * outWidth
            val w = if (wide) outWidth else (outHeight.toLong() * width / height).toInt()
            val h = if (wide) (outWidth.toLong() * height / width).toInt() else outHeight
            // A picture that all but fills the frame fills it: rounding would leave a black line.
            val fw = if (outWidth - w <= SLACK) outWidth else w
            val fh = if (outHeight - h <= SLACK) outHeight else h
            val x = (outWidth - fw) / 2
            val y = (outHeight - fh) / 2
            return Fit(x, y, x + fw, y + fh)
        }

        private const val SLACK = 4
    }
}

/**
 * A SurfaceControl virtual display that draws one of the Thor's screens into a surface, for the root processes that
 * record (hidden APIs, reached by reflection). When the screen turns, the picture follows it: an upright screen goes in
 * the middle with black at the sides.
 */
internal class ScreenMirror private constructor(
    private val token: IBinder,
    private val displayId: Int,
    private val outWidth: Int,
    private val outHeight: Int,
) : Mirror {
    private data class Screen(val layerStack: Int, val width: Int, val height: Int)

    private var shown: Screen? = null
    private var destroyed = false

    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) = Unit
        override fun onDisplayRemoved(id: Int) = Unit
        override fun onDisplayChanged(id: Int) {
            if (id == displayId) runCatching { follow() }.onFailure { captureLog("the recording did not follow the screen", it) }
        }
    }

    @Synchronized private fun start(surface: Surface) {
        val screen = read(displayId) ?: fallback(displayId)
        apply(screen) { tx ->
            tx.javaClass.getMethod("setDisplaySurface", IBinder::class.java, Surface::class.java).invoke(tx, token, surface)
            tx.javaClass.getMethod("setDisplayLayerStack", IBinder::class.java, Int::class.javaPrimitiveType)
                .invoke(tx, token, screen.layerStack)
        }
        // Without it the recording still works; it only doesn't follow a turn.
        runCatching {
            global("registerDisplayListener", DisplayManager.DisplayListener::class.java, Handler::class.java, Long::class.javaPrimitiveType!!)
                .let { (dm, m) -> m.invoke(dm, listener, Handler(Looper.getMainLooper()), EVENT_FLAG_DISPLAY_CHANGED) }
        }.onFailure { captureLog("not told when the screen turns", it) }
    }

    @Synchronized private fun follow() {
        if (destroyed) return
        val screen = read(displayId) ?: return
        if (screen.width != shown?.width || screen.height != shown?.height) apply(screen) { }
    }

    private fun apply(screen: Screen, first: (SurfaceControl.Transaction) -> Unit) {
        val tx = SurfaceControl.Transaction()
        try {
            first(tx)
            val fit = Fit.of(screen.width, screen.height, outWidth, outHeight)
            tx.javaClass.getMethod(
                "setDisplayProjection", IBinder::class.java, Int::class.javaPrimitiveType, Rect::class.java, Rect::class.java,
            ).invoke(tx, token, 0, Rect(0, 0, screen.width, screen.height), Rect(fit.left, fit.top, fit.right, fit.bottom))
            tx.apply()
        } finally {
            tx.close()
        }
        shown = screen
    }

    @Synchronized override fun destroy() {
        if (destroyed) return
        destroyed = true
        runCatching {
            global("unregisterDisplayListener", DisplayManager.DisplayListener::class.java).let { (dm, m) -> m.invoke(dm, listener) }
        }
        runCatching { SurfaceControl::class.java.getMethod("destroyDisplay", IBinder::class.java).invoke(null, token) }
    }

    companion object {
        /** android.hardware.display.DisplayManager.EVENT_FLAG_DISPLAY_CHANGED */
        private const val EVENT_FLAG_DISPLAY_CHANGED = 1L shl 2

        /** [displayId] drawn into [surface], or null after cleaning up. */
        fun open(name: String, displayId: Int, surface: Surface, outWidth: Int, outHeight: Int): ScreenMirror? {
            loadBufferLibraries()
            // Not secure: FLAG_SECURE layers stay black in the clip.
            val token = runCatching {
                SurfaceControl::class.java.getMethod("createDisplay", String::class.java, Boolean::class.javaPrimitiveType)
                    .invoke(null, name, false) as IBinder
            }.getOrElse { captureLog("virtual display was not created", it); return null }
            val mirror = ScreenMirror(token, displayId, outWidth, outHeight)
            return try {
                mirror.start(surface)
                mirror
            } catch (t: Exception) {
                captureLog("virtual display was not configured", t)
                mirror.destroy()
                null
            }
        }

        /**
         * A process loads the graphics allocator with its first buffer, 34 ms on the small cores. SurfaceFlinger asks for that
         * buffer while it draws, so without this the game stands still that long when a recording starts.
         */
        private fun loadBufferLibraries() {
            runCatching {
                HardwareBuffer.create(16, 16, HardwareBuffer.RGBA_8888, 1, HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_VIDEO_ENCODE).close()
            }.onFailure { captureLog("no buffer made beforehand", it) }
        }

        private fun global(method: String, vararg types: Class<*>): Pair<Any, java.lang.reflect.Method> {
            val c = Class.forName("android.hardware.display.DisplayManagerGlobal")
            return c.getMethod("getInstance").invoke(null)!! to c.getMethod(method, *types)
        }

        private fun read(displayId: Int): Screen? = runCatching {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "display") as IBinder
            val dm = Class.forName("android.hardware.display.IDisplayManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            val info = Class.forName("android.hardware.display.IDisplayManager")
                .getMethod("getDisplayInfo", Int::class.javaPrimitiveType).invoke(dm, displayId)!!
            val c = info.javaClass
            Screen(c.getField("layerStack").getInt(info), c.getField("logicalWidth").getInt(info), c.getField("logicalHeight").getInt(info))
        }.onFailure { captureLog("no display info for screen $displayId", it) }.getOrNull()?.takeIf { it.width > 0 && it.height > 0 }

        /** The Thor's own screens, for when Android doesn't say. */
        private fun fallback(displayId: Int) =
            if (displayId == Thor.BOTTOM_DISPLAY) Screen(Thor.BOTTOM_DISPLAY, 1240, 1080) else Screen(0, 1920, 1080)
    }
}
