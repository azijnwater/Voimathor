package fi.voima.thor.ui.setup

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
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

internal val BODY = path(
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
        SealCompanion(mood, size = size, alive = true, cue = line)
        Txt(
            line,
            Modifier.speechBubble(if (Voima.Dark) Voima.Sunken else Voima.Raised).padding(horizontal = 13.dp, vertical = 7.dp),
            style = VoimaType.BodyStrong,
        )
    }
}

/** Voima, drawn from the app logo, with a slow bob, a blink and a per-mood pose. A new [cue] starts the movement again. */
@Composable
internal fun SealCompanion(
    mood: SealMood,
    modifier: Modifier = Modifier,
    size: Dp = 160.dp,
    glowLeft: Color = Voima.Accent,
    glowRight: Color = Voima.Accent,
    wear: SealWear? = LocalSealWear.current,
    alive: Boolean = false,
    cue: Any? = null,
) {
    if (alive) return LivingSeal(mood, cue, modifier.size(size), glowLeft, glowRight, wear)
    val greeting = remember(mood) { Animatable(0f) }
    LaunchedEffect(greeting) {
        greeting.animateTo(1f, tween(1500, easing = LinearEasing))
    }

    Canvas(modifier.size(size)) {
        drawVoima(mood, soft(greeting.value), center, minOf(this.size.width, this.size.height), glowLeft = glowLeft, glowRight = glowRight, shadow = true, wear = wear)
    }
}

/** What a touch or a choice does to Voima, as time since it happened. */
@Stable
private class SealLife {
    var now by mutableFloatStateOf(0f)
    private var at = LONG_AGO
    private var row = 0
    private var touched = false
    /** How high, turned and tall it was when the touch came. The new movement starts from there. */
    private var from = floatArrayOf(0f, 0f, 0f)

    /** The third touch in a row sends Voima over the head. */
    fun poke() {
        if (rolling && now - at < ROLL) return
        from = floatArrayOf(hop, turn, stretch - breath)
        row = if (touched && now - at < 0.9f) row + 1 else 1
        if (row > 3) row = 1
        at = now
        touched = true
    }

    /** Glad with what the player chose. */
    fun nod() {
        if (now - at <= 0.5f) return
        from = floatArrayOf(hop, turn, stretch - breath)
        at = now; row = 0; touched = false
    }

    private val rolling get() = row == 3
    private val since get() = now - at
    val glad get() = touched && since < (if (rolling) 1.3f else 0.9f)
    private val left get() = (1f - since / 0.12f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
    private val breath get() = 1f + 0.014f * sin(now * 1.85f)
    /** How far the hearts are on their way, or 1 when there are none. */
    val hearts get() = if (touched) (since / 1.25f).coerceAtMost(1f) else 1f
    val hop: Float get() {
        val x = (since - 0.08f) / (if (rolling) ROLL - 0.08f else 0.36f)
        return from[0] * left + if (x in 0f..1f) (if (rolling) 25f else 6.5f) * 4f * x * (1f - x) else 0f
    }
    val turn: Float get() {
        if (rolling) return -360f * ((since - 0.08f) / (ROLL - 0.08f)).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }.let { if (it == 1f) 0f else it }
        return from[1] * left + if (touched && since < 2f) 7f * sin(since * 20f) * exp(-4.5f * since) else 0f
    }
    val stretch: Float get() {
        val landing = if (rolling) (since - ROLL).coerceAtLeast(0f) else since
        if (landing > 2f) return breath
        val press = if (rolling && since < ROLL) (since / 0.07f).coerceAtMost(1f) * (1f - since / ROLL) * 0.6f else (landing / 0.06f).coerceAtMost(1f) * exp(-5f * landing) * cos(landing * 16f)
        return breath + from[2] * left - 0.19f * press
    }

    private companion object {
        const val LONG_AGO = -100f
        const val ROLL = 0.78f
    }
}

/** Eased at both ends: a bob or a wave that runs once starts from rest and comes to rest. */
internal fun soft(x: Float) = x * x * (3f - 2f * x)

/** Voima where it sits still: it breathes, blinks, looks around, repeats its movement now and then, and answers a touch. */
@Composable
private fun LivingSeal(mood: SealMood, cue: Any?, modifier: Modifier, glowLeft: Color, glowRight: Color, wear: SealWear?) {
    val life = remember { SealLife() }
    val poses = remember { SealPoses() }
    LaunchedEffect(life) {
        val start = withInfiniteAnimationFrameMillis { it }
        while (true) withInfiniteAnimationFrameMillis { life.now = (it - start) / 1000f }
    }
    val picks = SealStage.picks
    val before = remember { intArrayOf(picks) }
    LaunchedEffect(picks) { if (picks != before[0]) { before[0] = picks; life.nod() } }
    val began = remember(mood, cue) { Snapshot.withoutReadObservation { life.now } }
    Canvas(modifier.pointerInput(life) { awaitEachGesture { awaitFirstDown(); life.poke() } }) {
        val s = life.now - began
        val again = (s - GREETING).coerceAtLeast(0f)
        val phase = when {
            s < GREETING -> soft((s / GREETING).coerceAtLeast(0f))
            mood == SealMood.WAVING || mood == SealMood.PATIENT || mood == SealMood.PEEKING -> soft(((again % 8f - 6.2f) / 1.5f).coerceIn(0f, 1f))
            // Into the steady rhythm from rest.
            else -> (again - 0.6f * (1f - exp(-again / 0.6f))) / 6f % 1f
        }
        val glance = again % 8f
        val look = when {
            glance in 2f..3.1f -> -sin((glance - 2f) / 1.1f * PI).toFloat()
            glance in 3.4f..4.5f -> sin((glance - 3.4f) / 1.1f * PI).toFloat()
            else -> 0f
        }.let { it * (1.5f - 0.5f * it * it) } * 1.3f
        val span = minOf(size.width, size.height)
        drawVoima(
            mood, phase, center, span, turn = life.turn, stretch = life.stretch, shadow = true, glowLeft = glowLeft, glowRight = glowRight,
            wear = wear, hop = life.hop, glad = life.glad, blink = wink((s + 1f) % 4.1f), look = Offset(look, 0f), poses = poses, cue = began, now = life.now,
        )
        val gone = life.hearts
        if (gone < 1f) repeat(6) { i ->
            val seed = i * 0.6180339f % 1f
            val age = (gone * 1.35f - 0.3f * seed).coerceIn(0f, 1f)
            val side = if (i % 2 == 0) 1f else -1f
            val k = span / SPAN
            val at = center + Offset(side * (13f + 11f * seed + 5f * age) + 1.6f * sin(age * 9f + i), -8f - 27f * age * (0.7f + 0.3f * seed)) * k
            drawHeart(at, (2.1f + 1.5f * seed) * k * (age * 6f).coerceAtMost(1f), HEART.copy(alpha = ((1f - age) * 2f).coerceAtMost(1f)))
        }
    }
}

/** How far the eyes are shut, [x] seconds into a blink: quickly down, and a little slower up. */
private fun wink(x: Float) = if (x < 0.07f) soft(x / 0.07f) else soft((1f - (x - 0.09f) / 0.11f).coerceIn(0f, 1f))

private const val GREETING = 1.5f
private val HEART = Color(0xFFFF7F9D)

private fun DrawScope.drawHeart(at: Offset, r: Float, color: Color) = drawPath(Path().apply {
    moveTo(at.x, at.y + r)
    cubicTo(at.x - r * 1.9f, at.y - r * 0.2f, at.x - r * 0.9f, at.y - r * 1.5f, at.x, at.y - r * 0.45f)
    cubicTo(at.x + r * 0.9f, at.y - r * 1.5f, at.x + r * 1.9f, at.y - r * 0.2f, at.x, at.y + r)
    close()
}, color)

/**
 * Voima in a square of [span] pixels around [centre]. [phase] runs from 0 to 1 through the mood's movement, [turn] is in
 * degrees, and [stretch] is how tall Voima is, with a body that gets wider as it gets lower. [hop] is how high over its shadow
 * it is, in the logo's units.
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
    wear: SealWear? = null,
    hop: Float = 0f,
    glad: Boolean = false,
    blink: Float? = null,
    look: Offset = Offset.Zero,
    poses: SealPoses? = null,
    cue: Any? = null,
    now: Float = 0f,
) {
    val wave = sin(phase * 4 * PI).toFloat()
    val posture = posture(mood, wave, phase, blink ?: shutAt(phase), glad, look).let { poses?.follow(it, Triple(mood, glad, cue), now) ?: it }
    val k = span / SPAN
    withTransform({
        translate(centre.x - CENTRE.x * k, centre.y - CENTRE.y * k)
        scale(k, k, pivot = Offset.Zero)
    }) {
        if (mood == SealMood.GLOWING) {
            drawGlow(Offset(38f, 58f), glowLeft)
            drawGlow(Offset(70f, 58f), glowRight)
        }
        val under = 1f - hop / 50f
        if (shadow) drawOval(SHADOW, Offset(54f - 20f * under, 76.5f - 3.8f * under), Size(40f * under, 7.6f * under), alpha = under)
        withTransform({
            if (hop != 0f) translate(0f, -hop)
            if (turn != 0f) rotate(turn, CENTRE)
            if (stretch != 1f) scale(2f - stretch, stretch, Offset(54f, 76f))
        }) {
        withTransform({
            translate(0f, posture.bob)
            // The globe needs the room above the head.
            if (mood == SealMood.WORLDLY) scale(0.84f, 0.84f, Offset(54f, 78f))
            rotate(posture.tilt, CENTRE)
        }) { drawSeal(mood, wave, phase, posture, wear, glad, toss = if (glad) hop * 2.4f else 0f) }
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

/** How far the eyes are shut at [phase] of a movement that brings its own blink. */
private fun shutAt(phase: Float) = soft((1f - abs(phase - 0.75f) / 0.045f).coerceIn(0f, 1f))

/** The parts of Voima that move, in degrees and units of the logo. [shut] and [joy] go from 0 to 1, and [joy] shuts the eyes upwards. */
internal class SealPosture(
    val bob: Float, val right: Float, val left: Float, val tilt: Float, val look: Offset, val shut: Float, val joy: Float, val wink: Float,
) {
    fun to(o: SealPosture, k: Float): SealPosture {
        fun mix(a: Float, b: Float) = a + (b - a) * k
        return SealPosture(
            mix(bob, o.bob), mix(right, o.right), mix(left, o.left), mix(tilt, o.tilt), Offset(mix(look.x, o.look.x), mix(look.y, o.look.y)),
            mix(shut, o.shut), mix(joy, o.joy), mix(wink, o.wink),
        )
    }
}

/** Takes Voima from one posture to the next over a few frames, from however it was at that moment. */
internal class SealPoses {
    private var kind: Any? = null
    private var since = 0f
    private var drawn = 0f
    private var from: SealPosture? = null
    private var seen: SealPosture? = null

    fun follow(next: SealPosture, of: Any, now: Float): SealPosture {
        // Back in time is a new clock, such as that of the next move. A posture from long ago is nothing to move on from.
        if (of != kind || now < since) { from = seen.takeIf { now - drawn < TURN }; kind = of; since = now }
        drawn = now
        val k = ((now - since) / TURN).coerceIn(0f, 1f)
        return (if (k < 1f) from?.to(next, soft(k)) ?: next else next).also { seen = it }
    }

    private companion object {
        const val TURN = 0.18f
    }
}

private fun posture(mood: SealMood, wave: Float, phase: Float, blink: Float, glad: Boolean, aside: Offset): SealPosture {
    // Positive degrees turn clockwise: the right flipper goes down, the left one goes up.
    val right = if (glad) -14f + 10f * sin(phase * 4 * PI).toFloat() else when (mood) {
        SealMood.WAVING -> -18f + wave * 25f
        SealMood.WORLDLY -> -4f + wave * 10f
        SealMood.PROUD -> -24f + wave * 9f
        SealMood.CHEERING, SealMood.PLAYING -> -10f + wave * 8f
        SealMood.PLAYFUL -> wave * 6f
        SealMood.GLOWING -> -10f + wave * 15f
        SealMood.BREEZY -> 12f
        else -> 34f
    }
    val left = if (glad) 54f else when (mood) {
        SealMood.CHEERING, SealMood.PLAYING -> 52f - wave * 8f
        SealMood.WORLDLY -> 58f + wave * 8f
        SealMood.GLOWING -> 34f - wave * 15f
        else -> 0f
    }
    val tilt = when (mood) {
        SealMood.WORLDLY -> wave * 2.5f
        SealMood.PEEKING -> 9f + wave * 3f
        SealMood.BREEZY -> -6f + wave * 3f
        SealMood.SLEEPY -> -7f
        SealMood.PROUD -> -5f
        else -> 0f
    }
    val look = when (mood) {
        SealMood.PEEKING -> Offset(0f, 0.7f)
        SealMood.WORLDLY -> Offset(0f, -0.7f)
        else -> Offset.Zero
    } + aside
    val merry = mood == SealMood.CHEERING || mood == SealMood.PLAYING || (glad && mood != SealMood.SLEEPY)
    // Woken by a touch, a sleeper looks up.
    val shut = if (mood == SealMood.SLEEPY && !glad) 1f else if (mood == SealMood.CHEERING) 0f else blink
    val bob = sin(phase * 2 * PI).toFloat() * (if (mood == SealMood.SLEEPY) 0.4f else 0.9f)
    return SealPosture(bob, right, left, tilt, look, shut, if (merry) 1f else 0f, if (merry || mood == SealMood.PROUD) 1f else 0f)
}

private fun DrawScope.drawSeal(mood: SealMood, wave: Float, phase: Float, posture: SealPosture, wear: SealWear?, glad: Boolean, toss: Float) {
    drawPath(TAIL, FLIPPER_FILL)
    drawPath(TAIL, OUTLINE, style = Stroke(1.4f, join = StrokeJoin.Round))
    drawFlipper(LEFT_FLIPPER, Offset(40f, 63f), posture.left)
    drawFlipper(RIGHT_FLIPPER, Offset(69.5f, 62.6f), posture.right)

    drawPath(BODY, Brush.verticalGradient(listOf(BODY_TOP, BODY_BOTTOM), 34.5f, 76.2f))
    drawPath(BODY, OUTLINE, style = Stroke(1.5f, join = StrokeJoin.Round))
    drawOval(Color(0xB8FFFFFF), Offset(43.2f, 56.3f), Size(21.6f, 17f))

    drawEye(LEFT_EYE + posture.look, posture.shut, posture.joy)
    drawEye(RIGHT_EYE + posture.look, posture.shut, posture.wink)

    drawOval(CHEEK, Offset(40.4f, 50.5f), Size(5.6f, 3.4f))
    drawOval(CHEEK, Offset(62.0f, 50.5f), Size(5.6f, 3.4f))
    drawOval(NOSE, Offset(51.8f, 50.3f), Size(4.4f, 3f))
    drawPath(SMILE, NOSE, style = Stroke(1.35f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(WHISKERS, OUTLINE.copy(alpha = 0.8f), style = Stroke(1f, cap = StrokeCap.Round))
    if (wear != null) drawWear(wear, wave)

    when (mood) {
        SealMood.WORLDLY -> drawGlobe(Offset(54f - wave * 0.8f, 27f - toss), 7.6f, phase)
        SealMood.PROUD, SealMood.CHEERING -> {
            val shine = 3.2f + 0.6f * wave
            drawSparkle(Offset(76f, 38f), shine)
            drawSparkle(Offset(31f, 46f), shine * 0.7f)
        }
        SealMood.SLEEPY -> {
            val drift = sin(phase * 2f * PI).toFloat() * 1.2f
            // Above the cap that Voima sleeps in.
            val up = if (wear == SealWear.NIGHTCAP) Offset(9f, -9f) else Offset.Zero
            if (!glad) {
                drawZ(Offset(70f, 40f - drift) + up, 4f, SLEEP_INK)
                drawZ(Offset(77f, 33f + drift) + up, 5.4f, SLEEP_INK.copy(alpha = 0.75f))
            }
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

/** Open, [shut] or shut with [joy]. In between the lids come over the eye, and what is left of it bends into the line of a shut one. */
private fun DrawScope.drawEye(centre: Offset, shut: Float, joy: Float) {
    val lids = maxOf(shut, joy)
    if (lids < 0.65f) {
        val open = 1f - lids / 0.65f * 0.75f
        drawOval(INK, centre - Offset(2.6f, 2.6f * open), Size(5.2f, 5.2f * open))
        drawCircle(Color.White, 0.95f * open, centre + Offset(-0.75f, -0.9f * open))
        return
    }
    val full = (lids - 0.65f) / 0.35f
    // The line of joy bends up and that of sleep down.
    val bend = (if (joy >= shut) -2.2f else 2f) * full
    val ends = if (joy >= shut) full else 0f
    drawPath(
        Path().apply { moveTo(centre.x - 2.4f, centre.y + ends); quadraticTo(centre.x, centre.y + bend, centre.x + 2.4f, centre.y + ends) },
        INK, style = Stroke(1.3f, cap = StrokeCap.Round),
    )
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
