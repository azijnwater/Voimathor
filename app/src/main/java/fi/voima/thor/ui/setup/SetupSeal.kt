package fi.voima.thor.ui.setup

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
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
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlin.math.PI
import kotlin.math.sin

/** What Voima, the setup seal, is doing on each step. Each mood is a pose of the one logo drawing. */
enum class SealMood {
    /** Welcome: waving hello. */
    WAVING,
    /** Access: sitting still while permissions are granted. */
    PATIENT,
    /** Panel steps: looking down at the bottom panel. */
    PEEKING,
    /** Cooling: a light breeze from the fan. */
    BREEZY,
    /** Stick lights: lit by the two stick colours. */
    GLOWING,
    /** Instant replay: a small recording dot. */
    PLAYFUL,
    /** Sleep: eyes closed, a floating "z z". */
    SLEEPY,
    /** Finish: both flippers up. */
    CHEERING,
}

// The official logo (res/drawable/ic_launcher_foreground.xml) in its own 108-unit viewport. The companion, the
// header mark (ic_mark.xml) and the launcher icon are this one drawing.
private fun path(d: String): Path = PathParser().parsePathString(d).toPath()

private val BODY = path(
    "M54,34.5 C68.2,34.5 72.3,46.8 73.0,60.4 C73.7,72.6 66.2,76.2 54,76.2 C41.8,76.2 34.3,72.6 35.0,60.4 " +
        "C35.7,46.8 39.8,34.5 54,34.5 Z",
)
private val TAIL = path("M37.5,69.8 C27.2,71.8 25.4,63.2 31.2,62.4 C29.8,66.2 34.8,66.4 39.0,67.0 Z")
private val LEFT_FLIPPER = path("M39.5,59.8 C34.5,59.5 29.8,62.5 30.6,66.0 C31.4,69.0 36.2,68.8 40.4,66.2 Z")
private val RIGHT_FLIPPER = path("M68.5,60.2 C72.6,55.8 78.2,54.8 79.4,57.8 C80.5,60.6 76.2,64.8 70.2,65.2 Z")
private val SMILE = path("M50.1,54.5 Q52.0,56.8 54.0,54.5 Q56.0,56.8 57.9,54.5")
private val WHISKERS = path("M46.2,52.8 L39.2,51.8 M46.2,54.8 L39.5,55.4 M61.8,52.8 L68.8,51.8 M61.8,54.8 L68.5,55.4")

private val FLIPPER_FILL = Color(0xFFC8DFF9)
private val OUTLINE = Color(0xFF7BA4D9)
private val INK = Color(0xFF1E2430)
private val NOSE = Color(0xFF2D3648)
private val CHEEK = Color(0x8CFF9EB5)
private val BODY_TOP = Color.White
private val BODY_BOTTOM = Color(0xFFD7E8FC)
private val SHADOW = Color(0x22102A54)
private val REC_GREEN = Color(0xFF34D399)
private val SLEEP_INK = Color(0xFF818CF8)
private val BREEZE = Color(0x994A8FF0)

private val LEFT_EYE = Offset(46.8f, 48.2f)
private val RIGHT_EYE = Offset(61.2f, 48.2f)

/** The span of logo units the canvas shows, centred on the seal; room for the "z z" and the waving flipper. */
private const val SPAN = 60f
private val CENTRE = Offset(54f, 56f)

@Composable
private fun loop(enabled: Boolean, millis: Int, from: Float, to: Float, still: Float, reverse: Boolean): State<Float> {
    if (!enabled) return remember { mutableStateOf(still) }
    return rememberInfiniteTransition(label = "seal").animateFloat(
        initialValue = from,
        targetValue = to,
        animationSpec = infiniteRepeatable(
            tween(millis, easing = if (reverse) FastOutSlowInEasing else LinearEasing),
            if (reverse) RepeatMode.Reverse else RepeatMode.Restart,
        ),
        label = "seal_$millis",
    )
}

/** Voima, drawn from the app logo, with a slow bob, a blink and a per-mood pose. */
@Composable
fun SealCompanion(
    mood: SealMood,
    modifier: Modifier = Modifier,
    size: Dp = 160.dp,
    glowLeft: Color = Voima.Accent,
    glowRight: Color = Voima.Accent,
    animate: Boolean = true,
) {
    val bob by loop(animate, 2600, 0f, 1f, 0.5f, reverse = true)
    val wave by loop(animate, 1200, -1f, 1f, 0.4f, reverse = true)
    val phase by loop(animate, 4200, 0f, 1f, 0.2f, reverse = false)
    val blinking = phase in 0.91f..0.96f

    Canvas(modifier.size(size)) {
        val unit = minOf(this.size.width, this.size.height)
        val k = unit / SPAN
        val bobUnits = (bob - 0.5f) * (if (mood == SealMood.SLEEPY) 0.8f else 1.8f)
        withTransform({
            translate(this@Canvas.size.width / 2f - CENTRE.x * k, this@Canvas.size.height / 2f - CENTRE.y * k)
            scale(k, k, pivot = Offset.Zero)
        }) {
            if (mood == SealMood.GLOWING) {
                drawGlow(Offset(38f, 58f), glowLeft)
                drawGlow(Offset(70f, 58f), glowRight)
            }
            drawOval(SHADOW, topLeft = Offset(34f, 72.7f), size = Size(40f, 7.6f))
            withTransform({ translate(0f, bobUnits) }) { drawSeal(mood, wave, phase, blinking) }
        }
    }
}

private fun DrawScope.drawGlow(centre: Offset, color: Color) {
    drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.40f), Color.Transparent), centre, 26f), 26f, centre)
}

private fun DrawScope.drawFlipper(shape: Path, pivot: Offset, degrees: Float) {
    rotate(degrees, pivot) {
        drawPath(shape, FLIPPER_FILL)
        drawPath(shape, OUTLINE, style = Stroke(1.4f, join = StrokeJoin.Round))
    }
}

private fun DrawScope.drawSeal(mood: SealMood, wave: Float, phase: Float, blinking: Boolean) {
    // Positive degrees turn clockwise: the right flipper goes down, the left one goes up.
    val right = when (mood) {
        SealMood.WAVING -> wave * 14f
        SealMood.CHEERING -> -10f + wave * 8f
        SealMood.PLAYFUL -> wave * 6f
        SealMood.BREEZY, SealMood.GLOWING -> 12f
        else -> 34f
    }
    val left = if (mood == SealMood.CHEERING) 52f - wave * 8f else 0f

    drawPath(TAIL, FLIPPER_FILL)
    drawPath(TAIL, OUTLINE, style = Stroke(1.4f, join = StrokeJoin.Round))
    drawFlipper(LEFT_FLIPPER, Offset(40f, 63f), left)
    drawFlipper(RIGHT_FLIPPER, Offset(69.5f, 62.6f), right)

    drawPath(BODY, Brush.verticalGradient(listOf(BODY_TOP, BODY_BOTTOM), 34.5f, 76.2f))
    drawPath(BODY, OUTLINE, style = Stroke(1.5f, join = StrokeJoin.Round))
    drawOval(Color(0xB8FFFFFF), Offset(43.2f, 56.3f), Size(21.6f, 17f))

    val closed = mood == SealMood.SLEEPY || (blinking && mood != SealMood.CHEERING)
    val look = if (mood == SealMood.PEEKING) Offset(0f, 0.7f) else Offset.Zero
    listOf(LEFT_EYE, RIGHT_EYE).forEach { eye -> drawEye(eye + look, closed, happy = mood == SealMood.CHEERING) }

    drawOval(CHEEK, Offset(40.4f, 50.5f), Size(5.6f, 3.4f))
    drawOval(CHEEK, Offset(62.0f, 50.5f), Size(5.6f, 3.4f))
    drawOval(NOSE, Offset(51.8f, 50.3f), Size(4.4f, 3f))
    drawPath(SMILE, NOSE, style = Stroke(1.35f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(WHISKERS, OUTLINE.copy(alpha = 0.8f), style = Stroke(1f, cap = StrokeCap.Round))

    when (mood) {
        SealMood.SLEEPY -> {
            val drift = sin(phase * 2f * PI).toFloat() * 1.2f
            drawZ(Offset(70f, 40f - drift), 4f, SLEEP_INK)
            drawZ(Offset(77f, 33f + drift), 5.4f, SLEEP_INK.copy(alpha = 0.75f))
        }
        SealMood.BREEZY -> {
            val shift = sin(phase * 2f * PI).toFloat() * 1.2f
            listOf(42f, 47f, 52f).forEachIndexed { i, y ->
                val x = 24f + shift + i
                val p = Path().apply { moveTo(x, y); quadraticTo(x + 3f, y - 1.6f, x + 6f, y) }
                drawPath(p, BREEZE, style = Stroke(1.2f, cap = StrokeCap.Round))
            }
        }
        SealMood.PLAYFUL -> drawCircle(REC_GREEN.copy(alpha = 0.6f + 0.4f * sin(phase * 2f * PI).toFloat().coerceAtLeast(0f)), 2.2f, Offset(76f, 40f))
        else -> Unit
    }
}

private fun DrawScope.drawEye(centre: Offset, closed: Boolean, happy: Boolean) {
    val stroke = Stroke(1.3f, cap = StrokeCap.Round)
    when {
        happy -> drawPath(
            Path().apply { moveTo(centre.x - 2.4f, centre.y + 1f); quadraticTo(centre.x, centre.y - 2.2f, centre.x + 2.4f, centre.y + 1f) },
            INK,
            style = stroke,
        )
        closed -> drawPath(
            Path().apply { moveTo(centre.x - 2.4f, centre.y); quadraticTo(centre.x, centre.y + 2f, centre.x + 2.4f, centre.y) },
            INK,
            style = stroke,
        )
        else -> {
            drawCircle(INK, 2.6f, centre)
            drawCircle(Color.White, 0.95f, centre + Offset(-0.75f, -0.9f))
        }
    }
}

private fun DrawScope.drawZ(centre: Offset, size: Float, color: Color) {
    val half = size * 0.45f
    val p = Path().apply {
        moveTo(centre.x - half, centre.y - half)
        lineTo(centre.x + half, centre.y - half)
        lineTo(centre.x - half, centre.y + half)
        lineTo(centre.x + half, centre.y + half)
    }
    drawPath(p, color, style = Stroke(size * 0.22f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** Voima in a small tile beside a line of what Voima says; the speech-bubble form used on the top screen. */
@Composable
fun SealBuddyBadge(
    mood: SealMood,
    speech: String,
    modifier: Modifier = Modifier,
    glowLeft: Color = Voima.Accent,
    glowRight: Color = Voima.Accent,
) {
    Row(
        modifier = modifier
            .background(Voima.Raised, RoundedCornerShape(22.dp))
            .border(1.dp, Voima.Border.copy(alpha = 0.65f), RoundedCornerShape(22.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .background(Voima.Accent.copy(alpha = 0.12f), RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center,
        ) {
            SealCompanion(mood = mood, size = 42.dp, glowLeft = glowLeft, glowRight = glowRight)
        }
        Txt(
            speech,
            style = VoimaType.Body.copy(fontSize = 14.sp, lineHeight = 19.sp, color = Voima.Muted),
        )
    }
}
