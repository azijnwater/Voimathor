package fi.voima.thor.panel.ui

import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import fi.voima.thor.R
import fi.voima.thor.panel.media.MediaTrack

/**
 * The track the media island shows in setup: a title, an artist and a cover, nothing more. No audio exists and
 * nothing plays. The cover is used with the artist's permission (NOTICE.md).
 */
@Composable
internal fun rememberSetupSampleTrack(): MediaTrack {
    val resources = LocalContext.current.resources
    return remember(resources) {
        MediaTrack(
            title = "Do It",
            artist = "underscores",
            art = BitmapFactory.decodeResource(resources, R.drawable.setup_preview_cover),
            durationMs = 158_000,
            positionMs = 47_000,
            updatedAtMs = 0,
            speed = 1f,
            playing = true,
        )
    }
}
