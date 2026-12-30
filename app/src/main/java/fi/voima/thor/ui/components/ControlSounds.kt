package fi.voima.thor.ui.components

import android.content.Context
import android.media.AudioAttributes
import android.os.SystemClock
import androidx.annotation.RawRes
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import fi.voima.thor.R

/** The sounds of the app's buttons and the stick, at the media volume. They play over a player's own music without stopping it. */
internal class ControlSounds(context: Context) {
    enum class Effect(@RawRes val file: Int, val level: Float) {
        MOVE(R.raw.setup_move, 0.4f), SELECT(R.raw.setup_select, 0.6f), BACK(R.raw.setup_back, 0.6f),
        ON(R.raw.setup_on, 0.6f), OFF(R.raw.setup_off, 0.6f),
    }

    private val sounds = ShortSounds(
        context,
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
        files = Effect.entries.map { it.file },
        quiet = setOf(Effect.MOVE.file),
    )
    private val last = mutableMapOf<Effect, Long>()

    /** B arrives a second time as Back, and a held stick repeats faster than its sound. */
    fun play(effect: Effect) {
        val now = SystemClock.uptimeMillis()
        if (now - (last[effect] ?: 0L) < APART_MS) return
        last[effect] = now
        sounds.play(effect.file, effect.level)
    }

    fun release() = sounds.release()

    private companion object { const val APART_MS = 70L }
}

/** Gives every control in [content] its sounds, while [on]. */
@Composable
fun WithControlSounds(on: Boolean, content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val sounds = if (on) remember { ControlSounds(ctx) } else null
    DisposableEffect(sounds) { onDispose { sounds?.release() } }
    val press = remember(sounds) {
        sounds?.let { s -> PressSounds({ s.play(ControlSounds.Effect.SELECT) }) { on -> s.play(if (on) ControlSounds.Effect.ON else ControlSounds.Effect.OFF) } }
    }
    CompositionLocalProvider(LocalPressSound provides press) {
        Box(
            Modifier.onPreviewKeyEvent { e ->
                if (e.type == KeyEventType.KeyDown) when (e.key) {
                    Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight -> sounds?.play(ControlSounds.Effect.MOVE)
                    Key.ButtonL1, Key.ButtonR1 -> sounds?.play(ControlSounds.Effect.SELECT)
                    Key.ButtonB, Key.Back -> sounds?.play(ControlSounds.Effect.BACK)
                }
                false
            },
            propagateMinConstraints = true,
        ) { content() }
    }
}
