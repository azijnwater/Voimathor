package fi.voima.thor.replay.capture

import android.graphics.Rect
import android.os.IBinder
import android.view.Surface
import android.view.SurfaceControl

/** The AVC encoder and a SurfaceControl virtual display mirroring the top screen (hidden APIs, reached by reflection). */
object AndroidVideoPlatform : VideoPlatform<Surface> {
    private const val TOP_SCREEN = 0

    private class Screen(val layerStack: Int, val width: Int, val height: Int)

    override fun openEncoder(width: Int, height: Int, fps: Int, bitRate: Int) = openAvc(width, height, fps, bitRate)

    override fun mirror(surface: Surface, width: Int, height: Int): Mirror? {
        val screen = topScreen()
        val sc = SurfaceControl::class.java
        // Not secure: FLAG_SECURE layers stay black in the clip.
        val token = runCatching {
            sc.getMethod("createDisplay", String::class.java, Boolean::class.javaPrimitiveType).invoke(null, "voima-replay", false) as IBinder
        }.getOrElse { captureLog("virtual display was not created", it); return null }
        val mirror = Mirror { runCatching { sc.getMethod("destroyDisplay", IBinder::class.java).invoke(null, token) } }
        try {
            val tx = SurfaceControl.Transaction()
            try {
                val t = tx.javaClass
                t.getMethod("setDisplaySurface", IBinder::class.java, Surface::class.java).invoke(tx, token, surface)
                t.getMethod("setDisplayProjection", IBinder::class.java, Int::class.javaPrimitiveType, Rect::class.java, Rect::class.java)
                    .invoke(tx, token, 0, Rect(0, 0, screen.width, screen.height), Rect(0, 0, width, height))
                t.getMethod("setDisplayLayerStack", IBinder::class.java, Int::class.javaPrimitiveType).invoke(tx, token, screen.layerStack)
                tx.apply()
            } finally {
                tx.close()
            }
        } catch (t: Exception) {
            captureLog("virtual display was not configured", t)
            mirror.destroy()
            return null
        }
        return mirror
    }

    private fun topScreen(): Screen = runCatching {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "display") as IBinder
        val dm = Class.forName("android.hardware.display.IDisplayManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        val info = Class.forName("android.hardware.display.IDisplayManager")
            .getMethod("getDisplayInfo", Int::class.javaPrimitiveType).invoke(dm, TOP_SCREEN)!!
        val c = info.javaClass
        Screen(c.getField("layerStack").getInt(info), c.getField("logicalWidth").getInt(info), c.getField("logicalHeight").getInt(info))
    }.getOrElse {
        captureLog("no display info for the top screen; assuming layer stack 0 at 1920x1080", it)
        Screen(0, 1920, 1080)
    }
}
