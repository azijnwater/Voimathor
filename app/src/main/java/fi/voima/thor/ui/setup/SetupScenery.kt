package fi.voima.thor.ui.setup

import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/** The place each setup step is in: one day on the ice, from the morning clouds to the night and the next sunrise. */
internal enum class SetupScene(val sky: List<Long>, val night: Boolean = false) {
    CLOUDS(listOf(0xFFA5DAFF, 0xFFD6F0FF, 0xFFFFF4DF)),
    COAST(listOf(0xFFB4E3FF, 0xFFDDF4FF, 0xFFFFFAEC)),
    PEAKS(listOf(0xFFB3E8E6, 0xFFDDF7F3, 0xFFF6FFFB)),
    SNOWFALL(listOf(0xFFC2CEFA, 0xFFDFE5FF, 0xFFF4F4FF)),
    RAINBOW(listOf(0xFFFFD0E4, 0xFFFFE4EA, 0xFFFFF5E8)),
    FLOES(listOf(0xFFB5EEF0, 0xFFDDFAF8, 0xFFF2FFFC)),
    UNDERWATER(listOf(0xFFC6F0FF, 0xFFBDEAF7, 0xFF9FD9F0)),
    WIND(listOf(0xFFBFEFD6, 0xFFE0F9EA, 0xFFFAFFF0)),
    GLOW(listOf(0xFF17133F, 0xFF33225F, 0xFF5A2F6B), night = true),
    SUNSET(listOf(0xFFFFC2A1, 0xFFFFDDBF, 0xFFFFF1D6)),
    NIGHT(listOf(0xFF0D1F40, 0xFF15356A, 0xFF1D4A86), night = true),
    SUNRISE(listOf(0xFFBFE6FF, 0xFFFFF3CF, 0xFFFFDF9A)),
}

internal val Step.scene: SetupScene
    get() = when (this) {
        Step.LANGUAGE -> SetupScene.CLOUDS
        Step.WELCOME -> SetupScene.COAST
        Step.ACCESS -> SetupScene.PEAKS
        Step.MEET_PANEL -> SetupScene.SNOWFALL
        Step.PICK_LOOK -> SetupScene.RAINBOW
        Step.CUSTOMIZE_TILES -> SetupScene.FLOES
        Step.BOTH_SCREENS -> SetupScene.UNDERWATER
        Step.COOLING -> SetupScene.WIND
        Step.LIGHTS -> SetupScene.GLOW
        Step.REPLAY -> SetupScene.SUNSET
        Step.SLEEP -> SetupScene.NIGHT
        Step.FINISH -> SetupScene.SUNRISE
    }

/**
 * The moving picture behind a step. Only the drawing follows the clock, so nothing recomposes while it moves. The northern
 * lights take the colours of the [sticks], and water answers a finger.
 */
@Composable
internal fun SetupScenery(change: SceneChange, dark: Boolean, modifier: Modifier = Modifier, sticks: Pair<Color, Color>? = null) {
    var seconds by remember { mutableFloatStateOf(0f) }
    val light = remember { SkyLight(sticks ?: SkyLight.STICKS) }
    LaunchedEffect(sticks) { if (sticks != null) light.turn(sticks) }
    val water = remember(change.to) { WaterTouch() }
    val doings = remember { mutableMapOf<SetupScene, Doings>() }
    val picks = SealStage.picks
    val before = remember(change.to) { intArrayOf(picks) }
    LaunchedEffect(picks) { if (picks != before[0]) { before[0] = picks; doings.of(change.to).pick(seconds) } }
    LaunchedEffect(Unit) {
        val start = withInfiniteAnimationFrameMillis { it }
        while (true) withInfiniteAnimationFrameMillis { seconds = (it - start) / 1000f }
    }
    Canvas(modifier.clipToBounds().then(if (change.to.water) Modifier.touchesWater(water) else Modifier)) {
        water.tick(seconds)
        fun show(scene: SetupScene) = Painter(this, dark && !scene.night, seconds, light = light, water = water.takeIf { scene == change.to }, doings = doings.of(scene)).paint(scene)
        drawChange(change, { ArrivalPainter(this, it, dark && !it.to.night) }, ::show)
    }
}

/** The new place over the last one, or over the change that brings the last one. */
private fun DrawScope.drawChange(change: SceneChange, painter: (SceneChange) -> ArrivalPainter, show: (SetupScene) -> Unit) {
    if (change.from == null || change.progress >= 1f) return show(change.to)
    val under = change.under
    if (under != null) drawChange(under, painter, show) else show(change.from)
    val arrival = painter(change)
    clipPath(arrival.shape()) { show(change.to) }
    arrival.edge()
}

private fun MutableMap<SetupScene, Doings>.of(scene: SetupScene) = getOrPut(scene) { Doings(scene) }

/** Whether a finger can reach the sea there. */
private val SetupScene.water get() = this == SetupScene.COAST || this == SetupScene.FLOES || this == SetupScene.SUNSET

private fun Modifier.touchesWater(water: WaterTouch) = pointerInput(water) {
    awaitEachGesture {
        val down = awaitFirstDown()
        if (down.position.y < size.height * 0.6f) return@awaitEachGesture
        val gap = size.height * 0.10f
        water.touch(down.position, tap = true, gap)
        while (true) {
            val finger = awaitPointerEvent().changes.firstOrNull { it.id == down.id && it.pressed } ?: break
            water.touch(finger.position, tap = false, gap)
        }
    }
}

/**
 * The place a section of the app is in, as the strip behind its top bar, down to the [ground] the page has there. It moves while the place arrives and comes to
 * rest a few seconds later, so an open page draws nothing.
 */
@Composable
internal fun AppScenery(change: SceneChange, dark: Boolean, ground: () -> Color, modifier: Modifier = Modifier, voima: DrawScope.() -> Unit) {
    var seconds by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(change) {
        val from = seconds
        val start = withFrameMillis { it }
        var x = 0f
        while (x < 1f) withFrameMillis {
            x = ((it - start) / REST_MS).coerceAtMost(1f)
            seconds = from + (x - x * x / 2f) * REST_MS / 1000f
        }
    }
    Canvas(modifier.clipToBounds()) {
        fun show(scene: SetupScene) = Painter(this, dark && !scene.night, seconds, strip = true).paintStrip(scene)
        drawChange(change, { ArrivalPainter(this, it, dark && !it.to.night, size.height / 90f) }, ::show)
        voima()
        // The page rises into the picture, so Voima stands on the page itself and dives behind it.
        drawPath(Path().apply {
            moveTo(0f, size.height); lineTo(0f, size.height * 0.95f)
            cubicTo(size.width * 0.30f, size.height * 1.02f, size.width * 0.55f, size.height * 0.97f, size.width * 0.72f, size.height * 0.88f)
            cubicTo(size.width * 0.82f, size.height * 0.83f, size.width * 0.92f, size.height * 0.84f, size.width, size.height * 0.92f)
            lineTo(size.width, size.height); close()
        }, ground())
    }
}

/** The colour at the very top of [scene]'s strip, for Android's status bar over it. */
internal fun stripSky(scene: SetupScene, dark: Boolean): Color =
    Color(scene.sky.first()).let { if (dark && !scene.night) lerp(it, NAVY, 0.84f - STRIP_DIM_LESS) else it }

/** [scene] as a still picture, with its night kept for those that have one. */
internal fun DrawScope.drawStill(scene: SetupScene) {
    Painter(this, dimmed = false, t = 0f).paint(scene)
    inhabit(scene)
}

/** One piece of the scenery with its foot at the origin, [unit] pixels to each of the drawings' own units. */
internal enum class SceneryPart { PINE, IGLOO, CLOUD, BALLOON }

internal fun DrawScope.drawSceneryPart(part: SceneryPart, unit: Float) = Painter(this, dimmed = false, t = 0f, unit = unit).piece(part)

/** The bay on which a player places the stick lights: every part of it has a strong colour of its own, at dusk and at [night]. */
internal fun DrawScope.drawBay(night: Boolean) = Painter(this, dimmed = false, t = 0f).bay(night)

/** How many of the scenes' own units the strip is high. */
private const val STRIP = 135f
/** Dimmed as far as a whole screen, the strips would all be the same navy. */
private const val STRIP_DIM_LESS = 0.16f
private const val REST_MS = 1400f

private fun path(d: String): Path = PathParser().parsePathString(d).toPath()

// The website's drawings (site/art), in their own units.
private val CLOUD = path("M0 113q10-21 59-24Q71 46 109 57q12-69 82-54 35 6 44 48 47-3 62 35 45 0 56 26Z")
private val GLINT = path("M0-15Q1-1 12 0 1 1 0 15-1 1-12 0-1-1 0-15")
private val BIRD = path("M0 0Q15-4 23 8 29-8 47-8 32-4 25 15Q17 4 0 0")
private val MOON = path("M268 17a40 40 0 1 0 45 52c-31 13-60-23-45-52Z")
private val FAR_PEAKS = path("M0 123V78l87-58 73 61 39-23 47 26 41-15 41 23 37-6 41 13 27-9 25 11 75 13 57-10 27 4 22-4 80 20Z")
private val FAR_SNOW = path("m50 45 37-25 73 61-64-36-5 10-16-11-26 13zm110 36 39-23 47 26-44-13-8 9-7-5zm86 3 41-15 41 23-38-11-10 4-5-5Z")
private val NEAR_PEAKS = path("M0 124V21l47 27 14 26 47 14 48 22 58-19 39 15 66 8 29 10Z")
private val NEAR_SNOW = path("M0 17 47 48 61 74 108 88 73 84 54 77 30 49 23 58 16 44 0 46Z")
private val FLOE_SIDE = path("M16 33 60 15l97-6 64 16-4 17-44 12-103-1-45-7Z")
private val FLOE_SHINE = path("m16 33 27 2 5 15-23-4Zm64 5 57-6-2 23-53-2zm102-6 39-7-4 17-25 8Z")
private val FLOE_TOP = path("M8 32 54 13l45-4 14 3 50-6 66 18-51 16-55-1-22 5-46-5Z")
private val VEIL = path("M531 0H1700V286C1403 123 1198 446 973 266S748 175 531 0")
private val RIDGE = path("m0 612 118-76 147 91 70-18 134 58h750l100-62 56 13 147-113 78 71v134H0")
private val RIDGE_SNOW = path("m35 590 83-54 147 91-120-55-8 9-27-23zm1340 28 147-113 78 71-70-34-4 19-16-16-42 44 8-24z")

private val NAVY = Color(0xFF081C44)
private val SNOW = listOf(Color.White, Color(0xFFDDF3FF))
private val SEA = listOf(Color(0xFF9FE3F5), Color(0xFF6CC5F2), Color(0xFF4FA6EC))
private val CONFETTI = listOf(Color(0xFFFF7F9D), Color(0xFFFFB443), Color(0xFF4A8FF0), Color(0xFF34D399), Color(0xFFA78BFA))
private val RAINBOW = listOf(Color(0xFFFF9DB5), Color(0xFFFFC58A), Color(0xFFFFE88F), Color(0xFFA8E6B8), Color(0xFF9CCBFF), Color(0xFFC9B1FF))

/** Draws one scene. [t] is in seconds, and at 0 every scene is complete. Positions are fractions of the screen. */
private class Painter(
    private val d: DrawScope, private val dimmed: Boolean, private val t: Float, private val strip: Boolean = false,
    private val light: SkyLight = SkyLight(SkyLight.STICKS), private val water: WaterTouch? = null, private val doings: Doings? = null,
    unit: Float? = null,
) {
    private val w = d.size.width
    private val h = d.size.height
    /** One dp on the Thor's top screen, larger where the screen is. */
    private val u = unit ?: if (strip) h / STRIP else maxOf(w / 832f, h / 468f)

    private val life by lazy { SetupLife(d, t, u, doings) { c(it) } }

    /** The light that falls on what is drawn next, and how strongly it colours it. */
    private var cast = Color.Transparent
    private var castShare = 0f

    private fun c(color: Color, share: Float = 0.76f) = when {
        dimmed -> lerp(color, NAVY.copy(alpha = color.alpha), if (strip) share - STRIP_DIM_LESS else share)
        castShare > 0f -> lerp(color, cast.copy(alpha = color.alpha), castShare)
        else -> color
    }
    private fun cast(color: Color, share: Float) { cast = color; castShare = share }
    private fun down(colors: List<Color>, from: Float, to: Float) = Brush.verticalGradient(colors.map { c(it) }, from, to)
    private fun wave(period: Float, shift: Float = 0f) = sin((t / period + shift) * 2 * PI).toFloat()

    private inline fun at(x: Float, y: Float, scale: Float, flip: Boolean = false, stretch: Float = 1f, draw: DrawScope.() -> Unit) = d.withTransform({
        translate(x * w, y * h)
        scale(scale * u * (if (flip) -1 else 1), scale * u * stretch, Offset.Zero)
    }) { draw() }

    fun paint(scene: SetupScene) {
        d.drawRect(Brush.verticalGradient(scene.sky.map { c(Color(it), 0.84f) }))
        when (scene) {
            SetupScene.CLOUDS -> {
                sun(0.86f, 0.30f, 34f)
                cloud(-0.05f, 0.16f, 0.62f, 0.9f, 23f)
                cloud(0.60f, 0.05f, 0.42f, 0.75f, 31f)
                cloud(0.80f, 0.27f, 0.60f, 1f, 27f)
                birds(0.17f, 0.15f)
                life.balloon(0.345f, 0.40f, 0.76f)
                listOf(-0.10f to 0.95f, 0.16f to 0.74f, 0.38f to 0.90f, 0.62f to 0.78f, 0.80f to 1.05f)
                    .forEachIndexed { i, (x, s) -> cloud(x, 0.98f - 0.235f * s, s, 0.95f, 19f + 4 * i) }
            }
            SetupScene.COAST -> {
                sun(0.13f, 0.27f, 27f)
                cloud(0.66f, 0.09f, 0.45f, 0.85f, 29f)
                cloud(0.22f, 0.12f, 0.30f, 0.7f, 21f)
                peaks(0f, 0.86f, 0.80f)
                peaks(1f, 0.86f, 1.02f, flip = true)
                sea(0.855f)
                glitter(0.13f, 0.865f, 30f, 7, Color(0xFFFFF6CF))
                rings(0.855f)
                floe(0.31f, 0.86f, 0.32f, 0f)
                floe(0.60f, 0.915f, 0.42f, 0.4f)
                glints(0.86f)
            }
            SetupScene.PEAKS -> {
                cloud(0.40f, 0.10f, 0.34f, 0.8f, 14f)
                birds(0.26f, 0.17f)
                peaks(0f, 0.90f, 1.9f)
                peaks(1f, 0.90f, 1.65f, flip = true)
                life.mist(0.76f)
                hill(0.86f, 0.035f, 0.2f)
                life.fox(0.850f, 0.872f, 0.82f)
                listOf(0.02f to 1.2f, 0.065f to 0.85f, 0.105f to 1.05f, 0.90f to 0.95f, 0.94f to 1.3f, 0.985f to 0.9f)
                    .forEach { (x, s) -> pine(x, 0.90f, s) }
            }
            SetupScene.SNOWFALL -> {
                hill(0.80f, 0.045f, 0.55f, Color(0xFFD5DDFB))
                hill(0.86f, 0.03f, 0.1f)
                life.iglooLight(0.44f, 0.90f)
                life.smoke(0.44f, 0.90f - 41f * u / h)
                igloo(0.44f, 0.90f)
                life.penguins({ x -> h * (0.86f + 0.03f * sin((x * 1.35f + 0.1f) * 2 * PI).toFloat()) }, 0.47f)
                snowfall()
                life.nearSnow()
            }
            SetupScene.RAINBOW -> {
                val radius = 0.487f * w
                val band = 15f * u
                RAINBOW.forEachIndexed { i, color ->
                    // It fades out where the clouds begin: they are too thin to hide it, and they drift.
                    val fade = Brush.verticalGradient(0.64f to c(color).copy(alpha = 0.72f), 0.81f to c(color).copy(alpha = 0f), startY = 0f, endY = h)
                    d.drawCircle(fade, radius - i * band, Offset(w / 2f, h * 1.06f), style = Stroke(band * 1.03f))
                }
                life.shine(Offset(w / 2f, h * 1.06f), radius, band, RAINBOW.size)
                cloud(-0.10f, 0.72f, 0.86f, 1f, 26f)
                cloud(0.72f, 0.70f, 0.92f, 1f, 31f)
                cloud(0.05f, 0.07f, 0.34f, 0.8f, 22f)
                sparkle(0.90f, 0.20f, 0.8f, 0f); sparkle(0.06f, 0.42f, 0.6f, 0.4f); sparkle(0.95f, 0.47f, 0.5f, 0.7f)
            }
            SetupScene.FLOES -> {
                cloud(0.72f, 0.07f, 0.36f, 0.8f, 27f)
                sea(0.66f, listOf(Color(0xFFC5F3F4), Color(0xFF9BE3EC), Color(0xFF63C6E4)))
                floe(-0.05f, 0.67f, 0.80f, 0.1f)
                floe(0.80f, 0.66f, 0.90f, 0.5f)
                floe(0.005f, 0.84f, 0.55f, 0.3f)
                floe(0.33f, 0.885f, 0.80f, 0.8f)
                floe(0.72f, 0.82f, 0.45f, 0.6f)
                rings(0.66f)
                life.whale(0.25f, 0.865f, 0.80f)
                glints(0.85f)
            }
            SetupScene.UNDERWATER -> underwater()
            SetupScene.WIND -> {
                cloud(0.68f, 0.08f, 0.36f, 0.85f, 14f)
                hill(0.78f, 0.05f, 0.35f, Color(0xFFBDE8CC))
                turbine(0.075f, 0.86f, 1.12f, 0f)
                turbine(0.925f, 0.88f, 1.35f, 0.4f)
                turbine(0.84f, 0.82f, 0.62f, 0.2f)
                life.kite(0.13f, 0.22f, 0.8f, Offset(0.20f, 0.90f))
                hill(0.87f, 0.03f, 0.8f, Color(0xFFDDF6E2))
                life.grass { x -> h * (0.87f + 0.03f * sin((x * 1.35f + 0.8f) * 2 * PI).toFloat()) }
                d.friend(Friend.CHICK, Offset(0.196f * w, h * 0.925f), 40f * u, 0.10f * abs(wave(1.7f)), 5f * wave(3.4f), 60f + 10f * wave(1.3f)) { c(it) }
                gusts()
                life.seeds()
            }
            SetupScene.GLOW -> {
                stars(0.7f)
                aurora(light)
                d.shootingStar(t, u)
                glow(0.05f, 0.80f, light.at(0f), 0f)
                glow(0.95f, 0.80f, light.at(1f), 0.5f)
                ridge(Color(0xFF3A2A66), Color(0xFF6B4E95), light)
            }
            SetupScene.SUNSET -> {
                sun(0.5f, 0.80f, 92f)
                cloud(-0.04f, 0.18f, 0.52f, 0.85f, 27f, Color(0xFFFFE9E4))
                cloud(0.76f, 0.10f, 0.50f, 0.85f, 33f, Color(0xFFFFE9E4))
                birds(0.12f, 0.48f); birds(0.88f, 0.42f)
                sea(0.83f, listOf(Color(0xFFFFC9A0), Color(0xFFF59E9A), Color(0xFFB98AC2)))
                mirrored(0.5f, 0.832f, 128f)
                glitter(0.5f, 0.85f, 104f, 9, Color(0xFFFFF1BE))
                life.dolphins(0.90f)
                rings(0.83f)
            }
            SetupScene.NIGHT -> {
                stars(1f)
                val sky = SkyLight(SkyLight.NIGHT)
                aurora(sky)
                d.shootingStar(t, u)
                at(0.075f, 0.13f, 0.62f) { translate2(-268f, -17f) { drawPath(MOON, Color(0xFFF9EEAE)) } }
                if (w > h * 1.4f) life.constellation(0.927f, 0.187f, 1.35f) else life.constellation(0.85f, 0.20f, 2.2f)
                ridge(Color(0xFF152E5D), Color(0xFF638ABF), sky)
            }
            SetupScene.SUNRISE -> {
                val centre = Offset(w / 2f, h * 0.90f)
                d.rotate(t * 2.5f % 360f, centre) {
                    repeat(12) { i ->
                        val a = i * PI / 6
                        val r = 1.2f * w
                        drawPath(Path().apply {
                            moveTo(centre.x, centre.y)
                            lineTo(centre.x + r * cos(a).toFloat(), centre.y + r * sin(a).toFloat())
                            lineTo(centre.x + r * cos(a + 0.24).toFloat(), centre.y + r * sin(a + 0.24).toFloat())
                            close()
                        }, c(Color.White).copy(alpha = 0.42f))
                    }
                }
                sun(0.5f, 0.88f, 78f)
                life.fireworks()
                hill(0.86f, 0.03f, 0.3f)
                life.party { x -> h * (0.86f + 0.03f * sin((x * 1.35f + 0.3f) * 2 * PI).toFloat()) }
                confetti()
            }
        }
    }

    fun piece(part: SceneryPart) = when (part) {
        SceneryPart.PINE -> pine(0f, 0f, 1f)
        SceneryPart.IGLOO -> igloo(0f, 0f)
        SceneryPart.CLOUD -> cloud(0f, 0f, 1f, 1f, 1f)
        SceneryPart.BALLOON -> life.balloon(0f, 0f, 1f)
    }

    fun bay(night: Boolean) {
        val sky = if (night) listOf(Color(0xFF0D1F40), Color(0xFF14265E), Color(0xFF1E2F74)) else listOf(Color(0xFF2F3FB4), Color(0xFF9A4FC4), Color(0xFFFF6F91), Color(0xFFFFB04D))
        d.drawRect(Brush.verticalGradient(sky, 0f, 0.60f * h))
        if (night) {
            stars(1f)
            val light = SkyLight(Color(0xFF1CFF9C) to Color(0xFFFF4DB4))
            d.curtain(light, 0f, 0.50f, 0.44f, 0.37f, 0.60f)
            d.curtain(light, 0f, 0.64f, 0.56f, 0f, 1f)
            at(0.55f, 0.08f, 0.70f) { translate2(-268f, -17f) { drawPath(MOON, Color(0xFFF9EEAE)) } }
        } else {
            sun(0.52f, 0.52f, 62f)
            cloud(0.36f, 0.10f, 0.42f, 0.85f, 29f, Color(0xFFFF9EC0))
            cloud(0.60f, 0.24f, 0.34f, 0.8f, 33f, Color(0xFFFFC09A))
            cloud(0.06f, 0.27f, 0.46f, 0.8f, 27f, Color(0xFFFF9EC0))
            birds(0.42f, 0.33f)
        }
        // The peaks lie furthest back, so they take most of the light.
        cast(if (night) Color(0xFF26307E) else Color(0xFF6A2FA0), if (night) 0.62f else 0.58f)
        peaks(0f, 0.61f, 0.86f)
        peaks(1f, 0.61f, 0.94f, flip = true)
        cast(Color.Transparent, 0f)
        sea(0.60f, if (night) listOf(Color(0xFF1FB5B0), Color(0xFF1668B4), Color(0xFF123A8C)) else listOf(Color(0xFFFF9A78), Color(0xFF9A6FE0), Color(0xFF1E86E6), Color(0xFF0D55B8), Color(0xFF0D55B8)))
        if (!night) {
            mirrored(0.52f, 0.602f, 74f)
            glitter(0.52f, 0.615f, 40f, 6, Color(0xFFFFF1BE))
        }
        cast(if (night) Color(0xFF2C6BC8) else Color(0xFFFF9EC0), if (night) 0.38f else 0.14f)
        floe(0.27f, 0.63f, 0.34f, 0.2f)
        floe(0.63f, 0.66f, 0.46f, 0.6f)
        floe(0.38f, 0.72f, 0.40f, 0.9f)
        cast(if (night) Color(0xFF3350B0) else Color(0xFFF7A8D0), if (night) 0.55f else 0.22f)
        hill(0.815f, 0.030f, 0.30f)
        cast(if (night) Color(0xFF123F62) else Color(0xFF0F8F5C), if (night) 0.35f else 0.62f)
        listOf(0.845f to 1.25f, 0.985f to 1.9f, 0.90f to 1.65f, 0.945f to 1.3f).forEachIndexed { i, (x, s) -> pine(x, 0.86f + 0.025f * i, s) }
        cast(if (night) Color(0xFF3F63C8) else Color(0xFFFFB9D0), if (night) 0.30f else 0.16f)
        life.iglooLight(0.29f, 0.875f)
        igloo(0.29f, 0.875f)
        life.smoke(0.29f, 0.875f - 41f * u / h)
        d.friend(Friend.PENGUIN, Offset(0.755f * w, 0.915f * h), 50f * u, lean = -4f) { c(it) }
        d.friend(Friend.CHICK, Offset(0.800f * w, 0.945f * h), 34f * u, lean = -5f) { c(it) }
        fireplace(0.665f, 0.925f)
    }

    /** A campfire without its flames, and the warmth around it. */
    private fun fireplace(x: Float, y: Float) {
        val centre = Offset(x * w, (y - 0.03f) * h)
        d.drawCircle(Brush.radialGradient(listOf(Color(0xFFFF8A2B).copy(alpha = 0.85f), Color(0xFFFF7A3D).copy(alpha = 0f)), centre, 86f * u), 86f * u, centre)
        at(x, y, 1f) {
            drawOval(Color(0xFF7A4A5E).copy(alpha = 0.35f), Offset(-34f, -7f), Size(68f, 15f))
            listOf(-1f, 1f).forEach { side ->
                drawLine(Color(0xFF7A4B34), Offset(-22f * side, 2f), Offset(18f * side, -8f), 8.5f, StrokeCap.Round)
                drawCircle(Color(0xFFE3B583), 3f, Offset(-22f * side, 2f))
            }
        }
    }

    /** The same places in the strip behind the app's top bar. The name stands on the left, Voima on the right. */
    fun paintStrip(scene: SetupScene) {
        d.drawRect(Brush.verticalGradient(scene.sky.map { c(Color(it), 0.84f) }))
        when (scene) {
            SetupScene.COAST -> {
                sun(0.44f, 0.40f, 25f)
                cloud(0.27f, 0.16f, 0.42f, 0.85f, 21f)
                cloud(0.56f, 0.08f, 0.50f, 0.85f, 29f)
                range(0.70f, 0.82f, 0.62f)
                sea(0.76f)
                floe(0.34f, 0.80f, 0.42f, 0f)
                floe(0.55f, 0.84f, 0.56f, 0.4f)
                glints(0.80f)
            }
            SetupScene.RAINBOW -> {
                val band = 9f * u
                RAINBOW.forEachIndexed { i, color ->
                    d.drawCircle(c(color).copy(alpha = 0.85f), 1.12f * h - i * band, Offset(w * 0.5f, h * 1.24f), style = Stroke(band * 1.04f))
                }
                cloud(0.375f, 0.60f, 0.62f, 1f, 26f)
                cloud(0.535f, 0.56f, 0.70f, 1f, 31f)
                cloud(0.24f, 0.14f, 0.36f, 0.8f, 22f)
                cloud(0.72f, 0.10f, 0.40f, 0.8f, 25f)
                sparkle(0.35f, 0.30f, 0.8f, 0f); sparkle(0.67f, 0.42f, 0.7f, 0.4f)
            }
            SetupScene.WIND -> {
                cloud(0.27f, 0.14f, 0.36f, 0.85f, 14f)
                cloud(0.68f, 0.08f, 0.42f, 0.85f, 18f)
                hill(0.74f, 0.06f, 0.55f, Color(0xFFA9DFBD))
                turbine(0.40f, 0.92f, 0.62f, 0f)
                turbine(0.60f, 0.94f, 0.78f, 0.4f)
                turbine(0.52f, 0.86f, 0.42f, 0.2f)
                hill(0.88f, 0.04f, 0.1f, Color(0xFFD0F2D8))
                gusts()
            }
            SetupScene.SUNSET -> {
                sun(0.5f, 0.74f, 62f)
                cloud(0.25f, 0.20f, 0.46f, 0.85f, 27f, Color(0xFFFFE9E4))
                cloud(0.64f, 0.10f, 0.52f, 0.85f, 33f, Color(0xFFFFE9E4))
                birds(0.38f, 0.36f)
                sea(0.76f, listOf(Color(0xFFFFC9A0), Color(0xFFF59E9A), Color(0xFFB98AC2)))
                repeat(2) { i ->
                    val half = (48f - i * 14f + 5f * wave(3f, i * 0.23f)) * u
                    val y = h * (0.82f + i * 0.07f)
                    d.drawLine(c(Color(0xFFFFF1BE)).copy(alpha = 0.8f), Offset(w / 2 - half, y), Offset(w / 2 + half, y), 4f * u, StrokeCap.Round)
                }
            }
            SetupScene.NIGHT -> {
                stars(1f)
                veil(Color(0xFF43F2D3), 0f)
                at(0.56f, 0.12f, 0.95f) { translate2(-268f, -17f) { drawPath(MOON, Color(0xFFF9EEAE)) } }
                ridge(Color(0xFF152E5D), Color(0xFF638ABF))
            }
            SetupScene.GLOW -> {
                stars(0.7f)
                veil(Color(0xFF53F5FF), 0f)
                veil(Color(0xFFFF76BE), 0.5f, flip = true)
                glow(0.42f, 0.85f, Color(0xFF53F5FF), 0f)
                glow(0.66f, 0.85f, Color(0xFFFF76BE), 0.5f)
                ridge(Color(0xFF3A2A66), Color(0xFF6B4E95))
            }
            SetupScene.FLOES -> {
                cloud(0.28f, 0.10f, 0.40f, 0.85f, 21f)
                cloud(0.66f, 0.14f, 0.34f, 0.8f, 27f)
                sea(0.62f, listOf(Color(0xFFC5F3F4), Color(0xFF9BE3EC), Color(0xFF63C6E4)))
                floe(0.25f, 0.72f, 0.40f, 0.3f)
                floe(0.38f, 0.62f, 0.62f, 0.1f)
                floe(0.54f, 0.74f, 0.46f, 0.6f)
                floe(0.66f, 0.64f, 0.56f, 0.8f)
                glints(0.80f)
            }
            SetupScene.PEAKS -> {
                cloud(0.26f, 0.12f, 0.40f, 0.9f, 14f)
                birds(0.42f, 0.30f)
                range(0.74f, 0.92f, 0.78f)
                hill(0.86f, 0.05f, 0.2f)
                listOf(0.37f to 0.85f, 0.395f to 1.15f, 0.42f to 0.75f, 0.61f to 0.9f, 0.635f to 1.2f, 0.66f to 0.8f).forEach { (x, s) -> pine(x, 0.95f, s) }
            }
            // The other scenes are only in setup.
            else -> Unit
        }
    }

    private inline fun DrawScope.translate2(x: Float, y: Float, draw: DrawScope.() -> Unit) = withTransform({ translate(x, y) }) { draw() }

    private fun sun(x: Float, y: Float, radius: Float) {
        val centre = Offset(x * w, y * h)
        val r = radius * u
        d.drawCircle(c(Color.White).copy(alpha = 0.38f), r * (1.34f + 0.05f * wave(5f)), centre)
        d.drawCircle(Brush.verticalGradient(listOf(c(Color(0xFFFFF29A), 0.68f), c(Color(0xFFFFC964), 0.68f)), centre.y - r, centre.y + r), r, centre)
    }

    private fun cloud(x: Float, y: Float, scale: Float, alpha: Float, period: Float, color: Color = Color.White) =
        at(x + 0.018f * wave(period, x), y, scale) {
            drawPath(CLOUD, Brush.verticalGradient(listOf(c(color).copy(alpha = alpha), c(color).copy(alpha = alpha * 0.45f)), 0f, 113f))
        }

    private fun birds(x: Float, y: Float) = listOf(Triple(0f, 0f, 0.62f), Triple(0.045f, -0.05f, 0.42f), Triple(0.07f, 0.02f, 0.32f)).forEach { (dx, dy, s) ->
        at(x + dx + 0.012f * wave(14f, dx), y + dy + 0.012f * wave(7f, dy), s, stretch = 1f + 0.25f * wave(1.1f, dx * 9)) {
            drawPath(BIRD, c(Color(0xFF477DAC), 0.4f))
        }
    }

    private fun peaks(x: Float, base: Float, scale: Float, flip: Boolean = false) = PEAK_LAYERS.forEach { it(x, base, scale, flip) }

    /** Peaks that slope down to both sides, so the Close button stands on clear sky. Layer by layer, or the middle shows a seam. */
    private fun range(x: Float, base: Float, scale: Float) = PEAK_LAYERS.forEach {
        it(x, base, scale, false)
        it(x + 2f / w, base, scale, true)
    }

    private val PEAK_LAYERS: List<(Float, Float, Float, Boolean) -> Unit> = listOf(
        layer(FAR_PEAKS) { SolidColor(c(Color(0xFFBFE8FA))) },
        layer(FAR_SNOW) { down(SNOW, 20f, 92f) },
        layer(NEAR_PEAKS) { SolidColor(c(Color(0xFF9AD6F6))) },
        layer(NEAR_SNOW) { SolidColor(c(Color.White)) },
    )

    private fun layer(path: Path, brush: () -> Brush): (Float, Float, Float, Boolean) -> Unit = { x, base, scale, flip ->
        at(x, base, scale, flip) { translate2(0f, -123f) { drawPath(path, brush()) } }
    }

    private fun waterline(y: Float, height: Float, period: Float, shift: Float) = Path().apply {
        moveTo(0f, h); lineTo(0f, y * h)
        val step = w / 48f
        for (i in 0..48) lineTo(i * step, h * (y + height * sin(i / 48f * 5 * PI + (t / period + shift) * 2 * PI).toFloat()))
        lineTo(w, h); close()
    }

    private fun sea(y: Float, colors: List<Color> = SEA) {
        d.drawPath(waterline(y, 0.006f, 7f, 0f), down(colors, y * h, h))
        d.drawPath(waterline(y + 0.075f, 0.009f, 9f, 0.4f), c(Color.White).copy(alpha = 0.22f))
    }

    private fun floe(x: Float, y: Float, scale: Float, shift: Float) {
        val lift = water?.lift(Offset((x + 0.1f * scale) * w, y * h), u) ?: 0f
        at(x + 0.006f * wave(8f, shift), y + 0.008f * wave(5f, shift) - 0.022f * lift, scale) {
            rotate(7f * lift, Offset(110f, 40f)) {
                drawPath(FLOE_SIDE, c(Color(0xFF73B9EA)))
                drawPath(FLOE_SHINE, c(Color(0xFFA8E8FF)))
                drawPath(FLOE_TOP, c(Color.White))
            }
        }
    }

    private fun rings(y: Float) {
        water?.run { d.drawRings(y * h, u, c(Color.White, 0.3f), c(Color(0xFF2F7FC4))) }
    }

    /** The sun's light on the water: a path of short strokes towards you, wider close by, that never lie still. */
    private fun glitter(x: Float, y: Float, width: Float, rows: Int, color: Color) = repeat(rows) { i ->
        val near = (i + 0.4f) / rows
        val at = h * (y + (0.995f - y) * near * (0.6f + 0.4f * near))
        val half = width * u * (0.42f + 0.58f * near) * (0.62f + 0.38f * wave(2.2f + i * 0.618f % 1f, i * 0.37f))
        val centre = w * x + width * 0.20f * u * wave(3.4f + i * 0.37f % 1f, i * 0.618f)
        val tone = c(color, 0.5f).copy(alpha = 0.92f - 0.4f * near)
        val thick = (2.2f + 2.6f * near) * u
        d.drawLine(tone, Offset(centre - half, at), Offset(centre + half, at), thick, StrokeCap.Round)
        // Loose glints beside it.
        val side = if (i % 2 == 0) 1f else -1f
        val out = centre + side * (half + (16f + 9f * wave(2.7f, i * 0.29f)) * u)
        d.drawLine(tone.copy(alpha = tone.alpha * (0.45f + 0.4f * wave(1.9f, i * 0.43f))), Offset(out - 5f * u, at), Offset(out + 5f * u, at), thick * 0.8f, StrokeCap.Round)
    }

    /** The low sun upside down in the sea. */
    private fun mirrored(x: Float, y: Float, radius: Float) {
        val r = radius * u
        val gold = c(Color(0xFFFFE08A))
        d.withTransform({ clipRect(top = y * h); translate(x * w, y * h); scale(1f, 0.72f, Offset.Zero) }) {
            drawCircle(Brush.radialGradient(0f to gold.copy(alpha = 0.9f), 0.55f to gold.copy(alpha = 0.55f), 1f to gold.copy(alpha = 0f), center = Offset.Zero, radius = r), r, Offset.Zero)
        }
    }

    private fun sparkle(x: Float, y: Float, scale: Float, shift: Float) = at(x, y, scale) {
        drawPath(GLINT, c(Color.White, 0.3f).copy(alpha = 0.65f + 0.35f * wave(4f, shift)))
    }

    private fun glints(y: Float) = listOf(0.22f, 0.47f, 0.55f, 0.79f).forEachIndexed { i, x -> sparkle(x, y + 0.04f + 0.025f * (i % 3), 0.45f + 0.1f * (i % 2), i * 0.27f) }

    private fun hill(y: Float, height: Float, shift: Float, color: Color = Color.White) = d.drawPath(
        Path().apply {
            moveTo(0f, h); lineTo(0f, h * (y + height * sin(shift * 2 * PI).toFloat()))
            val step = w / 48f
            for (i in 0..48) lineTo(i * step, h * (y + height * sin((i / 48f * 1.35f + shift) * 2 * PI).toFloat()))
            lineTo(w, h); close()
        },
        down(listOf(color, lerp(color, Color(0xFFA9CFF2), 0.85f)), y * h, h),
    )

    private fun pine(x: Float, base: Float, scale: Float) = at(x, base, scale) {
        drawRect(c(Color(0xFF8A6B58)), Offset(-3f, -10f), Size(6f, 12f))
        listOf(Triple(-8f, 22f, 24f), Triple(-22f, 18f, 22f), Triple(-35f, 13f, 20f)).forEach { (y, half, tall) ->
            val branch = Path().apply { moveTo(-half, y); lineTo(0f, y - tall); lineTo(half, y); close() }
            drawPath(branch, c(Color(0xFF5BAFA5)))
            val snow = Path().apply { moveTo(-half * 0.45f, y - tall * 0.55f); lineTo(0f, y - tall); lineTo(half * 0.45f, y - tall * 0.55f); lineTo(0f, y - tall * 0.42f); close() }
            drawPath(snow, c(Color.White))
        }
    }

    private fun igloo(x: Float, base: Float) = at(x, base, 1f) {
        val dome = Path().apply { moveTo(-46f, 0f); cubicTo(-46f, -58f, 46f, -58f, 46f, 0f); close() }
        drawPath(dome, down(listOf(Color.White, Color(0xFFCBDCFB)), -44f, 0f))
        val line = c(Color(0xFFA9BFEE))
        drawPath(dome, line, style = Stroke(1.6f))
        drawLine(line, Offset(-42f, -16f), Offset(42f, -16f), 1.4f)
        drawLine(line, Offset(-31f, -31f), Offset(31f, -31f), 1.4f)
        listOf(-28f, 28f).forEach { drawLine(line, Offset(it, 0f), Offset(it, -16f), 1.4f) }
        listOf(-17f, 0f, 17f).forEach { drawLine(line, Offset(it, -16f), Offset(it, -31f), 1.4f) }
        drawPath(Path().apply { moveTo(-13f, 0f); cubicTo(-13f, -28f, 13f, -28f, 13f, 0f); close() }, Color(0xFF3F5B95))
        drawCircle(Color(0xFFFFD27A).copy(alpha = 0.55f + 0.2f * wave(3f)), 6f, Offset(0f, -7f))
    }

    private fun snowfall() = repeat(46) { i ->
        val seed = i * 0.6180339f % 1f
        val y = (i * 0.37f + t * (0.035f + 0.03f * seed)) % 1.04f - 0.02f
        val x = (seed + 0.012f * wave(6f, seed * 5)).mod(1f)
        d.drawCircle(c(Color.White, 0.35f).copy(alpha = 0.6f + 0.4f * seed), (1.6f + 2.6f * (i % 4) / 3f) * u, Offset(x * w, y * h))
    }

    private fun underwater() {
        // Seen from the side: the air above the waterline, the sea around everything below it.
        val sea = waterline(0.115f, 0.008f, 7f, 0f)
        d.drawPath(sea, down(listOf(Color(0xFFC3EFFA), Color(0xFFA2DDF2), Color(0xFF79C4E8)), 0.11f * h, h))
        // The light grows out of the water under the waves, without an edge, and gets lost on the way down.
        val beam = c(Color.White)
        val light = Brush.verticalGradient(
            0f to beam.copy(alpha = 0f), 0.10f to beam.copy(alpha = 0.10f), 0.28f to beam.copy(alpha = 0.32f), 1f to beam.copy(alpha = 0.02f),
            startY = 0.115f * h, endY = 0.92f * h,
        )
        d.clipPath(sea) {
            listOf(0.10f, 0.36f, 0.70f).forEachIndexed { i, x ->
                val sway = 0.02f * wave(9f, i * 0.3f)
                drawPath(Path().apply {
                    moveTo(w * (x + sway + 0.004f), h * 0.1f); lineTo(w * (x + 0.074f + sway), h * 0.1f)
                    lineTo(w * (x + 0.02f), h); lineTo(w * (x - 0.14f), h); close()
                }, light)
            }
        }
        repeat(18) { i ->
            val seed = i * 0.6180339f % 1f
            val y = 1f - (i * 0.29f + t * (0.04f + 0.03f * seed)) % 0.87f
            val at = Offset(w * (if (i % 2 == 0) seed * 0.16f else 0.84f + seed * 0.16f) + 4f * u * wave(4f, seed), y * h)
            val r = (3f + 6f * seed) * u
            d.drawCircle(c(Color.White).copy(alpha = 0.35f), r, at)
            d.drawCircle(c(Color.White).copy(alpha = 0.9f), r, at, style = Stroke(1.2f * u))
        }
        life.shoal(0.80f, Color(0xFFFFE08A))
        life.jellyfish(0.055f, 0.36f, 0.95f, Color(0xFFE79BEB), 0f)
        life.jellyfish(0.955f, 0.57f, 0.75f, Color(0xFFFFA8C8), 0.4f)
        life.jellyfish(0.80f, 0.17f, 0.42f, Color(0xFFB9A2F5), 0.7f)
        fish(0.06f, 0.66f, 1f, Color(0xFFFFB067), 0f)
        fish(0.93f, 0.40f, 0.8f, Color(0xFFFF8FA9), 0.5f, flip = true)
        d.drawPath(Path().apply {
            moveTo(0f, h); lineTo(0f, h * 0.90f)
            cubicTo(w * 0.25f, h * 0.86f, w * 0.45f, h * 0.96f, w * 0.62f, h * 0.91f)
            cubicTo(w * 0.8f, h * 0.86f, w * 0.9f, h * 0.93f, w, h * 0.89f); lineTo(w, h); close()
        }, c(Color(0xFFF8E6BE)))
        listOf(0.025f, 0.05f, 0.94f, 0.965f, 0.985f).forEachIndexed { i, x ->
            val tall = (0.19f + 0.05f * (i % 3)) * h
            val lean = 9f * u * wave(4.5f, i * 0.21f)
            val foot = Offset(x * w, h * 0.92f)
            d.drawPath(Path().apply {
                moveTo(foot.x, foot.y)
                cubicTo(foot.x - 12f * u, foot.y - tall * 0.35f, foot.x + 12f * u + lean, foot.y - tall * 0.7f, foot.x + lean, foot.y - tall)
            }, c(Color(0xFF55B79A)), style = Stroke(6f * u, cap = StrokeCap.Round))
        }
    }

    private fun fish(x: Float, y: Float, scale: Float, color: Color, shift: Float, flip: Boolean = false) =
        at(x + 0.02f * wave(11f, shift), y + 0.012f * wave(4f, shift), scale, flip) {
            val tail = 5f * wave(0.9f, shift)
            drawPath(Path().apply { moveTo(-14f, 0f); lineTo(-28f, -9f + tail); lineTo(-28f, 9f + tail); close() }, c(color))
            drawOval(c(color), Offset(-18f, -10f), Size(36f, 20f))
            drawCircle(Color(0xFF1E2430), 2.2f, Offset(9f, -2.5f))
            drawCircle(Color.White, 0.8f, Offset(9.7f, -3.2f))
        }

    private fun turbine(x: Float, base: Float, scale: Float, shift: Float) = at(x, base, scale) {
        val hub = Offset(0f, -118f)
        drawPath(Path().apply { moveTo(-4.5f, 0f); lineTo(-2f, hub.y); lineTo(2f, hub.y); lineTo(4.5f, 0f); close() }, down(SNOW, hub.y, 0f))
        // A choice gives them a gust: faster at once, and slowly back.
        val picked = t - (doings?.picked ?: LONG_AGO)
        val gust = if (picked < 4f) 480f * (1f - exp(-1.6f * picked)) else 480f
        rotate((t * 75f + shift * 120f + gust) % 360f, hub) {
            repeat(3) { i ->
                rotate(i * 120f + 15f, hub) {
                    drawPath(Path().apply {
                        moveTo(hub.x - 2f, hub.y); quadraticTo(hub.x - 9f, hub.y - 18f, hub.x, hub.y - 56f)
                        quadraticTo(hub.x + 4f, hub.y - 24f, hub.x + 2f, hub.y); close()
                    }, c(Color.White))
                }
            }
        }
        drawCircle(c(Color(0xFF8CCBB0)), 5f, hub)
    }

    private fun gusts() = listOf(0.17f to 0.0f, 0.36f to 0.45f, 0.60f to 0.2f, 0.74f to 0.7f).forEachIndexed { i, (y, shift) ->
        val x = (shift + t / (7f + i)).mod(1.3f) - 0.2f
        at(x, y, 1f) {
            val gust = Path().apply {
                moveTo(0f, 0f); cubicTo(40f, -14f, 80f, 12f, 122f, 0f)
                cubicTo(146f, -8f, 142f, -27f, 128f, -24f); cubicTo(119f, -21f, 122f, -11f, 130f, -12f)
            }
            drawPath(gust, c(Color.White).copy(alpha = 0.95f), style = Stroke(3.4f, cap = StrokeCap.Round))
            drawLine(c(Color.White).copy(alpha = 0.8f), Offset(24f, 13f), Offset(78f, 15f), 3f, StrokeCap.Round)
        }
    }

    private fun stars(amount: Float) = repeat((54 * amount).toInt()) { i ->
        val x = i * 0.6180339f % 1f
        val y = i * 0.3247f % 0.78f
        // The step counter stands there.
        if (y < 0.11f && x > 0.6f) return@repeat
        d.drawCircle(Color(0xFFD0EDFF).copy(alpha = 0.55f + 0.4f * wave(4f + i % 3, x)), (0.8f + 0.5f * (i % 3)) * u, Offset(x * w, y * h))
        if (i % 11 == 0) sparkle(x, y, 0.45f, x)
    }

    private fun veil(color: Color, shift: Float, flip: Boolean = false) = d.withTransform({
        if (flip) { translate(w, 0f); scale(-1f, 1f, Offset.Zero) }
        scale(w / 1600f * (1.05f + 0.05f * wave(17f, shift)), h / 620f * (0.95f + 0.16f * wave(13f, shift)), Offset.Zero)
    }) {
        drawPath(VEIL, Brush.verticalGradient(0f to color.copy(alpha = 0f), 0.75f to color.copy(alpha = 0.34f), 1f to color.copy(alpha = 0f), startY = 0f, endY = 340f))
    }

    private fun aurora(light: SkyLight) {
        d.curtain(light, t * 0.8f, 0.46f, 0.40f, 0.37f, 0.34f)
        d.curtain(light, t, 0.66f, 0.62f, 0f, 0.60f)
    }

    private fun glow(x: Float, y: Float, color: Color, shift: Float) {
        val r = (150f + 14f * wave(5f, shift)) * u
        val centre = Offset(x * w, y * h)
        d.drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.62f * color.alpha), color.copy(alpha = 0f)), centre, r), r, centre)
    }

    /** With the [light] of the sky on its snow. */
    private fun ridge(rock: Color, snow: Color, light: SkyLight? = null) = d.withTransform({ scale(w / 1600f, h / 710f, Offset.Zero) }) {
        drawPath(RIDGE, rock)
        drawPath(RIDGE_SNOW, snow)
        if (light != null) drawPath(RIDGE_SNOW, Brush.horizontalGradient(List(5) { light.at(it / 4f).let { c -> c.copy(alpha = 0.38f * c.alpha) } }, 0f, 1600f))
    }

    private fun confetti() = repeat(40) { i ->
        val seed = i * 0.6180339f % 1f
        val y = (i * 0.23f + t * (0.05f + 0.04f * seed)) % 1.06f - 0.03f
        val at = Offset(w * (seed + 0.01f * wave(3f, seed)), y * h)
        d.rotate(i * 47f + t * 60f * (if (i % 2 == 0) 1 else -1), at) {
            drawRoundRect(c(CONFETTI[i % CONFETTI.size], 0.4f), at - Offset(4f * u, 2.3f * u), Size(8f * u, 4.6f * u), CornerRadius(1.5f * u))
        }
    }
}
