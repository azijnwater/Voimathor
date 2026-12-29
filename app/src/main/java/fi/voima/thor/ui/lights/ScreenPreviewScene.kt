package fi.voima.thor.ui.lights

import android.graphics.Bitmap
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import fi.voima.thor.lights.Rgb
import fi.voima.thor.lights.ScreenSpot
import fi.voima.thor.lights.StickPair
import fi.voima.thor.ui.setup.SceneryPart
import fi.voima.thor.ui.setup.SealMood
import fi.voima.thor.ui.setup.drawBay
import fi.voima.thor.ui.setup.drawSceneryPart
import fi.voima.thor.ui.setup.drawVoima
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * The colours of the scene behind the Custom spot picker: a bay in the ice that goes from dusk to a night with northern
 * lights and back in 12 seconds, with the health and energy bars and the map of a game over it.
 *
 * [colourAt] reads them from a small copy of the same drawing, so the pills, the spots and the real sticks match what
 * [ScreenPreviewPicture] shows.
 */
object ScreenPreviewScene {
    const val PERIOD_MS = 12_000L

    // The bars, in fractions of the picture.
    internal const val HP_LEFT = 0.045f
    internal const val HP_TOP = 0.07f
    internal const val HP_WIDTH = 0.28f
    internal const val HP_HEIGHT = 0.072f
    internal const val MP_LEFT = 0.045f
    internal const val MP_TOP = 0.16f
    internal const val MP_WIDTH = 0.21f
    internal const val MP_HEIGHT = 0.046f

    private val HP_GREEN = Rgb(36, 218, 96)
    private val HP_AMBER = Rgb(245, 184, 32)
    private val HP_RED = Rgb(232, 48, 48)
    private val MP_BLUE = Rgb(32, 168, 255)
    private val MP_CYAN = Rgb(48, 236, 242)

    private const val COLS = 64
    private const val ROWS = 36
    /** How many drawn pixels, across and down, make one cell of the small copy. */
    private const val CELL = 4

    private val dusk by lazy { cells(night = false) }
    private val dark by lazy { cells(night = true) }

    fun phaseOf(elapsedMs: Long): Float = ((elapsedMs % PERIOD_MS) + PERIOD_MS).mod(PERIOD_MS).toFloat() / PERIOD_MS

    /** 0 at dusk (phase 0), 1 at midnight (phase 0.5), 0 again at 1. */
    internal fun nightFactor(phase: Float): Double = (1.0 - cos(2.0 * PI * phase)) / 2.0

    internal fun healthColor(phase: Float): Rgb {
        val t = nightFactor(phase)
        return if (t < 0.5) Rgb.blend(HP_GREEN, HP_AMBER, t * 2.0) else Rgb.blend(HP_AMBER, HP_RED, (t - 0.5) * 2.0)
    }

    internal fun healthFill(phase: Float): Float = 1.0f - 0.65f * nightFactor(phase).toFloat()

    internal fun manaColor(phase: Float): Rgb = Rgb.blend(MP_BLUE, MP_CYAN, (1.0 + sin(4.0 * PI * phase)) / 2.0)

    internal fun manaFill(phase: Float): Float = (0.79f + 0.17f * sin(2.0 * PI * phase + 0.9).toFloat()).coerceIn(0.25f, 1f)

    fun colourAt(spot: ScreenSpot, phase: Float): Rgb = colourAt(spot.x / 100f, spot.y / 100f, phase)

    fun colourAt(nx: Float, ny: Float, phase: Float): Rgb {
        val x = nx.coerceIn(0f, 1f)
        val y = ny.coerceIn(0f, 1f)
        if (x in (HP_LEFT - 0.015f)..(HP_LEFT + HP_WIDTH * healthFill(phase) + 0.015f) && y in (HP_TOP - 0.02f)..(HP_TOP + HP_HEIGHT + 0.008f)) {
            return healthColor(phase)
        }
        if (x in (MP_LEFT - 0.015f)..(MP_LEFT + MP_WIDTH * manaFill(phase) + 0.015f) && y in (MP_TOP - 0.008f)..(MP_TOP + MP_HEIGHT + 0.015f)) {
            return manaColor(phase)
        }
        return Rgb.blend(read(dusk, x, y), read(dark, x, y), nightFactor(phase))
    }

    fun pair(left: ScreenSpot, right: ScreenSpot, phase: Float): StickPair =
        StickPair(colourAt(left, phase), colourAt(right, phase))

    fun pair(lx: Float, ly: Float, rx: Float, ry: Float, phase: Float): StickPair =
        StickPair(colourAt(lx, ly, phase), colourAt(rx, ry, phase))

    /** Between the four nearest cells, so a colour never jumps while a spot moves. */
    private fun read(cells: IntArray, x: Float, y: Float): Rgb {
        val cx = (x * COLS - 0.5f).coerceIn(0f, COLS - 1f)
        val cy = (y * ROWS - 0.5f).coerceIn(0f, ROWS - 1f)
        val left = cx.toInt().coerceAtMost(COLS - 2)
        val top = cy.toInt().coerceAtMost(ROWS - 2)
        val fx = cx - left
        val fy = cy - top
        fun channel(shift: Int): Int {
            fun at(col: Int, row: Int) = (cells[row * COLS + col] shr shift) and 0xFF
            val upper = at(left, top) * (1f - fx) + at(left + 1, top) * fx
            val lower = at(left, top + 1) * (1f - fx) + at(left + 1, top + 1) * fx
            return (upper * (1f - fy) + lower * fy + 0.5f).toInt()
        }
        return Rgb(channel(16), channel(8), channel(0))
    }

    private fun cells(night: Boolean): IntArray {
        val w = COLS * CELL
        val h = ROWS * CELL
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap.asImageBitmap()), Size(w.toFloat(), h.toFloat())) {
            drawBay(night)
            drawBalloon()
            drawSeal(blink = 0f)
            drawFlames()
            drawMap()
        }
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        bitmap.recycle()
        return IntArray(COLS * ROWS) { cell ->
            var r = 0
            var g = 0
            var b = 0
            for (py in 0 until CELL) for (px in 0 until CELL) {
                val pixel = pixels[(cell / COLS * CELL + py) * w + cell % COLS * CELL + px]
                r += (pixel shr 16) and 0xFF
                g += (pixel shr 8) and 0xFF
                b += pixel and 0xFF
            }
            val n = CELL * CELL
            (r / n shl 16) or (g / n shl 8) or (b / n)
        }
    }
}

/**
 * The scene at the size of the popup. What stands still is drawn once: the two skies are kept as textures and only fade
 * over each other, and what moves is a recorded drawing that shifts. A frame adds the bars, the light on the water and the snow.
 */
internal class ScreenPreviewPicture(cache: CacheDrawScope) {
    private val dusk = cache.keep(texture = true) { drawBay(night = false); drawMap() }
    private val dark = cache.keep(texture = true) { drawBay(night = true); drawMap() }
    private val balloon = cache.keep { drawBalloon() }
    private val seal = cache.keep { drawSeal(blink = 0f) }
    private val sealBlinks = cache.keep { drawSeal(blink = 1f) }
    private val flames = cache.keep { drawFlames() }
    private val bars = cache.keep { drawBarFrames() }
    private val fade = Paint()

    private class Kept(val layer: GraphicsLayer, val drawing: DrawScope.() -> Unit)

    private fun CacheDrawScope.keep(texture: Boolean = false, drawing: DrawScope.() -> Unit): Kept {
        val layer = obtainGraphicsLayer()
        if (texture) layer.compositingStrategy = CompositingStrategy.Offscreen
        layer.record { drawing() }
        return Kept(layer, drawing)
    }

    private fun DrawScope.show(kept: Kept, dx: Float = 0f, dy: Float = 0f, alpha: Float = 1f) {
        if (drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
            kept.layer.translationX = dx
            kept.layer.translationY = dy
            kept.layer.alpha = alpha
            drawLayer(kept.layer)
        } else {
            // A software canvas can't draw a layer. Only pictures of the screen in tests use one.
            fade.alpha = alpha
            drawContext.canvas.saveLayer(Rect(0f, 0f, size.width, size.height), fade)
            withTransform({ translate(dx, dy) }) { kept.drawing(this) }
            drawContext.canvas.restore()
        }
    }

    fun DrawScope.draw(phase: Float) {
        val w = size.width
        val h = size.height
        val u = w / UNITS
        val night = ScreenPreviewScene.nightFactor(phase).toFloat()
        val turn = 2f * PI.toFloat() * phase
        if (night < 1f) show(dusk)
        if (night > 0.004f) show(dark, alpha = night)

        for (i in 0 until 7) {
            val near = i / 6f
            val y = h * (0.625f + 0.022f * i)
            val half = u * (16f + 22f * near) * (0.75f + 0.25f * sin(turn * 3 + i * 1.7f))
            val x = w * 0.52f + u * 9f * sin(turn * 2 + i * 2.3f)
            drawLine((if (night < 0.5f) SUN_GLINT else MOON_GLINT).copy(alpha = 0.75f * abs(1f - 2f * night)), Offset(x - half, y), Offset(x + half, y), (1.8f + 1.4f * near) * u, StrokeCap.Round)
        }

        show(balloon, dx = 0.010f * w * sin(turn), dy = 0.014f * h * sin(turn * 2))
        val blinking = phase % 0.25f in 0.20f..0.214f
        show(if (blinking) sealBlinks else seal, dy = 1.6f * u * sin(turn * 4))
        show(flames, dy = 0f, alpha = 0.90f + 0.10f * sin(turn * 17))
        for (i in 0 until 7) {
            val rise = (i * 0.29f + phase * (5 + i % 3)) % 1f
            drawCircle(SPARK.copy(alpha = 1f - rise), (2.2f - 1.2f * rise) * u, Offset(w * FIRE_X + u * (8f * sin(turn * 5 + i * 2f) * rise + (i - 3) * 3f), h * FIRE_Y - u * (30f + 62f * rise)))
        }

        for (i in 0 until 34) {
            val seed = i * 0.6180339f % 1f
            val y = (i * 0.37f + phase * (1 + i % 2)) % 1f
            val x = (seed + 0.012f * sin(turn * 2 + i)).coerceIn(0f, 1f)
            drawCircle(Color.White.copy(alpha = (0.35f + 0.5f * seed) * (0.25f + 0.75f * night)), (1.1f + 0.7f * (i % 3)) * u, Offset(x * w, y * h))
        }

        with(ScreenPreviewScene) {
            fill(HP_LEFT, HP_TOP, HP_WIDTH, HP_HEIGHT, null, 1f)
            fill(HP_LEFT, HP_TOP, HP_WIDTH, HP_HEIGHT, healthColor(phase).color(), healthFill(phase))
            fill(MP_LEFT, MP_TOP, MP_WIDTH, MP_HEIGHT, null, 1f)
            fill(MP_LEFT, MP_TOP, MP_WIDTH, MP_HEIGHT, manaColor(phase).color(), manaFill(phase))
        }
        show(bars)

        // Where the way on the map leads.
        val ring = phase * 6 % 1f
        drawCircle(MAP_GOAL.copy(alpha = 1f - ring), (3f + 8f * ring) * u, Offset(MAP_X * w + 21f * u, MAP_Y * h - 24f * u), style = RING)
    }

    /** The full bar, or its empty bed when [color] is null. */
    private fun DrawScope.fill(left: Float, top: Float, width: Float, height: Float, color: Color?, share: Float) {
        val w = size.width
        val tall = size.height * height
        val long = (w * width * share).coerceAtLeast(tall)
        val at = Offset(w * left, size.height * top)
        drawRoundRect(color ?: BAR_BED, at, Size(long, tall), CornerRadius(tall / 2f))
        if (color != null) {
            drawRoundRect(Color.White.copy(alpha = 0.35f), at + Offset(tall * 0.5f, tall * 0.18f), Size((long - tall).coerceAtLeast(0f), tall * 0.22f), CornerRadius(tall * 0.11f))
        }
    }

    private companion object {
        val SUN_GLINT = Color(0xFFFFF1BE)
        val MOON_GLINT = Color(0xFFA9FFE6)
        val SPARK = Color(0xFFFFD27A)
        val BAR_BED = Color(0xE6182452)
        val RING = Stroke(3f)
    }
}

/** The scene is laid out on this many units across, like the scenes of the setup. */
private const val UNITS = 832f
private const val FIRE_X = 0.665f
private const val FIRE_Y = 0.925f
private const val MAP_X = 0.115f
private const val MAP_Y = 0.81f
private val MAP_GOAL = Color(0xFFFF5F7E)
private val INK = Color(0xFF102D54)

private fun DrawScope.drawBalloon() {
    val u = size.width / UNITS
    withTransform({ translate(0.79f * size.width, 0.545f * size.height) }) { drawSceneryPart(SceneryPart.BALLOON, 1.45f * u) }
}

private fun DrawScope.drawSeal(blink: Float) = drawVoima(
    mood = SealMood.GLOWING,
    phase = 0f,
    centre = Offset(size.width * 0.49f, size.height * 0.80f),
    span = size.height * 0.34f,
    glowLeft = Color(0xFF4FC3FF),
    glowRight = Color(0xFFFF9A3D),
    shadow = true,
    blink = blink,
)

private fun DrawScope.drawFlames() {
    val u = size.width / UNITS
    withTransform({ translate(FIRE_X * size.width, FIRE_Y * size.height); scale(u, u, Offset.Zero) }) {
        fun flame(half: Float, tall: Float, color: Color) = drawPath(Path().apply {
            moveTo(0f, -2f)
            cubicTo(-half * 1.5f, -2f, -half * 1.2f, -tall * 0.45f, -half * 0.35f, -tall * 0.66f)
            quadraticTo(-half * 0.2f, -tall * 0.5f, 0f, -tall * 0.55f)
            quadraticTo(half * 0.25f, -tall * 0.8f, half * 0.1f, -tall)
            cubicTo(half * 1.5f, -tall * 0.6f, half * 1.5f, -2f, 0f, -2f)
            close()
        }, color)
        flame(19f, 60f, Color(0xFFFF5A36))
        flame(13f, 43f, Color(0xFFFFA62E))
        flame(7f, 25f, Color(0xFFFFF1A8))
    }
}

/** A map of the bay, as a game keeps in the corner. */
private fun DrawScope.drawMap() {
    val u = size.width / UNITS
    withTransform({ translate(MAP_X * size.width, MAP_Y * size.height); scale(u, u, Offset.Zero) }) {
        val r = 58f
        val round = Path().apply { addOval(Rect(-r, -r, r, r)) }
        drawCircle(INK.copy(alpha = 0.30f), r + 6f, Offset(0f, 3f))
        clipPath(round) {
            drawRect(Color(0xFF17B3A6), Offset(-r, -r), Size(2 * r, 2 * r))
            drawPath(Path().apply {
                moveTo(-60f, 22f); cubicTo(-36f, 12f, -20f, 34f, 2f, 27f); cubicTo(22f, 20f, 36f, 32f, 60f, 18f)
                lineTo(60f, 60f); lineTo(-60f, 60f); close()
            }, Color(0xFFF3FAFF))
            drawPath(Path().apply {
                moveTo(-2f, -34f); lineTo(16f, -46f); lineTo(42f, -38f); lineTo(46f, -18f); lineTo(24f, -8f); lineTo(4f, -16f); close()
            }, Color(0xFFF3FAFF))
            drawPath(Path().apply { moveTo(-44f, -20f); lineTo(-30f, -30f); lineTo(-20f, -20f); lineTo(-30f, -10f); close() }, Color(0xFFBDF3EA))
            for (i in 0 until 6) {
                val s = i / 5f
                drawCircle(INK, 2f, Offset(-20f + 38f * s - 16f * sin(s * PI.toFloat()), 34f - 54f * s))
            }
        }
        drawCircle(MAP_GOAL, 5f, Offset(21f, -24f))
        drawCircle(Color.White, 2f, Offset(21f, -24f))
        drawCircle(Color.White, 7f, Offset(-20f, 38f))
        drawCircle(Color(0xFF2F74D8), 5f, Offset(-20f, 38f))
        drawCircle(INK, r, Offset.Zero, style = Stroke(6f))
        drawCircle(Color.White, r, Offset.Zero, style = Stroke(3f))
    }
}

private fun DrawScope.drawBarFrames() = with(ScreenPreviewScene) {
    val w = size.width
    val h = size.height
    val u = w / UNITS
    fun frame(left: Float, top: Float, width: Float, height: Float, badge: DrawScope.() -> Unit) {
        val at = Offset(w * left, h * top)
        val bar = Size(w * width, h * height)
        val round = CornerRadius(bar.height / 2f)
        drawRoundRect(INK, at, bar, round, style = Stroke(5f * u))
        drawRoundRect(Color.White, at, bar, round, style = Stroke(2.4f * u))
        val r = bar.height * 0.68f
        val centre = Offset(at.x + bar.height * 0.4f, at.y + bar.height / 2f)
        drawCircle(INK, r + 1.6f * u, centre)
        drawCircle(Color.White, r, centre)
        withTransform({ translate(centre.x, centre.y); scale(r / 12f, r / 12f, Offset.Zero) }) { badge() }
    }
    frame(HP_LEFT, HP_TOP, HP_WIDTH, HP_HEIGHT) {
        drawPath(Path().apply { moveTo(0f, 7f); cubicTo(-14f, -2f, -6f, -11f, 0f, -4f); cubicTo(6f, -11f, 14f, -2f, 0f, 7f); close() }, MAP_GOAL)
    }
    frame(MP_LEFT, MP_TOP, MP_WIDTH, MP_HEIGHT) {
        for (i in 0 until 3) {
            val a = i * PI.toFloat() / 3f
            drawLine(Color(0xFF2F9BE8), Offset(-7f * cos(a), -7f * sin(a)), Offset(7f * cos(a), 7f * sin(a)), 2.6f, StrokeCap.Round)
        }
    }
}
