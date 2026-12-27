package fi.voima.thor.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import fi.voima.thor.ui.setup.SealMood
import fi.voima.thor.ui.setup.SealWear
import fi.voima.thor.ui.setup.drawVoima
import fi.voima.thor.ui.setup.soft
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

private fun path(d: String): Path = PathParser().parsePathString(d).toPath()

// The website's parcel (site/art/parcel.svg), in its own units.
private val FRONT = path("M88 99 192 117V176L88 158Z")
private val SIDE = path("M192 117 250 91 249 152 192 176Z")
private val FLAPS = path("M88 99 192 117 171 148 66 124ZM192 117 250 91 280 109 218 140Z")
private val SHINE = path("M92 109 170 127M230 128 264 113")
private val EDGE = Color(0xFF3777D0)
private val SPARKS = listOf(Color(0xFFFFB858), Color(0xFF5FABED), Color(0xFFFF9DB5))

/** The update as a parcel: it lands, and Voima comes out of it, in the nightcap of a nightly or the scarf of a Stable. */
@Composable
internal fun UpdateParcel(nightly: Boolean, modifier: Modifier = Modifier) {
    val clock = remember { Animatable(0f) }
    LaunchedEffect(Unit) { clock.animateTo(2f, tween(2000, easing = LinearEasing)) }
    Canvas(modifier.size(width = 104.dp, height = 84.dp)) { drawParcel(clock.value, if (nightly) SealWear.NIGHTCAP else SealWear.SCARF) }
}

/** [t] is in seconds since the card opened. */
private fun DrawScope.drawParcel(t: Float, wear: SealWear) {
    val k = size.width / 240f
    val fall = (t / 0.34f).coerceAtMost(1f)
    val after = (t - 0.34f).coerceAtLeast(0f)
    val high = (1f - fall * fall) * 150f + if (after in 0f..0.22f) 14f * sin(after / 0.22f * PI).toFloat() else 0f
    val squash = 1f - 0.16f * exp(-9f * after) * cos(after * 22f) * (if (fall < 1f) 0f else 1f)
    val out = ((t - 0.62f) / 0.5f).coerceIn(0f, 1f)
    // Past its place and back again.
    val up = if (out == 0f) 0f else 1f - exp(-6f * out) * cos(out * 9f) * (1f - out)
    withTransform({ translate(-54f * k, size.height - 190f * k); scale(k, k, Offset.Zero) }) {
        drawOval(Color(0xFF2874CC).copy(alpha = 0.17f * fall), Offset(45f, 153f), Size(262f, 30f))
        withTransform({ translate(0f, -high); scale(2f - squash, squash, Offset(170f, 176f)) }) {
            if (up > 0f) drawVoima(if (out < 1f) SealMood.PLAYING else SealMood.CHEERING, soft(((t - 1.12f) / 0.88f).coerceIn(0f, 1f)), Offset(168f, 132f - 60f * up), 96f + 52f * up.coerceAtMost(1f), turn = -9f * up, wear = wear)
            drawPath(FRONT, Brush.linearGradient(listOf(Color(0xFF80D9FF), Color(0xFF5296F4)), Offset(88f, 99f), Offset(110f, 176f)))
            drawPath(SIDE, EDGE)
            drawPath(FLAPS, Color(0xFFBCE9FF))
            for (part in listOf(FRONT, SIDE, FLAPS)) drawPath(part, EDGE, style = Stroke(3f, join = StrokeJoin.Round))
            drawPath(SHINE, Color.White.copy(alpha = 0.76f), style = Stroke(4f, cap = StrokeCap.Round))
        }
        // Thrown up with Voima. Four stay in the air beside it, as on the website.
        if (out > 0f) repeat(10) { i ->
            val stays = i < 4
            val side = if (i % 2 == 0) -1f else 1f
            val far = 62f + 48f * (i * 0.618034f % 1f)
            val at = Offset(170f + side * far * out, 100f - (56f + 40f * (i * 0.754878f % 1f)) * sin(out * PI * 0.62f).toFloat())
            val seen = if (stays) 1f else 1f - out
            if (seen > 0f) drawSpark(at, (if (stays) 9f + i else 7f) * out * (0.8f + 0.2f * abs(cos(t * 5f + i))), SPARKS[i % SPARKS.size].copy(alpha = seen))
        }
    }
}

private fun DrawScope.drawSpark(at: Offset, r: Float, color: Color) = drawPath(Path().apply {
    moveTo(at.x, at.y - r * 1.3f)
    quadraticTo(at.x, at.y, at.x + r, at.y)
    quadraticTo(at.x, at.y, at.x, at.y + r * 1.3f)
    quadraticTo(at.x, at.y, at.x - r, at.y)
    quadraticTo(at.x, at.y, at.x, at.y - r * 1.3f)
    close()
}, color)
