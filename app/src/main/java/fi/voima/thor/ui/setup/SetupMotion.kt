package fi.voima.thor.ui.setup

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import fi.voima.thor.ui.Motion
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** How a place comes into view, with Voima along for the ride. */
internal enum class Arrival {
    /** Rolling in behind a bank of cloud. */
    CLOUDS,
    /** Pushed in like fresh snow. */
    SNOW,
    /** The sea rises over the last place, and Voima leaps out of it. */
    WAVE,
    /** Blown in, with Voima tumbling in the wind. */
    GUST,
    /** Night comes down, and Voima with it on the moon. */
    NIGHTFALL,
    /** A ring of light opens from the horizon. */
    LIGHT,
}

internal val SetupScene.arrival: Arrival
    get() = when (this) {
        SetupScene.CLOUDS, SetupScene.PEAKS -> Arrival.CLOUDS
        SetupScene.SNOWFALL, SetupScene.FLOES -> Arrival.SNOW
        SetupScene.COAST, SetupScene.UNDERWATER -> Arrival.WAVE
        SetupScene.WIND -> Arrival.GUST
        SetupScene.GLOW, SetupScene.NIGHT -> Arrival.NIGHTFALL
        SetupScene.RAINBOW, SetupScene.SUNSET, SetupScene.SUNRISE -> Arrival.LIGHT
    }

/** One move between two places. [from] is null where setup opened. */
@Stable
internal class SceneChange(val from: SetupScene?, val to: SetupScene, val forward: Boolean, before: SceneChange? = null) {
    /** The change this one interrupts. It goes on underneath, so the picture never cuts to its end. */
    var under: SceneChange? = before?.takeIf { it.from != null && it.progress < 1f }?.also { it.under = null }
        private set
    private val clock = Animatable(if (from == null) 1f else 0f)
    val progress get() = clock.value

    /** Whether the header stands on a night sky: night reaches the top first, and light reaches it last. */
    val night get() = if (from == null || progress > (if (to.arrival == Arrival.LIGHT) 0.62f else 0.3f)) to.night else from.night
    suspend fun run(): Unit = coroutineScope {
        under?.let { launch { it.run(); under = null } }
        if (from != null) clock.animateTo(1f, tween((ARRIVAL_MS * (1f - clock.value)).toInt(), easing = ARRIVAL_EASING))
    }
}

private const val ARRIVAL_MS = 860
private val ARRIVAL_EASING = CubicBezierEasing(0.35f, 0.1f, 0.35f, 1f)

@Composable
internal fun rememberSceneChange(scene: SetupScene, position: Int): SceneChange {
    val last = remember { arrayOfNulls<Pair<SceneChange, Int>>(1) }
    val change = remember(scene) {
        val before = last[0]
        SceneChange(before?.first?.to, scene, position >= (before?.second ?: 0), before?.first).also { last[0] = it to position }
    }
    LaunchedEffect(change) { change.run() }
    return change
}

private val STARLIGHT = Color(0xFFFFF0B0)
private val DEEP_NIGHT = Color(0xFF0B1836)
private val PARTY = listOf(Color(0xFFFF7F9D), Color(0xFFFFB443), Color(0xFF4A8FF0), Color(0xFF34D399), Color(0xFFA78BFA))
private val RINGS = mapOf(
    SetupScene.RAINBOW to listOf(Color(0xFFFF9DB5), Color(0xFFFFC58A), Color(0xFFFFE88F), Color(0xFFA8E6B8), Color(0xFF9CCBFF), Color(0xFFC9B1FF)),
    SetupScene.SUNSET to listOf(Color(0xFFFFF1BE), Color(0xFFFFC964), Color(0xFFFF9E7A)),
    SetupScene.SUNRISE to listOf(Color.White, Color(0xFFFFF29A), Color(0xFFFFC964)),
)

/** The moving edge between two places, and what flies along it. */
internal class ArrivalPainter(private val d: DrawScope, private val change: SceneChange, private val dimmed: Boolean, unit: Float? = null) {
    private val p = change.progress
    private val w = d.size.width
    private val h = d.size.height
    private val u = unit ?: maxOf(w / 832f, h / 468f)
    /** Away from the middle of the move everything is out of view, so nothing appears or stops on screen. */
    private val margin = 150f * u
    private val across = across(p)
    private val side = if (change.forward) 1f else -1f
    private val rising = h + margin - (h + 2 * margin) * p
    private val falling = -margin + (h + 2 * margin) * p
    private val centre = Offset(w / 2f, h * 0.88f)
    private val radius = (hypot(w / 2f, h) + 40f * u) * p

    private fun c(color: Color) = if (dimmed) lerp(color, DEEP_NIGHT.copy(alpha = color.alpha), 0.66f) else color

    /** The part of the screen that already shows the new place. */
    fun shape(): Path = Path().apply {
        when (change.to.arrival) {
            Arrival.CLOUDS, Arrival.SNOW, Arrival.GUST -> {
                val slant = if (change.to.arrival == Arrival.CLOUDS) 0f else 60f * u * side
                val far = if (change.forward) w + 2 * margin else -2 * margin
                moveTo(across + slant, 0f); lineTo(far, 0f); lineTo(far, h); lineTo(across - slant, h); close()
            }
            Arrival.WAVE -> { crest(rising, 0f); lineTo(w, h + margin); lineTo(0f, h + margin); close() }
            Arrival.NIGHTFALL -> addRect(Rect(0f, -margin, w, falling))
            Arrival.LIGHT -> addOval(Rect(centre, radius))
        }
    }

    private fun crest(across: Float, y: Float, shift: Float) = y + 16f * u * sin((across * 2.6f + p * 1.6f + shift) * 2 * PI).toFloat()

    private fun Path.crest(y: Float, shift: Float) {
        for (i in 0..40) crest(i / 40f, y, shift).let { at -> if (i == 0) moveTo(0f, at) else lineTo(w * i / 40f, at) }
    }

    /** The water between two lines of the wave. */
    private fun between(top: Float, topShift: Float, bottom: Float, bottomShift: Float) = Path().apply {
        crest(top, topShift)
        for (i in 40 downTo 0) lineTo(w * i / 40f, crest(i / 40f, bottom, bottomShift))
        close()
    }

    /** What the edge is made of. It lies behind the step, like the places themselves. */
    fun edge() = with(d) {
        when (change.to.arrival) {
            Arrival.CLOUDS -> listOf(0.55f to 0.42f, 0f to 1f).forEach { (ahead, alpha) ->
                repeat(8) { i ->
                    val r = (58f + 26f * ((i * 5) % 4) / 3f) * u
                    drawCircle(c(Color.White).copy(alpha = alpha), r, Offset(across - side * (ahead * 70f + 10f * (i % 3)) * u, h * (i + 0.2f) / 7.4f))
                }
            }
            Arrival.SNOW -> {
                val slant = 60f * u * side
                val drift = Path().apply {
                    moveTo(across + slant, 0f)
                    for (i in 1..24) lineTo(across + slant - 2 * slant * i / 24f - side * 12f * u * (1 + sin(i * 1.7f)), h * i / 24f)
                    lineTo(across - slant + side * 66f * u, h); lineTo(across + slant + side * 66f * u, 0f); close()
                }
                drawPath(drift, c(Color.White).copy(alpha = 0.92f))
                flurry(Color.White, 34)
            }
            Arrival.GUST -> {
                repeat(6) { i ->
                    val y = h * (0.10f + 0.155f * i)
                    val x = across - side * (30f + 46f * (i % 3)) * u
                    val gust = Path().apply {
                        moveTo(x + side * 210f * u, y); cubicTo(x + side * 130f * u, y - 20f * u, x + side * 60f * u, y + 18f * u, x, y)
                        cubicTo(x - side * 34f * u, y - 10f * u, x - side * 26f * u, y - 38f * u, x - side * 6f * u, y - 32f * u)
                    }
                    drawPath(gust, c(Color.White).copy(alpha = 0.95f), style = Stroke((5f + i % 2 * 3f) * u, cap = StrokeCap.Round))
                }
                flurry(Color(0xFFA5DDB8), 16)
            }
            Arrival.WAVE -> {
                // Two swells run ahead of the wave, and the sun shines through its top.
                drawPath(between(rising - 58f * u, 0.45f, rising, 0f), c(Color(0xFF7CCBF2)).copy(alpha = 0.38f))
                drawPath(between(rising - 28f * u, 0.22f, rising, 0f), c(Color(0xFF4FAFEA)).copy(alpha = 0.50f))
                drawPath(between(rising, 0f, rising + 74f * u, 0.1f), Brush.verticalGradient(
                    listOf(c(Color(0xFFD9FBFF)).copy(alpha = 0.80f), c(Color(0xFF9BE4F7)).copy(alpha = 0f)), rising - 10f * u, rising + 78f * u))
                // Foam curls along the edge, and tatters of it hang below.
                drawPath(Path().apply { crest(rising + 3f * u, 0f) }, c(Color.White), style = Stroke(13f * u, cap = StrokeCap.Round))
                repeat(56) { i ->
                    val seed = i * 0.618f % 1f
                    val across = (i + 0.8f * seed) / 56f
                    val y = crest(across, rising, 0f) + 7f * u * sin(i * 2.4f)
                    val r = (4f + 13f * seed * seed + 2f * sin((p * 3 + seed) * 2 * PI).toFloat()) * u
                    drawCircle(c(Color.White), r, Offset(w * across, y))
                    if (i % 2 == 0) drawCircle(c(Color.White).copy(alpha = 0.55f), r * 0.45f, Offset(w * across + 9f * u, y + (24f + 34f * seed) * u))
                }
                repeat(34) { i ->
                    val seed = i * 0.618f % 1f
                    // Each drop leaves the edge in its own time and falls back into it.
                    val flight = (p * 2.4f + i * 0.37f) % 1f
                    val across = (i + 0.5f) / 34f
                    drawCircle(c(Color.White).copy(alpha = 0.95f), (2.2f + 4.6f * seed) * u * (1f - 0.4f * flight),
                        Offset(w * across - side * 34f * flight * u, crest(across, rising, 0f) - (60f + 150f * seed) * u * 4f * flight * (1f - flight) * 0.6f))
                }
            }
            Arrival.NIGHTFALL -> repeat(15) { i ->
                val seed = i * 0.618f % 1f
                val x = w * (i + 0.5f) / 15f
                val y = falling + (6f + 62f * seed) * u
                drawLine(STARLIGHT.copy(alpha = 0.7f), Offset(x, falling - 4f * u), Offset(x, y), 1.6f * u)
                star(Offset(x, y), (8f + 7f * seed) * u)
            }
            Arrival.LIGHT -> {
                val colors = RINGS.getValue(change.to)
                val band = 72f * u / colors.size * (1f - 0.4f * p)
                colors.forEachIndexed { i, color -> drawCircle(c(color), (radius - i * band).coerceAtLeast(0f), centre, style = Stroke(band * 1.06f)) }
                if (change.to == SetupScene.SUNRISE) repeat(30) { i ->
                    val a = PI * (1.04 + 0.92 * (i * 0.618 % 1.0))
                    val r = radius * (0.72f + 0.45f * (i % 5) / 4f)
                    val at = Offset(centre.x + r * cos(a).toFloat(), centre.y + r * sin(a).toFloat())
                    withTransform({ rotate(p * 540f + i * 40f, at) }) {
                        drawRect(PARTY[i % PARTY.size], Offset(at.x - 5f * u, at.y - 3f * u), Size(10f * u, 6f * u))
                    }
                }
            }
        }
    }

    private fun flurry(color: Color, count: Int) = repeat(count) { i ->
        val seed = i * 0.618f % 1f
        val ahead = (20f + 190f * (i * 0.37f % 1f)) * u
        d.drawCircle(c(color).copy(alpha = 0.9f), (2.5f + 5f * seed) * u,
            Offset(across - side * ahead, h * seed + 26f * u * sin((p * 2 + seed) * 2 * PI).toFloat()))
    }

    private fun star(at: Offset, r: Float) = d.drawPath(
        Path().apply {
            moveTo(at.x, at.y - r)
            quadraticTo(at.x, at.y, at.x + r, at.y); quadraticTo(at.x, at.y, at.x, at.y + r)
            quadraticTo(at.x, at.y, at.x - r, at.y); quadraticTo(at.x, at.y, at.x, at.y - r)
        },
        STARLIGHT,
    )

    private fun across(p: Float) = if (change.forward) w + margin - (w + 2 * margin) * p else -margin + (w + 2 * margin) * p

    /**
     * Where this way of arriving carries Voima, when nothing else pulls at it. [time] runs evenly from 0 to 1 over Voima's own
     * crossing, which takes longer than the place does.
     */
    fun ride(time: Float): SealPose = when (change.to.arrival) {
        // Rolling: one turn for every length of the body's edge.
        Arrival.CLOUDS, Arrival.SNOW -> {
            val x = across(time) - side * 82f * u
            SealPose(Offset(x, h * 0.79f - 56f * u * abs(sin(time * 3 * PI)).toFloat()), (x - w / 2f) / (51f * u) * 57.3f, SealMood.PLAYING)
        }
        Arrival.GUST ->
            SealPose(Offset(across(time) - side * 40f * u, h * (0.46f + 0.13f * sin(time * 3 * PI).toFloat())), side * (0.5f - time) * 620f, SealMood.PLAYING)
        // Out of the water on one side and back in on the other, head first both times.
        Arrival.WAVE -> SealPose(
            Offset(w * (0.5f + side * (0.5f - time) * 0.62f), h + 90f * u - h * 0.8f * sin(time * PI).toFloat()),
            side * (time - 0.5f) * 150f, SealMood.CHEERING,
        )
        Arrival.NIGHTFALL -> SealPose(moon(time) - Offset(0f, 14f * u), 9f * sin(time * 3 * PI).toFloat(), SealMood.SLEEPY)
        Arrival.LIGHT -> {
            val up = sin(time * PI).toFloat()
            SealPose(Offset(centre.x, h + 90f * u - (h * 0.62f + 60f * u) * up), side * (time - 0.5f) * 40f, SealMood.CHEERING)
        }
    }

    private fun moon(time: Float) = Offset(w * 0.5f + 40f * u * sin(time * 2 * PI).toFloat(), -54f * u + (h + 200f * u) * time)

    /** The moon Voima comes down on. */
    fun behind(time: Float) {
        if (change.to.arrival != Arrival.NIGHTFALL) return
        val at = moon(time)
        with(d) {
            withTransform({
                rotate(9f * sin(time * 3 * PI).toFloat(), at)
                translate(at.x - 82f * u, at.y - 60f * u); scale(2.8f * u, 2.8f * u, Offset.Zero); rotate(62f, Offset(30f, 30f))
            }) { drawPath(CRESCENT, Color(0xFFF9EEAE)) }
        }
    }
}

private val CRESCENT = Path().apply {
    moveTo(30f, 0f)
    cubicTo(8f, 4f, 0f, 24f, 8f, 41f)
    cubicTo(18f, 62f, 48f, 62f, 58f, 42f)
    cubicTo(38f, 50f, 18f, 30f, 30f, 0f)
    close()
}

internal class SealPose(val at: Offset, val turn: Float, val mood: SealMood)

/**
 * Voima's way from one step to the next. There is one Voima for both screens: it jumps up off the bottom one, crosses the top
 * one with the new place and lands on the bottom one again. A step without Voima on the bottom screen leaves out that end.
 */
@Stable
internal class SealFlight(private val change: SceneChange?, before: SealFlight?, private val lands: Boolean) {
    private val clock = Animatable(0f, Float.VectorConverter)
    private val crosses = change?.from != null
    private val touchdown = if (crosses) CROSSING else 0f
    private val leaps = crosses && change?.to == SetupScene.COAST
    private val end = if (lands) touchdown + SETTLING else if (leaps) touchdown + FALLING_DROPS else touchdown
    /** When Voima goes through the water and where, for a screen of that size. */
    private var splashes: Pair<Size, List<Pair<Float, Float>>>? = null

    /** Where Voima was when this began: that high over its place on the bottom screen, or there on the top one. */
    private val fromBelow = before?.height
    private val fromTop = if (fromBelow == null && before?.crossing == true) before.seen else null
    private var seen: SealPose? = null

    /** How high over its place on the bottom screen Voima is: 1 is just out of sight, under 0 is squashed. Null when it isn't there. */
    val height: Float?
        get() {
            val t = clock.value
            return when {
                fromBelow != null && t < LEAP -> leap(t / LEAP, fromBelow.coerceAtLeast(0f))
                lands && t >= touchdown -> landing(t - touchdown)
                else -> null
            }
        }

    /** On its way off the bottom screen. */
    val leaving get() = fromBelow != null && clock.value < LEAP

    /** On the top screen. */
    val crossing get() = crosses && clock.value.let { it < CROSSING && (fromBelow == null || it >= LEAP) }

    /** Back on the bottom screen. */
    val landed get() = lands && clock.value >= touchdown + FALL

    /** How far what Voima says has popped up. It speaks once it is there. */
    val speech get() = if (!lands) 1f else overshoot((clock.value - touchdown - FALL) / 0.34f)

    suspend fun run() { clock.animateTo(end, tween(((end - clock.value) * 1000).toInt(), easing = LinearEasing)) }
    suspend fun finish() { clock.snapTo(end) }

    fun draw(d: DrawScope) = with(d) {
        if (!crossing || change == null) return@with
        val t = clock.value
        val u = maxOf(size.width / 832f, size.height / 468f)
        val painter = ArrivalPainter(this, change, false)
        val pose = pose(t, size, u, painter)
        seen = SealPose(Offset(pose.at.x / size.width, pose.at.y / size.height), pose.turn, pose.mood)
        painter.behind(t / CROSSING)
        drawVoima(pose.mood, 0.5f, pose.at, SEAL_SIZE * u, turn = pose.turn, wear = change.to.wear)
    }

    /** What Voima does to the water: a splash on the way out and back in, and under water a trail of bubbles. */
    fun drawWater(d: DrawScope) = with(d) {
        val u = maxOf(size.width / 832f, size.height / 468f)
        if (leaps) splashes(size, u).forEach { (time, x) -> splash(Offset(x, size.height * SURFACE), clock.value - time, 1f, u) }
        if (crossing && change?.to == SetupScene.UNDERWATER) {
            val t = clock.value
            bubbles(u) { ago -> (t - ago).takeIf { it > sets }?.let { pose(it, size, u).at } }
        }
    }

    /** When Voima comes onto the top screen. */
    private val sets = if (fromBelow != null) LEAP else 0f

    private fun DrawScope.splashes(size: Size, u: Float): List<Pair<Float, Float>> {
        splashes?.let { (at, list) -> if (at == size) return list }
        val list = mutableListOf<Pair<Float, Float>>()
        var before: Offset? = null
        var t = sets
        while (t < CROSSING) {
            val at = pose(t, size, u).at
            val surface = size.height * SURFACE
            if (before != null && (before.y > surface) != (at.y > surface)) list += t to at.x
            before = at
            t += 1f / 60f
        }
        return list.also { splashes = size to it }
    }

    /** Where Voima is on the top screen at [t]. */
    private fun DrawScope.pose(t: Float, size: Size, u: Float, painter: ArrivalPainter = ArrivalPainter(this, change!!, false)): SealPose {
        val seal = SEAL_SIZE * u
        val hinge = Offset(size.width / 2f, size.height + seal * 0.6f)
        val ride = painter.ride(t / CROSSING)
        var at = ride.at
        var turn = ride.turn
        val start = if (fromBelow != null) SealPose(hinge, 0f, ride.mood) else fromTop?.let { SealPose(Offset(it.at.x * size.width, it.at.y * size.height), it.turn, it.mood) }
        if (start != null) {
            val k = ease((t - if (fromBelow != null) LEAP else 0f) / PULL)
            at = lerp(start.at, at, k) - Offset(0f, size.height * 0.1f * sin(k * PI).toFloat())
            turn = start.turn + (turn - start.turn) * k
        }
        if (lands) {
            // Early enough to turn back before the side edge, and falling at the end, so it is on the next screen at once.
            val k = ((t - CROSSING + HOME) / HOME).coerceIn(0f, 1f).let { it * it }
            at = lerp(at, hinge, k) - Offset(0f, size.height * 0.16f * sin(k * PI).toFloat())
            turn *= 1f - k
        }
        return SealPose(at, turn, ride.mood)
    }

    private fun leap(x: Float, from: Float): Float = when {
        from > 0f -> from + (1f - from) * x
        x < 0.35f -> -0.2f * sin(x / 0.35f * PI).toFloat()
        else -> (x - 0.35f) / 0.65f
    }

    private fun landing(t: Float): Float {
        val x = t / FALL
        // Already falling when it comes in from the top screen.
        if (x < 1f) return 1f - x * (0.6f + 0.4f * x)
        val after = t - FALL
        return if (t >= SETTLING) 0f else -0.24f * sin(after * 11f) * exp(-5f * after)
    }

    private fun ease(x: Float) = x.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }

    private companion object {
        const val LEAP = 0.3f
        const val CROSSING = 1.6f
        /** How long the way off the bottom screen bends Voima's path, and the way back to it. */
        const val PULL = 0.5f
        const val HOME = 0.8f
        const val FALL = 0.3f
        const val SETTLING = 1.3f
        /** How long the last splash goes on where Voima stays off the bottom screen. */
        const val FALLING_DROPS = 0.9f
        /** The height of the water in front, as a share of the screen. */
        const val SURFACE = 0.93f
    }
}

/** Voima's size on the top screen, as large to the eye as on the denser bottom one. */
private const val SEAL_SIZE = 148f

/** Where the bottom screen reads the flight that the top one leads. Null: Voima sits in its place. */
internal object SealStage {
    var flight by mutableStateOf<SealFlight?>(null)

    /** Counts what the player chooses in setup, so the place around it can answer. */
    var picks by mutableIntStateOf(0)

    /** The colours the sky of the Stick lights step takes. */
    var sky by mutableStateOf<Pair<Color, Color>?>(null)
}

/** Voima on the way to the next step, over the steps themselves. It takes no touches. */
@Composable
internal fun SetupTraveller(flight: SealFlight, modifier: Modifier = Modifier) = Canvas(modifier) { flight.draw(this) }

/** What Voima leaves in the water on the way, behind the steps so that no drop is in front of their text. */
@Composable
internal fun SetupWake(flight: SealFlight, modifier: Modifier = Modifier) = Canvas(modifier) { flight.drawWater(this) }

/** A step comes in the way its place does. */
internal fun AnimatedContentTransitionScope<*>.arrivalTransform(arrival: Arrival, forward: Boolean): ContentTransform {
    val way = if (forward) 1 else -1
    val slide = Motion.travel(IntOffset.VisibilityThreshold)
    val shown = fadeIn(tween(Motion.ENTER_MS, delayMillis = Motion.EXIT_MS / 2))
    val gone = fadeOut(Motion.exit())
    val transform = when (arrival) {
        Arrival.CLOUDS, Arrival.SNOW, Arrival.GUST ->
            (slideInHorizontally(slide) { way * it / 3 } + shown) togetherWith (slideOutHorizontally(Motion.enter()) { -way * it / 5 } + gone)
        Arrival.WAVE ->
            (slideInVertically(slide) { it / 2 } + shown) togetherWith (slideOutVertically(Motion.enter()) { -it / 5 } + gone)
        Arrival.NIGHTFALL ->
            (slideInVertically(slide) { -it / 2 } + shown) togetherWith (slideOutVertically(Motion.enter()) { it / 5 } + gone)
        Arrival.LIGHT ->
            (scaleIn(Motion.travel(), 0.72f) + shown) togetherWith (scaleOut(Motion.enter(), 1.08f) + gone)
    }
    return transform.using(SizeTransform(clip = false))
}

/**
 * Setup's very first moment: Voima rolls in, waves under the app's name and jumps down to the bottom screen. Any button or
 * touch ends it.
 */
@Stable
internal class SetupIntro(playing: Boolean) {
    private val clock = Animatable(if (playing) 0f else LENGTH, Float.VectorConverter)
    val seconds get() = clock.value
    val playing get() = seconds < LENGTH

    /** Off the top screen: from here on Voima lands on the bottom one. */
    val landed get() = seconds >= LANDS

    /** Voima has rolled in and says hello. */
    val waving get() = seconds >= ROLL

    /** On the way down to the bottom screen. */
    val jumping get() = seconds >= JUMP

    /** How much of the first step shows. */
    val step get() = ((seconds - LANDS + 0.15f) / 0.35f).coerceIn(0f, 1f)

    suspend fun run() { clock.animateTo(LENGTH, tween(((LENGTH - seconds) * 1000).toInt(), easing = LinearEasing)) }
    suspend fun end() { clock.snapTo(LENGTH) }

    private companion object {
        const val LANDS = JUMP + JUMPING
        const val LENGTH = LANDS + 0.25f
    }
}

@Composable
internal fun SetupIntroScene(intro: SetupIntro, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val style = VoimaType.Title.copy(fontSize = 74.sp, lineHeight = 84.sp, color = Voima.Text)
    val name = remember(style) { NAME.indices.map { measurer.measure(NAME[it].toString(), style) } }
    // Where each letter stands in the whole word, so the spacing between them stays right.
    val places = remember(style) { measurer.measure(NAME, style).let { word -> NAME.indices.map { word.getHorizontalPosition(it, true) } to word.size } }
    Canvas(modifier) {
        val t = intro.seconds
        if (!intro.playing) return@Canvas
        val w = size.width
        val h = size.height
        val u = maxOf(w / 832f, h / 468f)
        val ground = h * 0.70f

        val (xs, word) = places
        name.forEachIndexed { i, letter ->
            val leaving = ((t - JUMP - 0.05f - i * 0.02f) / 0.28f).coerceIn(0f, 1f)
            val pop = overshoot((t - ROLL - 0.1f - i * 0.055f) / 0.34f)
            if (pop <= 0f || leaving >= 1f) return@forEachIndexed
            val at = Offset((w - word.width) / 2f + xs[i], h * 0.15f - 46f * u * leaving * leaving)
            withTransform({ scale(pop, pop, at + Offset(letter.size.width / 2f, letter.size.height * 0.8f)) }) {
                drawText(letter, topLeft = at, alpha = 1f - leaving)
            }
        }

        val rolled = (t / ROLL).coerceAtMost(1f)
        val eased = 1f - (1f - rolled) * (1f - rolled)
        val jump = (t - JUMP) / JUMPING
        // Close by at first, and as large as on every step by the time it jumps off.
        val seal = (205f + (SEAL_SIZE - 205f) * jump.coerceIn(0f, 1f)) * u
        val x = w * (-0.12f + 0.62f * eased)
        val y = when {
            jump > 0f -> ground - (3.4f * jump - 5.6f * jump * jump) * h * 0.42f
            else -> ground - 88f * u * abs(cos(rolled * 2.5 * PI)).toFloat() * (1f - rolled)
        }
        val stretch = when {
            t < ROLL -> 1f
            t < ROLL + 0.5f -> (t - ROLL).let { 1f - 0.24f * cos(it * 17f) * (1f - it / 0.5f) }
            t in JUMP - 0.25f..JUMP -> 1f - 0.22f * sin((t - JUMP + 0.25f) / 0.25f * PI).toFloat()
            jump > 0f -> 1.08f
            else -> 1f
        }
        if (y < h + seal) {
            val mood = if (jump > 0f) SealMood.CHEERING else if (t < ROLL) SealMood.PLAYING else SealMood.WAVING
            drawVoima(mood, soft(((t - ROLL) / 1.3f).coerceIn(0f, 1f)), Offset(x, y), seal, turn = -540f * (1f - eased), stretch = stretch)
        }
        if (t in ROLL..ROLL + 0.55f) puffs((t - ROLL) / 0.55f, Offset(x, ground + seal * 0.33f), u)
    }
}

private const val NAME = "Voimathor"
private const val ROLL = 1.3f
private const val JUMP = 2.6f
private const val JUMPING = 0.75f

/** From 0 to 1 with a little too much on the way. */
private fun overshoot(at: Float): Float {
    val x = at.coerceIn(0f, 1f) - 1f
    return 1f + 2.7f * x * x * x + 1.7f * x * x
}

private fun DrawScope.puffs(p: Float, at: Offset, u: Float) = repeat(10) { i ->
    val way = (i - 4.5f) / 4.5f
    drawCircle(Color.White.copy(alpha = 0.9f * (1f - p)), (15f - 9f * p) * u, at + Offset(way * (40f + 105f * p) * u, -26f * u * p * (1f - abs(way))))
}
