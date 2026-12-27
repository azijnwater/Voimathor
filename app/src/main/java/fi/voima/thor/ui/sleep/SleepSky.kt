package fi.voima.thor.ui.sleep

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import fi.voima.thor.sleep.SleepSession
import fi.voima.thor.ui.components.RowShape
import fi.voima.thor.ui.setup.SealMood
import fi.voima.thor.ui.setup.SealWear
import fi.voima.thor.ui.setup.drawVoima
import fi.voima.thor.ui.setup.soft
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

private const val HOUR_MS = 3_600_000f
/** More stars than this would touch each other. */
private const val MOST_STARS = 16

private val STAR = Color(0xFFFFF3C4)
private val DUST = Color(0xFFBFD4FF)
private val SKY = listOf(Color(0xFF0B1D45), Color(0xFF1C3F80), Color(0xFF4A6FB5))
private val DAWN = Color(0xFFFFB48C)

/** How many stars a sleep gets: one an hour, and one for a short nap. */
internal fun sleepStars(durationMs: Long): Int = (durationMs / HOUR_MS).roundToInt().coerceIn(1, MOST_STARS)

/** The last sleep as a night sky over the sleeping Voima. Its hours come out one by one and join up towards the morning. */
@Composable
internal fun SleepSky(last: SleepSession) {
    val night = remember(last) { Animatable(0f) }
    // It is far down the page, so the night waits for the player to get there.
    var seen by remember(last) { mutableStateOf(false) }
    LaunchedEffect(night, seen) { if (seen) night.animateTo(1f, tween(2200, easing = LinearEasing)) }
    val stars = sleepStars(last.durationMs)
    Canvas(
        Modifier.fillMaxWidth().padding(vertical = 10.dp).height(112.dp)
            .onGloballyPositioned { if (!seen && it.boundsInWindow().height > it.size.height * 0.6f) seen = true }
            .clip(RowShape),
    ) { drawNight(stars, night.value) }
}

/** [passed] is how much of the night is over, from 0 to 1. */
private fun DrawScope.drawNight(stars: Int, passed: Float) {
    val w = size.width
    val h = size.height
    val u = 1.dp.toPx()
    drawRect(Brush.verticalGradient(SKY))
    val east = Offset(w, h * 1.05f)
    drawCircle(Brush.radialGradient(listOf(DAWN.copy(alpha = 0.85f * passed), DAWN.copy(alpha = 0f)), east, h * 1.7f), h * 1.7f, east)
    repeat(34) { i ->
        val twinkle = 0.65f + 0.35f * sin(passed * 9f + i * 2f)
        drawCircle(DUST.copy(alpha = 0.55f * twinkle), (0.6f + 0.7f * (i * 0.569840f % 1f)) * u, Offset((i * 0.618034f + 0.03f) % 1f * w, (i * 0.754878f + 0.11f) % 1f * h * 0.72f))
    }
    val spots = List(stars) { i ->
        val x = if (stars == 1) 0.5f else i / (stars - 1f)
        Offset(w * (0.23f + 0.68f * x), h * (0.52f - 0.30f * sin(x * PI).toFloat() + if (i % 2 == 0) -0.05f else 0.05f))
    }
    val out = passed * 1.25f * stars
    for (i in 1 until stars) {
        val drawn = (out - i).coerceIn(0f, 1f)
        if (drawn > 0f) drawLine(STAR.copy(alpha = 0.42f), spots[i - 1], spots[i - 1] + (spots[i] - spots[i - 1]) * drawn, 1.2f * u, StrokeCap.Round)
    }
    spots.forEachIndexed { i, at ->
        val shown = (out - i).coerceIn(0f, 1f)
        if (shown <= 0f) return@forEachIndexed
        // A little too big as it comes out.
        val grown = shown + 0.6f * sin(shown * PI).toFloat()
        drawCircle(Brush.radialGradient(listOf(STAR.copy(alpha = 0.5f * shown), STAR.copy(alpha = 0f)), at, 10f * u), 10f * u, at)
        drawSpark(at, 5.4f * u * grown, STAR.copy(alpha = shown))
    }
    val snow = Path().apply {
        moveTo(0f, h * 0.80f)
        cubicTo(w * 0.16f, h * 0.70f, w * 0.30f, h * 0.86f, w * 0.52f, h * 0.86f)
        cubicTo(w * 0.74f, h * 0.86f, w * 0.84f, h * 0.76f, w, h * 0.82f)
        lineTo(w, h); lineTo(0f, h); close()
    }
    drawPath(snow, Brush.horizontalGradient(listOf(Color(0xFFBCD2F5), Color(0xFFF7E4E0))))
    drawVoima(SealMood.SLEEPY, soft(passed), Offset(w * 0.105f, h * 0.55f), h * 0.74f, shadow = true, wear = SealWear.NIGHTCAP, blink = 0f)
}

private fun DrawScope.drawSpark(at: Offset, r: Float, color: Color) = drawPath(Path().apply {
    moveTo(at.x, at.y - r)
    quadraticTo(at.x, at.y, at.x + r, at.y)
    quadraticTo(at.x, at.y, at.x, at.y + r)
    quadraticTo(at.x, at.y, at.x - r, at.y)
    quadraticTo(at.x, at.y, at.x, at.y - r)
    close()
}, color)
