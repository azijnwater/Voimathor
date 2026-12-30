package fi.voima.thor.ui.screens

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import fi.voima.thor.ui.components.SoundThread
import fi.voima.thor.ui.setup.GaplessLoop
import fi.voima.thor.ui.setup.LoopPlayer
import fi.voima.thor.ui.setup.Recording
import kotlin.math.abs
import kotlin.math.exp

/** The song under Better speakers, to hear what the switch does. It goes round until it is paused. Only used from the main thread. */
internal class SpeakerSong(context: Context) {
    var playing by mutableStateOf(false)
        private set

    private var place by mutableFloatStateOf(0f)
    /** How far what is drawn is still behind a skip. */
    private var behind by mutableFloatStateOf(0f)

    /** Where the song is, from 0 to 1. It changes on every frame, so read it only while drawing. */
    val at: Float get() = (place + behind).coerceIn(0f, 1f)

    /** On the way to where a skip goes. */
    var gliding by mutableStateOf(false)
        private set

    /** Seconds since the last jump, until the player is there. What it says before that can still be the old place. */
    private var landing: Float? = null

    /** The finger is on the line, which then stays where the finger is. */
    var held by mutableStateOf(false)
        private set

    private val ctx = context.applicationContext
    private val audio = ctx.getSystemService(AudioManager::class.java)
    // As a music app has it: Android then plays it through the mixer that Better speakers works on.
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    // Transient, so the player's own music goes on afterwards.
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener({ change -> if (change < 0) pause() }, Handler(Looper.getMainLooper()))
        .build()
    private var loaded: Loaded? = null

    fun toggle() = if (playing) pause() else play()

    private fun play() {
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        playing = true
        (loaded ?: Loaded(place).also { loaded = it }).want(true)
    }

    fun pause() {
        if (!playing) return
        playing = false
        loaded?.want(false)
        audio.abandonAudioFocusRequest(focus)
    }

    /** Pauses and gives back the memory. The song goes on from the same place afterwards. */
    fun close() {
        pause()
        held = false
        loaded?.end()
        loaded = null
    }

    fun hold(to: Float) {
        held = true
        place = to.coerceIn(0f, 1f)
        arrive()
    }

    fun letGo() {
        if (!held) return
        held = false
        seek(place)
    }

    /** [beats] on or back, and no further than either end. The sound goes at once, and what is drawn glides after it. */
    fun skip(beats: Int) {
        if (held) return
        val from = at
        seek((place + beats / BEATS).coerceIn(0f, 1f))
        behind = from - place
        gliding = behind != 0f
    }

    private fun arrive() {
        behind = 0f
        gliding = false
    }

    private fun seek(to: Float) {
        place = to
        landing = 0f
        loaded?.seek(to)
    }

    /**
     * Takes [at] along to a frame drawn at [nanos], [passed] seconds after the one before. The player says only now and then where it
     * is, so the time carries it and a small difference goes unseen. After a jump it stays where the player let go until the player is
     * there, and it never goes back to meet it.
     */
    fun follow(nanos: Long, passed: Float) {
        if (gliding) {
            behind *= exp(-passed / GLIDE_S)
            if (abs(behind) * SECONDS < 0.05f) arrive()
        }
        if (!playing || held) return
        val waited = landing?.let { it + passed }?.also { landing = it }
        val heard = loaded?.heard() ?: return
        val real = heard.part + (nanos - heard.nanos) / 1e9f / SECONDS
        val step = passed / SECONDS
        // The short way round, also over the end.
        val off = (real - place - step).mod(1f).let { if (it > 0.5f) it - 1f else it }
        val far = abs(off) * SECONDS > FAR_S
        if (waited != null) {
            if (far && waited < LANDS_S) return
            landing = null
        }
        place = (place + if (far) step + off else (step + off * CATCH_UP).coerceAtLeast(step / 4)).mod(1f)
    }

    /** The song in memory, from the first press on Play until the page goes. */
    private inner class Loaded(from: Float) {
        @Volatile private var wanted = false
        @Volatile private var ended = false
        @Volatile private var player: LoopPlayer? = null
        @Volatile private var goal = from

        // Both only used on the sound thread.
        private var ready = false
        private var runs = false

        init {
            SoundThread.run {
                if (ended) return@run
                player = players(ctx, Recording.SPEAKER_SONG, attributes) { SoundThread.run { ready = true; catchUp() } }
                player?.seek(goal)
            }
        }

        fun want(on: Boolean) {
            wanted = on
            SoundThread.run(::catchUp)
        }

        fun seek(to: Float) {
            goal = to
            player?.seek(to)
        }

        fun heard() = player?.heard()

        fun end() {
            ended = true
            SoundThread.run {
                if (runs) player?.pause()
                player?.release()
                player = null
            }
        }

        private fun catchUp() {
            val player = player ?: return
            if (!ready || ended || wanted == runs) return
            runs = wanted
            if (runs) player.start() else player.pause()
        }
    }

    companion object {
        /** Beats in the song, which starts on one. */
        const val BEATS = 56f
        val SECONDS = Recording.SPEAKER_SONG.length / GaplessLoop.RATE.toFloat()

        /** Further off than this it goes there at once. A player is later than this only while it is still at an old place. */
        private const val FAR_S = 0.6f
        /** A player that isn't there by now went somewhere else. */
        private const val LANDS_S = 1.5f
        /** A skip is as good as over after three of these. */
        private const val GLIDE_S = 0.07f
        private const val CATCH_UP = 0.08f

        @VisibleForTesting var players: (Context, Recording, AudioAttributes, () -> Unit) -> LoopPlayer = ::GaplessLoop
    }
}
