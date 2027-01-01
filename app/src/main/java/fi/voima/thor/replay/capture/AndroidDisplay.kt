package fi.voima.thor.replay.capture

import android.os.Process
import android.view.Surface
import fi.voima.thor.core.Thor
import java.io.File

/** The AVC encoder and a [ScreenMirror] of the top screen. */
object AndroidVideoPlatform : VideoPlatform<Surface> {
    override fun openEncoder(width: Int, height: Int, fps: Int, bitRate: Int) = openAvc(width, height, fps, bitRate)

    override fun mirror(surface: Surface, width: Int, height: Int): Mirror? {
        answerTheScreenOnAnyCore()
        return ScreenMirror.open("voima-replay", Thor.TOP_DISPLAY, surface, width, height)
    }

    /**
     * From here on SurfaceFlinger waits for this process twice per frame, for a buffer and with a full one. On the small cores
     * one call in a hundred took 1.9 ms or more, on any core 0.3 ms. [captureThread] puts the copying threads back on them.
     */
    private fun answerTheScreenOnAnyCore() {
        runCatching { File("/dev/cpuset/foreground/cgroup.procs").writeText("${Process.myPid()}") }
            .onFailure { captureLog("the screen waits for the small cores", it) }
    }
}
