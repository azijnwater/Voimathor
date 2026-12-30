package fi.voima.thor.ui.setup

import android.app.Activity
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.RawRes
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import fi.voima.thor.R
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.ui.components.ShortSounds
import fi.voima.thor.ui.components.SoundThread
import java.util.concurrent.atomic.AtomicBoolean

/** What a place sounds like while setup is there. */
internal val SetupScene.ambience: Recording
    get() = when (this) {
        SetupScene.COAST, SetupScene.FLOES, SetupScene.SUNSET -> Recording.SEA
        SetupScene.PEAKS, SetupScene.SNOWFALL, SetupScene.WIND -> Recording.WIND
        SetupScene.CLOUDS, SetupScene.RAINBOW, SetupScene.SUNRISE -> Recording.BIRDS
        SetupScene.UNDERWATER -> Recording.UNDERWATER
        SetupScene.GLOW, SetupScene.NIGHT -> Recording.NIGHT
    }

/** Voima on the way to the next place. */
internal val Arrival.ride: SetupSound.Effect
    get() = when (this) {
        Arrival.CLOUDS, Arrival.SNOW, Arrival.GUST, Arrival.NIGHTFALL -> SetupSound.Effect.ROLL
        Arrival.WAVE -> SetupSound.Effect.SPLASH
        Arrival.LIGHT -> SetupSound.Effect.LIGHT
    }

/** The music under setup, the sounds of its places, its buttons and Voima, at the media volume. Only used from the main thread. */
internal class SetupSound(context: Context, sounds: Boolean = true) {
    enum class Effect(@RawRes val file: Int, val level: Float = 0.6f) {
        BACK(R.raw.setup_back),
        SELECT(R.raw.setup_select),
        MOVE(R.raw.setup_move, 0.4f),
        ON(R.raw.setup_on),
        OFF(R.raw.setup_off),
        ROLL(R.raw.setup_roll),
        SPLASH(R.raw.setup_splash),
        LIGHT(R.raw.setup_light),
        LAND(R.raw.setup_land, 0.8f),
        HELLO(R.raw.setup_seal_1, 0.7f),
        CALL(R.raw.setup_seal_2, 0.7f),
    }

    /** What the button in setup's header shows. Off from the start when the player already has something playing. */
    var on by mutableStateOf(sounds)
        private set

    private val ctx = context.applicationContext
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener(::onFocus, main)
        .build()

    private val effects = ShortSounds(ctx, attributes, files = Effect.entries.map { it.file }, quiet = setOf(Effect.MOVE.file))
    private val music = Loop(Recording.MUSIC, 0.6f)
    private var place: Loop? = null

    private var visible = false
    private var playing = false
    private var interrupted = false
    private var movedAt = 0L
    private val closeUnclaimed = Runnable { close() }

    /** Counts the questions about other music: an answer to anything but the last one no longer matters. */
    private var question = 0
    private var asking = false

    /** The last sound that was asked for before the answer, and when. */
    private var early: Pair<Effect, Long>? = null

    /** Asked again after a moment: the press that opened setup has a sound too, and that counts as music. */
    private val otherMusic = Runnable { startUnless { on = false } }

    fun show() {
        visible = true
        if (playing || !on) return
        stopAsking()
        // Setup's own music, still fading from a moment ago, isn't the player's.
        if (fading.isNotEmpty()) start() else startUnless { main.postDelayed(otherMusic, OTHER_MUSIC_MS) }
    }

    fun hide() {
        visible = false
        stopAsking()
        stop()
    }

    /** Turning it on is the player's own choice, so it also takes over from other music. */
    fun toggle() {
        stopAsking()
        on = !on
        if (on && visible) start() else stop()
    }

    /** Starts, or does [otherwise] when something else plays. Android's sound service knows, and the main thread doesn't wait for it. */
    private fun startUnless(otherwise: () -> Unit) {
        val asked = ++question
        asking = true
        SoundThread.run {
            val active = audio.isMusicActive
            main.post {
                if (asked != question) return@post
                val waited = early
                stopAsking()
                if (active) return@post otherwise()
                start()
                if (waited != null && SystemClock.uptimeMillis() - waited.second < EARLY_MS) play(waited.first)
            }
        }
    }

    private fun stopAsking() {
        main.removeCallbacks(otherMusic)
        question++
        asking = false
        early = null
    }

    fun play(effect: Effect) {
        if (asking) early = effect to SystemClock.uptimeMillis()
        if (playing && !interrupted) effects.play(effect.file, effect.level)
    }

    /** A step of the stick or the D-pad. Held down, it doesn't run together. */
    fun move() {
        val now = SystemClock.uptimeMillis()
        if (now - movedAt < MOVE_EVERY_MS) return
        movedAt = now
        play(Effect.MOVE)
    }

    /** The sounds around Voima change with the place. */
    fun enter(scene: SetupScene) {
        if (place?.recording == scene.ambience) return
        place?.end(PLACE_OUT_MS)
        place = Loop(scene.ambience, 0.5f).also { if (playing && !interrupted) it.fadeIn() }
    }

    /** The music fades out over the screen that follows setup. Already hidden or turned off, it keeps to its short fade. */
    fun close() {
        main.removeCallbacks(closeUnclaimed)
        stopAsking()
        if (kept === this) kept = null
        val out = if (playing) CLOSE_MS else FADE_OUT_MS
        if (playing) audio.abandonAudioFocusRequest(focus)
        visible = false
        playing = false
        music.end(out)
        place?.end(out)
        // After the last button's sound.
        main.postDelayed({ effects.release() }, RELEASE_MS)
    }

    private fun start() {
        if (playing || audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        playing = true
        interrupted = false
        fadeIn()
    }

    private fun stop() {
        if (!playing) return
        playing = false
        audio.abandonAudioFocusRequest(focus)
        fadeOut()
    }

    private fun onFocus(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> { on = false; stop() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (playing) { interrupted = true; fadeOut() }
            AudioManager.AUDIOFOCUS_GAIN -> if (playing && interrupted) { interrupted = false; fadeIn() }
        }
    }

    private fun fadeIn() {
        music.fadeIn()
        place?.fadeIn()
    }

    private fun fadeOut() {
        music.fadeOut()
        place?.fadeOut()
    }

    /** One recording that goes round. */
    private inner class Loop(val recording: Recording, private val full: Float) {
        private var prepared = false
        private var wanted = false
        private var level = 0f
        private var fade: Runnable? = null

        // What the player should do. The sound thread catches up with it.
        @Volatile private var volume = 0f
        @Volatile private var running = false
        @Volatile private var ended = false
        private val behind = AtomicBoolean()

        // Both only used on the sound thread.
        private var player: LoopPlayer? = null
        private var started = false

        init {
            SoundThread.run {
                if (ended) return@run
                player = players(ctx, recording, attributes) { main.post { prepared = true; if (wanted) fadeIn() } }
            }
        }

        fun fadeIn() {
            wanted = true
            if (!prepared) return
            running = true
            fadeTo(full, FADE_IN_MS) {}
        }

        fun fadeOut() {
            wanted = false
            fadeTo(0f, FADE_OUT_MS) { running = false }
        }

        /** Fades out and is gone. Loudness follows the square of the level, which the ear hears as an even fade. */
        fun end(millis: Long) {
            wanted = false
            fadeTo(0f, millis) { ended = true }
        }

        /** However often it's called, only one catching up waits for the sound service. */
        private fun catchUp() {
            if (!behind.compareAndSet(false, true)) return
            SoundThread.run {
                behind.set(false)
                val player = player ?: return@run
                if (ended) {
                    this.player = null
                    player.release()
                    return@run
                }
                player.volume(volume)
                val run = running
                if (run == started) return@run
                started = run
                if (run) player.start() else player.pause()
            }
        }

        private fun fadeTo(target: Float, millis: Long, then: () -> Unit) {
            fade?.let(main::removeCallbacks)
            val from = level
            if (target == 0f && from > 0f) fading += this else fading -= this
            val began = SystemClock.uptimeMillis()
            val step = object : Runnable {
                override fun run() {
                    val part = if (from == target) 1f else ((SystemClock.uptimeMillis() - began).toFloat() / millis).coerceAtMost(1f)
                    level = from + (target - from) * part
                    volume = level * level / full
                    if (part < 1f) main.postDelayed(this, 16) else { fading -= this@Loop; then() }
                    catchUp()
                }
            }
            fade = step
            step.run()
        }
    }

    companion object {
        private const val FADE_IN_MS = 1200L
        private const val FADE_OUT_MS = 500L
        private const val PLACE_OUT_MS = 1600L
        private const val CLOSE_MS = 3000L
        private const val MOVE_EVERY_MS = 70L
        private const val RELEASE_MS = 900L
        private const val OTHER_MUSIC_MS = 900L
        private const val EARLY_MS = 400L
        private const val CLAIM_MS = 3000L
        private var kept: SetupSound? = null

        @VisibleForTesting var players: (Context, Recording, AudioAttributes, () -> Unit) -> LoopPlayer = ::GaplessLoop

        /** What still sounds on its way out, also from a setup that has closed. */
        private val fading = mutableSetOf<Any>()

        /** The one that plays on while Android rebuilds the window for a language or text size, or a new one. */
        fun take(ctx: Context): SetupSound =
            kept?.also { kept = null; it.main.removeCallbacks(it.closeUnclaimed) } ?: SetupSound(ctx, VoimaSettings.get(ctx).value.sounds)

        private fun keep(sound: SetupSound) {
            kept = sound
            sound.main.postDelayed(sound.closeUnclaimed, CLAIM_MS)
        }

        fun leave(sound: SetupSound, rebuilding: Boolean) = if (rebuilding) keep(sound) else sound.close()
    }
}

/** A sound for every step of the stick or the D-pad, which arrives here as the D-pad too. */
internal fun Modifier.soundsOnMove(sound: SetupSound) = onPreviewKeyEvent { e ->
    if (e.type == KeyEventType.KeyDown && e.key in Directions) sound.move()
    false
}

private val Directions = setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)

/** Plays while setup is on screen: not behind another app, and not with the screen off. */
@Composable
internal fun rememberSetupSound(activity: Activity?): SetupSound {
    val ctx = LocalContext.current
    val sound = remember { SetupSound.take(ctx) }
    fun rebuilding() = activity?.isChangingConfigurations == true
    DisposableEffect(sound) { onDispose { SetupSound.leave(sound, rebuilding()) } }
    LifecycleStartEffect(sound) {
        sound.show()
        // Still started means setup itself ended, and then close() lets the music fade out.
        onStopOrDispose { if (!rebuilding() && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) sound.hide() }
    }
    return sound
}
