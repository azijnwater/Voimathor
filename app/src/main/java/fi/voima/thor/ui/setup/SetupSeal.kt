package fi.voima.thor.ui.setup

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlin.math.PI
import kotlin.math.sin

/** What Voima, the setup seal, is doing on each step. Each mood is a pose of the one logo drawing. */
enum class SealMood {
    /** Language: balancing a globe on the head. */
    WORLDLY,
    /** Welcome: waving hello. */
    WAVING,
    /** Waiting for the player. */
    PATIENT,
    PROUD,
    /** Panel steps: looking down at the bottom panel. */
    PEEKING,
    /** Cooling: a light breeze from the fan. */
    BREEZY,
    /** Stick lights: lit by the two stick colours. */
    GLOWING,
    /** Instant replay: a small recording dot. */
    PLAYFUL,
    /** Rolling and tumbling between the steps: eyes shut with joy. */
    PLAYING,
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
private val SEA_TOP = Color(0xFF8CC4FF)
private val SEA_BOTTOM = Color(0xFF4A8FF0)
private val LAND_FILL = Color(0xFF6FCF97)

/** Where the globe's land lies around it (0 to 1), its height from the middle, and its size, in logo units. */
private val LAND = listOf(
    Triple(0.34f, -2.6f, Size(6.2f, 4.4f)),
    Triple(0.41f, 0.6f, Size(3.6f, 4.8f)),
    Triple(0.60f, 2.4f, Size(6.4f, 3.8f)),
    Triple(0.66f, -3.2f, Size(3.4f, 2.4f)),
    Triple(0.90f, 0.4f, Size(6f, 5.4f)),
)

private val LEFT_EYE = Offset(46.8f, 48.2f)
private val RIGHT_EYE = Offset(61.2f, 48.2f)

/** The span of logo units the canvas shows, centred on the seal; room for the "z z" and the waving flipper. */
private const val SPAN = 60f
private val CENTRE = Offset(54f, 56f)

internal fun Modifier.speechBubble(fill: Color, belowSeal: Boolean = false): Modifier = drawBehind {
    val tail = (if (belowSeal) 15.dp else 8.dp).toPx()
    val radius = tail * 2
    drawRoundRect(fill, cornerRadius = CornerRadius(radius))
    val point = Path().apply {
        if (belowSeal) {
            moveTo(center.x - tail, 1f)
            lineTo(center.x + tail * 0.4f, -tail)
            lineTo(center.x + tail, 1f)
        } else {
            moveTo(1f, center.y - tail)
            lineTo(-tail, center.y - tail * 0.4f)
            lineTo(1f, center.y + tail)
        }
        close()
    }
    drawPath(point, fill)
}

@Composable
internal fun SealSpeech(mood: SealMood, line: String, size: Dp = 48.dp) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        key(line) { SealCompanion(mood, size = size) }
        Txt(
            line,
            Modifier.speechBubble(if (Voima.Dark) Voima.Sunken else Voima.Raised).padding(horizontal = 13.dp, vertical = 7.dp),
            style = VoimaType.BodyStrong,
        )
    }
}

/** Voima, drawn from the app logo, with a slow bob, a blink and a per-mood pose. */
@Composable
fun SealCompanion(
    mood: SealMood,
    modifier: Modifier = Modifier,
    size: Dp = 160.dp,
    glowLeft: Color = Voima.Accent,
    glowRight: Color = Voima.Accent,
) {
    val greeting = remember(mood) { Animatable(0f) }
    LaunchedEffect(greeting) {
        greeting.animateTo(1f, tween(1500, easing = LinearEasing))
    }

    Canvas(modifier.size(size)) {
        drawVoima(mood, greeting.value, center, minOf(this.size.width, this.size.height), glowLeft = glowLeft, glowRight = glowRight, shadow = true)
    }
}

/**
 * Voima in a square of [span] pixels around [centre]. [phase] runs from 0 to 1 through the mood's movement, [turn] is in
 * degrees, and [stretch] is how tall Voima is, with a body that gets wider as it gets lower.
 */
internal fun DrawScope.drawVoima(
    mood: SealMood,
    phase: Float,
    centre: Offset,
    span: Float,
    turn: Float = 0f,
    stretch: Float = 1f,
    shadow: Boolean = false,
    glowLeft: Color = Color.Transparent,
    glowRight: Color = Color.Transparent,
) {
    val bob = 0.5f + 0.5f * sin(phase * 2 * PI).toFloat()
    val wave = sin(phase * 4 * PI).toFloat()
    val blinking = phase in 0.72f..0.78f
    val k = span / SPAN
    val bobUnits = (bob - 0.5f) * (if (mood == SealMood.SLEEPY) 0.8f else 1.8f)
    withTransform({
        translate(centre.x - CENTRE.x * k, centre.y - CENTRE.y * k)
        scale(k, k, pivot = Offset.Zero)
        if (turn != 0f) rotate(turn, CENTRE)
        if (stretch != 1f) scale(2f - stretch, stretch, Offset(54f, 76f))
    }) {
        if (mood == SealMood.GLOWING) {
            drawGlow(Offset(38f, 58f), glowLeft)
            drawGlow(Offset(70f, 58f), glowRight)
        }
        if (shadow) drawOval(SHADOW, topLeft = Offset(34f, 72.7f), size = Size(40f, 7.6f))
        val tilt = when (mood) {
            SealMood.WORLDLY -> wave * 2.5f
            SealMood.PEEKING -> 9f + wave * 3f
            SealMood.BREEZY -> -6f + wave * 3f
            SealMood.SLEEPY -> -7f
            SealMood.PROUD -> -5f
            else -> 0f
        }
        withTransform({
            translate(0f, bobUnits)
            // The globe needs the room above the head.
            if (mood == SealMood.WORLDLY) scale(0.84f, 0.84f, Offset(54f, 78f))
            rotate(tilt, CENTRE)
        }) { drawSeal(mood, wave, phase, blinking) }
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
        SealMood.WAVING -> -18f + wave * 25f
        SealMood.WORLDLY -> -4f + wave * 10f
        SealMood.PROUD -> -24f + wave * 9f
        SealMood.CHEERING, SealMood.PLAYING -> -10f + wave * 8f
        SealMood.PLAYFUL -> wave * 6f
        SealMood.GLOWING -> -10f + wave * 15f
        SealMood.BREEZY -> 12f
        else -> 34f
    }
    val left = when (mood) {
        SealMood.CHEERING, SealMood.PLAYING -> 52f - wave * 8f
        SealMood.WORLDLY -> 58f + wave * 8f
        SealMood.GLOWING -> 34f - wave * 15f
        else -> 0f
    }

    drawPath(TAIL, FLIPPER_FILL)
    drawPath(TAIL, OUTLINE, style = Stroke(1.4f, join = StrokeJoin.Round))
    drawFlipper(LEFT_FLIPPER, Offset(40f, 63f), left)
    drawFlipper(RIGHT_FLIPPER, Offset(69.5f, 62.6f), right)

    drawPath(BODY, Brush.verticalGradient(listOf(BODY_TOP, BODY_BOTTOM), 34.5f, 76.2f))
    drawPath(BODY, OUTLINE, style = Stroke(1.5f, join = StrokeJoin.Round))
    drawOval(Color(0xB8FFFFFF), Offset(43.2f, 56.3f), Size(21.6f, 17f))

    val closed = mood == SealMood.SLEEPY || (blinking && mood != SealMood.CHEERING)
    val look = when (mood) {
        SealMood.PEEKING -> Offset(0f, 0.7f)
        SealMood.WORLDLY -> Offset(0f, -0.7f)
        else -> Offset.Zero
    }
    val merry = mood == SealMood.CHEERING || mood == SealMood.PLAYING
    drawEye(LEFT_EYE + look, closed, happy = merry)
    drawEye(RIGHT_EYE + look, closed, happy = merry || mood == SealMood.PROUD)

    drawOval(CHEEK, Offset(40.4f, 50.5f), Size(5.6f, 3.4f))
    drawOval(CHEEK, Offset(62.0f, 50.5f), Size(5.6f, 3.4f))
    drawOval(NOSE, Offset(51.8f, 50.3f), Size(4.4f, 3f))
    drawPath(SMILE, NOSE, style = Stroke(1.35f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(WHISKERS, OUTLINE.copy(alpha = 0.8f), style = Stroke(1f, cap = StrokeCap.Round))

    when (mood) {
        SealMood.WORLDLY -> drawGlobe(Offset(54f - wave * 0.8f, 27f), 7.6f, phase)
        SealMood.PROUD, SealMood.CHEERING -> {
            val shine = 3.2f + 0.6f * wave
            drawSparkle(Offset(76f, 38f), shine)
            drawSparkle(Offset(31f, 46f), shine * 0.7f)
        }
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

/** A little world, turning once while Voima balances it. The land is made up, so it stands for no country. */
private fun DrawScope.drawGlobe(centre: Offset, radius: Float, phase: Float) {
    val rim = Path().apply { addOval(Rect(centre, radius)) }
    drawPath(rim, Brush.verticalGradient(listOf(SEA_TOP, SEA_BOTTOM), centre.y - radius, centre.y + radius))
    clipPath(rim) {
        for ((at, y, size) in LAND) {
            val x = ((at + phase) % 1f) * 4f * radius - 2f * radius
            drawOval(LAND_FILL, Offset(centre.x + x - size.width / 2f, centre.y + y - size.height / 2f), size)
        }
        drawCircle(Color(0x4DFFFFFF), radius * 0.45f, centre + Offset(-radius * 0.4f, -radius * 0.45f))
    }
    drawPath(rim, OUTLINE, style = Stroke(1.2f))
}

private fun DrawScope.drawSparkle(at: Offset, radius: Float) {
    val star = Path().apply {
        moveTo(at.x, at.y - radius)
        quadraticTo(at.x, at.y, at.x + radius, at.y)
        quadraticTo(at.x, at.y, at.x, at.y + radius)
        quadraticTo(at.x, at.y, at.x - radius, at.y)
        quadraticTo(at.x, at.y, at.x, at.y - radius)
    }
    drawPath(star, Color(0xFFFFB443))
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
