package fi.voima.thor.panel.service

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.SystemClock
import android.util.Log
import fi.voima.thor.R
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.replay.Replay

/** The sound of a saved screenshot. Never over a game or into a clip or recording, so it is silent when one of those isn't known. */
internal class ScreenshotSound(
    private val on: () -> Boolean,
    private val gameOpen: () -> Boolean?,
    private val replayRuns: () -> Boolean?,
    private val play: () -> Unit,
) {
    constructor(context: Context) : this(
        on = { VoimaSettings.get(context).value.sounds },
        gameOpen = { VoimaPower.gameOpen(context) },
        replayRuns = { Replay.get(context).running },
        play = { playOnce(context) },
    )

    /** [recording]: whether the screen is recorded, null when that isn't known. Waits for the sound to end, so not on the main thread. */
    fun saved(recording: Boolean?) {
        runCatching {
            if (on() && recording == false && gameOpen() == false && replayRuns() == false) play()
        }.onFailure { Log.w("ScreenshotSound", "the sound does not play", it) }
    }

    private companion object {
        /** Like the sounds of the app's buttons. */
        const val LEVEL = 0.3f

        /** Android's sound service can take seconds to come back after a crash. A sound that late isn't played. */
        const val LATE_MS = 400L

        /** What is still on its way to the speakers when the file has ended. */
        const val TAIL_MS = 300L

        fun playOnce(context: Context) {
            val asked = SystemClock.uptimeMillis()
            val player = MediaPlayer()
            try {
                player.setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                )
                context.resources.openRawResourceFd(R.raw.screenshot).use { player.setDataSource(it) }
                player.setVolume(LEVEL, LEVEL)
                player.prepare()
                if (SystemClock.uptimeMillis() - asked > LATE_MS) return
                player.start()
                Thread.sleep(player.duration + TAIL_MS)
            } finally {
                player.release()
            }
        }
    }
}
