package fi.voima.thor.replay.capture

import android.view.Surface
import fi.voima.thor.core.Thor

/** The AVC encoder and a [ScreenMirror] of the top screen. */
object AndroidVideoPlatform : VideoPlatform<Surface> {
    override fun openEncoder(width: Int, height: Int, fps: Int, bitRate: Int) = openAvc(width, height, fps, bitRate)

    override fun mirror(surface: Surface, width: Int, height: Int): Mirror? =
        ScreenMirror.open("voima-replay", Thor.TOP_DISPLAY, surface, width, height)
}
