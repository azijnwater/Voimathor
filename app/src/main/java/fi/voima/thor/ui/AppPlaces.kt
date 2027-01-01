package fi.voima.thor.ui

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.compose.ui.graphics.vector.ImageVector
import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.lights.VoimaLights
import fi.voima.thor.ui.components.FocusStrip
import fi.voima.thor.ui.components.RowIcon
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.focusClick
import fi.voima.thor.ui.setup.AppScenery
import fi.voima.thor.ui.setup.Arrival
import fi.voima.thor.ui.setup.SceneChange
import fi.voima.thor.ui.setup.SealMood
import fi.voima.thor.ui.setup.SealPoses
import fi.voima.thor.ui.setup.SealWear
import fi.voima.thor.ui.setup.SetupScene
import fi.voima.thor.ui.setup.arrival
import fi.voima.thor.ui.setup.drawVoima
import fi.voima.thor.ui.setup.soft
import fi.voima.thor.ui.setup.stripSky
import fi.voima.thor.ui.setup.wear
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaTheme
import fi.voima.thor.ui.theme.VoimaType
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * The place a section is in, from the setup step about the same thing, and what Voima does there. [air] is the light it
 * throws on the page, and [drift] what blows along behind the cards when you come in.
 */
private class Place(val scene: SetupScene, val mood: SealMood, val air: Long, val drift: Drift)

private enum class Drift { SPRAY, PETALS, GUSTS, BUBBLES, EMBERS, STARS, GLOWS, SNOW }

private val Dest.place: Place
    get() = when (this) {
        Dest.HOME -> Place(SetupScene.COAST, SealMood.WAVING, 0xFF9AD7FF, Drift.SPRAY)
        Dest.BOTTOM_SCREEN -> Place(SetupScene.RAINBOW, SealMood.PEEKING, 0xFFFFB6D6, Drift.PETALS)
        Dest.POWER -> Place(SetupScene.WIND, SealMood.BREEZY, 0xFF9BE3BD, Drift.GUSTS)
        Dest.SHORTCUTS -> Place(SetupScene.FLOES, SealMood.PLAYING, 0xFF93E4E8, Drift.BUBBLES)
        Dest.CAPTURE -> Place(SetupScene.SUNSET, SealMood.PLAYFUL, 0xFFFFB48C, Drift.EMBERS)
        Dest.SLEEP -> Place(SetupScene.NIGHT, SealMood.SLEEPY, 0xFF8FA6E8, Drift.STARS)
        Dest.LIGHTS -> Place(SetupScene.GLOW, SealMood.GLOWING, 0xFFB79AF0, Drift.GLOWS)
        Dest.SYSTEM -> Place(SetupScene.PEAKS, SealMood.PROUD, 0xFF98DDD9, Drift.SNOW)
    }

/** Where Voima is: from its spot, in widths of the bar and in its own heights, turned by degrees, and how tall. */
internal class Pose(val across: Float, val up: Float, val turn: Float, val stretch: Float = 1f)

/** One switch between sections: the place arrives, Voima goes along and the page comes in from the same side. */
@Stable
internal class SectionMove(from: Dest?, private val to: Dest, before: SectionMove?) {
    private val start: Pose? = before?.seen
    val forward = from == null || to.ordinal > from.ordinal
    val change: SceneChange = SceneChange(from?.place?.scene, to.place.scene, forward, before?.change)
    private val poses: SealPoses = before?.poses ?: SealPoses()
    /** The move this one interrupts, for the light it was in. */
    private var under: SectionMove? = before?.takeIf { it.change.progress < 1f }?.also { it.under = null }
    val arrival get() = change.to.arrival
    private val old = from?.place?.mood
    private val oldAir = from?.place?.air
    private val clock = Animatable(if (from == null) TRIP else 0f)
    private val drift = Animatable(0f)
    val page = Animatable(if (from == null) 1f else 0f)
    /** Where Voima was drawn last. A switch during a move goes on from there: it is the next one's [start]. */
    var seen: Pose? = null
        private set

    suspend fun run() = coroutineScope {
        launch { change.run() }
        launch { drift.animateTo(1f, tween(DRIFT_MS, easing = LinearEasing)) }
        launch { page.animateTo(1f, Motion.travel(0.001f)) }
        clock.animateTo(END, tween(((END - clock.value) * 1000).toInt(), easing = LinearEasing))
    }

    /** The page's own colour in the light of the place, as it is right under the bar. */
    fun ground(surface: Color, dark: Boolean): Color {
        // Pale enough in the light theme that the grey headings read as well as on the plain page.
        fun lit(air: Long) = if (dark) lerp(surface, Color(air), 0.15f) else lerp(surface, lerp(Color(air), Color.White, 0.60f), 0.80f)
        val now = lit(to.place.air)
        if (oldAir == null || change.progress >= 1f) return now
        return lerp(under?.ground(surface, dark) ?: lit(oldAir), now, change.progress.coerceIn(0f, 1f))
    }

    /** That light over the page, gone halfway down, and what blows through it. Behind the rail and the cards. */
    fun drawAir(d: DrawScope, surface: Color, dark: Boolean, left: Color, right: Color) = with(d) {
        val lit = size.height * 0.62f
        drawRect(Brush.verticalGradient(listOf(ground(surface, dark), surface), 0f, lit))
        if (left != Color.Transparent) {
            val reach = size.width * 0.42f
            for ((colour, x) in listOf(left to 0f, right to size.width)) {
                drawCircle(Brush.radialGradient(listOf(colour.copy(alpha = if (dark) 0.20f else 0.22f), colour.copy(alpha = 0f)), Offset(x, 0f), reach), reach, Offset(x, 0f))
            }
        }
        val t = drift.value
        if (t <= 0f || t >= 1f) return@with
        val seen = (t / 0.15f).coerceAtMost(1f) * ((1f - t) / 0.4f).coerceAtMost(1f)
        val u = 1.dp.toPx()
        val side = if (forward) -1f else 1f
        val base = Color(to.place.air)
        val ink = if (dark) base else lerp(base, Color(0xFF3A5A8C), 0.12f)
        repeat(18) { i ->
            // The same spread every time, without a random one that changes between frames.
            val a = (i * 0.618034f + 0.11f) % 1f
            val b = (i * 0.754878f + 0.37f) % 1f
            val big = 0.6f + (i * 0.569840f) % 1f
            val go = t * (0.5f + 0.5f * big)
            fun dot(x: Float, y: Float, r: Float, c: Color = ink, strength: Float = 0.75f) =
                drawCircle(c.copy(alpha = strength * seen), r * u, Offset(((x % 1f) + 1f) % 1f * size.width, y * size.height))
            when (to.place.drift) {
                Drift.SPRAY -> dot(a, b + 0.12f * go * (go * 2 - 1f), 2.4f * big)
                Drift.PETALS -> dot(a + side * 0.12f * go, b + 0.25f * go, 3.2f * big, listOf(ink, Color(0xFFFFCF87), Color(0xFFA9C8FF))[i % 3])
                Drift.GUSTS -> {
                    val x = ((a + side * 0.7f * go) % 1f + 1f) % 1f * size.width
                    val y = b * size.height
                    drawLine(ink.copy(alpha = 0.7f * seen), Offset(x, y), Offset(x + 38f * big * u, y - 2f * u), 2f * u, StrokeCap.Round)
                }
                Drift.BUBBLES -> drawCircle(ink.copy(alpha = 0.8f * seen), 4f * big * u, Offset((a + 0.01f * sin(t * 9f + i)) * size.width, (b - 0.22f * go) * size.height), style = Stroke(1.4f * u))
                Drift.EMBERS -> dot(a + 0.02f * sin(t * 6f + i), b - 0.16f * go, 2f * big)
                Drift.STARS -> dot(a, b, 1.9f * big * (0.6f + 0.4f * sin(t * 14f + i * 2f)))
                Drift.GLOWS -> dot(a, b - 0.06f * go, 3f * big, if (i % 2 == 0 && left != Color.Transparent) left else if (left != Color.Transparent) right else ink, 0.5f)
                Drift.SNOW -> dot(a + 0.015f * sin(t * 7f + i), b + 0.18f * go, 2.6f * big, if (dark) ink else Color.White, 0.9f)
            }
        }
    }

    /** The name is on the left: a place from the right reaches it last, one from the left first. */
    val nameAtNight: Boolean
        get() {
            val scene = change.from ?: return change.to.night
            val reached = when (arrival) {
                Arrival.CLOUDS, Arrival.SNOW, Arrival.GUST -> if (forward) 0.82f else 0.2f
                Arrival.LIGHT -> 0.75f
                Arrival.WAVE, Arrival.NIGHTFALL -> 0.5f
            }
            return if (change.progress > reached) change.to.night else scene.night
        }

    fun drawVoima(d: DrawScope, spot: Offset, span: Float, left: Color, right: Color) = with(d) {
        val t = clock.value
        val x = (t / TRIP).coerceIn(0f, 1f)
        var pose = if (x < 1f) trip(x) else landing(t - TRIP)
        start?.let { s ->
            val k = (t / 0.3f).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
            if (k < 1f) pose = Pose(s.across + (pose.across - s.across) * k, s.up + (pose.up - s.up) * k, s.turn + (pose.turn - s.turn) * k, pose.stretch)
        }
        seen = pose
        val mood = when {
            x >= 1f || old == null -> to.place.mood
            x < 0.12f -> old
            arrival == Arrival.NIGHTFALL && x > 0.5f -> SealMood.SLEEPY
            else -> SealMood.PLAYING
        }
        // Dressed for the new place once the old one is out of sight, and a look at the page as it comes in.
        val clothes = if (x < 0.5f && change.from != null) change.from.wear else change.to.wear
        val glance = ((t - TRIP) / (END - TRIP)).coerceIn(0f, 1f).let { sin(soft(it) * PI).toFloat() }
        // A hat needs room under the edge of the screen. The feet stay where they are.
        val tall = if (clothes == null || clothes == SealWear.SCARF || clothes == SealWear.SHADES) 1f else 0.86f
        drawVoima(
            mood, soft(((t - TRIP) / (END - TRIP)).coerceIn(0f, 1f)), spot + Offset(pose.across * size.width, -pose.up * span + 0.33f * span * (1f - tall)), span * tall,
            turn = pose.turn, stretch = pose.stretch, shadow = pose.turn == 0f && abs(pose.up) < 0.05f, glowLeft = left, glowRight = right,
            wear = clothes, look = Offset(-1.3f * glance, 1.1f * glance), poses = poses, now = t,
        )
    }

    /** Voima's way out of the last place and into this one. */
    private fun trip(x: Float): Pose {
        val side = if (forward) -1f else 1f
        return when (arrival) {
            // Over the whole bar with what pushes it, out on one side and in again on the other.
            Arrival.CLOUDS, Arrival.SNOW, Arrival.GUST -> {
                val gone = if (forward) -1.0f else 0.2f
                val back = if (forward) 0.2f else -1.0f
                val turnAt = if (forward) 0.68f else 0.32f
                val across = if (x < turnAt) gone * (x / turnAt).let { it * it } else back * (1f - (x - turnAt) / (1f - turnAt)).let { it * it }
                val flying = arrival == Arrival.GUST
                Pose(across, if (flying) 0.16f * sin(x * PI).toFloat() + 0.10f * sin(x * 6 * PI).toFloat() else 0.12f * abs(sin(x * 5 * PI)).toFloat(), across * (if (flying) 1080f else 1440f))
            }
            // Head first under the page, and out of it again.
            Arrival.WAVE -> if (x < 0.45f) {
                val k = x / 0.45f
                Pose(side * 0.045f * k, 0.55f * sin(k * 0.9f * PI).toFloat() - 1.5f * k * k, side * 150f * k)
            } else {
                val k = (x - 0.45f) / 0.55f
                Pose(-side * 0.05f * (1f - k), -1.1f * (1f - k) * (1f - k) + 0.45f * sin(k * PI).toFloat(), -side * 40f * (1f - k), 1f + 0.08f * (1f - k))
            }
            // Up out of sight, and slowly down with the night.
            Arrival.NIGHTFALL -> if (x < 0.3f) (x / 0.3f).let { Pose(0f, 1.4f * it * it, 0f, 1f + 0.1f * it) } else {
                val k = (x - 0.3f) / 0.7f
                val sway = sin(k * 2 * PI).toFloat() * (1f - k) * 1.5f
                Pose(0.03f * sway, 1.3f * (1f - k) * (1f - k), 14f * sway)
            }
            // A roll out along the ground and back.
            Arrival.LIGHT -> sin(soft(x) * PI).toFloat().let { Pose(-0.17f * it, 0.10f * abs(sin(x * 4 * PI)).toFloat(), -720f * it) }
        }
    }

    private fun landing(after: Float): Pose = Pose(0f, 0f, 0f, 1f - (if (old == null) 0f else 0.16f * sin(after * 16f) * exp(-7f * after)))

    /** The way the page comes in. It answers from the first moment. */
    fun Modifier.pageArrives(): Modifier = graphicsLayer {
        val left = 1f - page.value
        if (left == 0f) return@graphicsLayer
        // Seen from its first frame: the page before it is gone by then, and an empty one would blink.
        alpha = (0.4f + page.value).coerceIn(0f, 1f)
        when (arrival) {
            Arrival.CLOUDS, Arrival.SNOW, Arrival.GUST -> translationX = left * (if (forward) 1 else -1) * size.width * 0.28f
            Arrival.WAVE -> translationY = left * size.height * 0.35f
            Arrival.NIGHTFALL -> translationY = -left * size.height * 0.35f
            Arrival.LIGHT -> { scaleX = 1f - 0.16f * left; scaleY = scaleX }
        }
    }

    private companion object {
        /** Seconds until Voima lands, and until everything is still. */
        const val TRIP = 0.95f
        const val END = 1.4f
        const val DRIFT_MS = 2200
    }
}

internal fun Modifier.arrives(move: SectionMove): Modifier = with(move) { this@arrives.pageArrives() }

@Composable
internal fun rememberSectionMove(dest: Dest): SectionMove {
    val last = remember { arrayOfNulls<Pair<Dest, SectionMove>>(1) }
    val move = remember(dest) { SectionMove(last[0]?.first, dest, last[0]?.second).also { last[0] = dest to it } }
    LaunchedEffect(move) { move.run() }
    return move
}

/** The app bar: the place the section is in, with Voima standing in it, the name and Close. */
@Composable
internal fun AppBar(dest: Dest, move: SectionMove, compact: Boolean, search: () -> Unit, close: () -> Unit) {
    val dark = Voima.Dark
    val surface = Voima.Surface
    val sticks = stickColours(dest == Dest.LIGHTS)
    val night by remember(move) { derivedStateOf { move.nameAtNight } }
    val over by remember(move) { derivedStateOf { if (move.change.progress > 0.5f) move.change.to else move.change.from ?: move.change.to } }
    StatusBarSky(stripSky(over, dark), lightIcons = dark || over.night)
    Box(Modifier.fillMaxWidth().height(BAR_HEIGHT).clipToBounds()) {
        AppScenery(move.change, dark, { move.ground(surface, dark) }, Modifier.fillMaxSize()) {
            move.drawVoima(
                this, Offset(size.width - 134.dp.toPx(), size.height * 0.90f - SEAL.toPx() * 0.33f), SEAL.toPx(),
                sticks.first, sticks.second,
            )
        }
        VoimaTheme(dark = dark || night) {
            Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(if (compact) dest.label else "Voimathor", style = VoimaType.Title.copy(fontSize = 20.sp, lineHeight = 26.sp), maxLines = 1)
                Spacer(Modifier.weight(1f))
                FocusStrip {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        BarButton(Icons.Rounded.Search, str(R.string.search_settings), search)
                        // Closes the window only; the services (panel, power, sleep) keep running.
                        BarButton(Icons.Rounded.Close, CloseLabel, close)
                    }
                }
            }
        }
    }
}

@Composable
private fun BarButton(icon: ImageVector, label: String, onClick: () -> Unit) = Box(
    Modifier.size(30.dp).focusClick(CircleShape, onClick = onClick).semantics { contentDescription = label },
    contentAlignment = Alignment.Center,
) { RowIcon(icon, size = 24.dp) }

/** Android's status bar goes on with the sky while the bar is there. */
@Composable
private fun StatusBarSky(sky: Color, lightIcons: Boolean) {
    val view = LocalView.current
    val window = (view.context as? android.app.Activity)?.window ?: return
    val ground = Voima.Surface.toArgb()
    val dark = Voima.Dark
    fun paint(color: Int, light: Boolean) {
        window.statusBarColor = color
        WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !light
    }
    SideEffect { paint(sky.toArgb(), lightIcons) }
    val back by rememberUpdatedState { paint(ground, dark) }
    DisposableEffect(Unit) { onDispose { back() } }
}

/** The page in the light of its place: the sky above goes on over it, faintly. On Lights it is the light of the sticks. */
@Composable
internal fun Modifier.inTheAir(dest: Dest, move: SectionMove): Modifier {
    val dark = Voima.Dark
    val surface = Voima.Surface
    val sticks = stickColours(dest == Dest.LIGHTS)
    return drawBehind { move.drawAir(this, surface, dark, sticks.first, sticks.second) }
}

/** The colours of the sticks as they are set, for Voima to stand between. */
@Composable
private fun stickColours(shown: Boolean): Pair<Color, Color> {
    if (!shown) return Color.Transparent to Color.Transparent
    val ctx = LocalContext.current
    val look = remember { VoimaLights.of(ctx).state }.collectAsState().value.look.colours
    return Color(look.left.r, look.left.g, look.left.b) to Color(look.right.r, look.right.g, look.right.b)
}

private val BAR_HEIGHT = 44.dp
private val SEAL = 50.dp

/**
 * The rail's selected mark. It slides to the next item, and jumps when it couldn't be there in time: while a shoulder button is
 * held, and from one end of the rail to the other.
 */
@Stable
internal class GlidingPill(private val now: () -> Long = SystemClock::uptimeMillis) {
    val top = Animatable(-1f)
    var size = Size.Zero
        private set
    private var movedAt = 0L

    /** To [y] in a rail of height [rail]. */
    fun move(y: Float, rail: Int, item: Size, scope: CoroutineScope) {
        val first = size.width != item.width
        size = item
        if (top.targetValue == y) return
        val soon = now() - movedAt < STEPS_MS
        movedAt = now()
        // At once, and not in the next frame, so the mark never shows behind the item's colour.
        if (first || soon || abs(y - top.value) > 0.75f * rail) scope.launch(start = CoroutineStart.UNDISPATCHED) { top.snapTo(y) }
        else scope.launch { top.animateTo(y, Motion.slide()) }
    }

    private companion object {
        /** Steps closer together than this are one movement. A held button repeats every 50 ms. */
        const val STEPS_MS = 250L
    }
}

@Composable
internal fun Modifier.pillStop(pill: GlidingPill): Modifier {
    val scope = rememberCoroutineScope()
    return onPlaced { at ->
        pill.move(at.positionInParent().y, at.parentLayoutCoordinates?.size?.height ?: 0, Size(at.size.width.toFloat(), at.size.height.toFloat()), scope)
    }
}

internal fun Modifier.glidingPill(pill: GlidingPill, color: Color): Modifier = drawBehind {
    if (pill.top.value >= 0f) drawRoundRect(color, Offset(0f, pill.top.value), pill.size, CornerRadius(18.dp.toPx()))
}
