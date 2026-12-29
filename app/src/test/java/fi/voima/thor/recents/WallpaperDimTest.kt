package fi.voima.thor.recents

import fi.voima.thor.panel.root.WallpaperDimBridge
import fi.voima.thor.panel.root.WatchdogPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperDimTest {
    private var liveDim = 0.0f
    private var savedDim = WallpaperDim.NONE
    private var showsWallpaper: Boolean? = false
    private val props = mutableMapOf<String, String>()
    private val writes = mutableListOf<Float>()

    private fun make() = WallpaperDim(
        scope = CoroutineScope(Dispatchers.Unconfined),
        readLive = { liveDim },
        writeQuiet = { liveDim = it; writes += it; true },
        homeShowsWallpaper = { showsWallpaper },
        readSaved = { savedDim },
        writeSaved = { savedDim = it },
        setProp = { k, v -> props[k] = v },
    )

    @Test fun dimsOnceForOpaqueHomeStaysDimmedAcrossRestartsAndRestoresWhenOff() {
        val d = make()
        d.setEnabled(true)
        d.reconcileBlocking()
        assertEquals(1.0f, liveDim, 0.001f)
        assertEquals(0.0f, savedDim, 0.001f)
        assertEquals("0.000", props[WatchdogPolicy.WALLPAPER_DIM_PROP])
        assertEquals(listOf(1.0f), writes)

        // Simulated restart of Voimathor with replace-recents still on: stays dimmed with ZERO extra writes.
        val afterRestart = make()
        afterRestart.setEnabled(true)
        afterRestart.reconcileBlocking()
        assertEquals(1.0f, liveDim, 0.001f)
        assertEquals(listOf(1.0f), writes)

        // Turning replace-recents off restores quietly to saved 0.0.
        afterRestart.setEnabled(false)
        afterRestart.reconcileBlocking()
        assertEquals(0.0f, liveDim, 0.001f)
        assertEquals(WallpaperDim.NONE, savedDim, 0.001f)
        assertEquals("", props[WatchdogPolicy.WALLPAPER_DIM_PROP])
    }

    @Test fun neverDimsWhenHomeAppShowsWallpaper() {
        showsWallpaper = true
        val d = make()
        d.setEnabled(true)
        d.reconcileBlocking()
        assertEquals(0.0f, liveDim, 0.001f)
        assertEquals(emptyList<Float>(), writes)
    }

    @Test fun parsesFlagShowWallpaperFromDumpsysWindow() {
        val cocoon = """
            Window #13 Window{43db26f u0 rip.moth.cocoonshell/rip.moth.cocoonshell.MainActivity}:
              mDisplayId=0 rootTaskId=45 package=rip.moth.cocoonshell appop=NONE
              mAttrs={(0,0)(fillxfill) ty=BASE_APPLICATION
                fl=LAYOUT_IN_SCREEN LAYOUT_NO_LIMITS FULLSCREEN}
        """.trimIndent()
        val stock = """
            Window #14 Window{999 u0 com.android.launcher3/com.android.launcher3.Launcher}:
              mDisplayId=0 rootTaskId=1 package=com.android.launcher3 appop=NONE
              mAttrs={(0,0)(fillxfill) ty=BASE_APPLICATION
                fl=LAYOUT_IN_SCREEN SHOW_WALLPAPER}
        """.trimIndent()
        assertEquals(false, WallpaperDimBridge.parseHomeShowsWallpaper(cocoon, "rip.moth.cocoonshell"))
        assertEquals(true, WallpaperDimBridge.parseHomeShowsWallpaper(stock, "com.android.launcher3"))
        assertNull(WallpaperDimBridge.parseHomeShowsWallpaper(cocoon, "com.other.launcher"))
    }
}
