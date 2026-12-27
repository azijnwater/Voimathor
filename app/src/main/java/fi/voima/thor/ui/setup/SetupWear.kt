package fi.voima.thor.ui.setup

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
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
import androidx.compose.ui.graphics.vector.PathParser

/** What Voima puts on for a place. */
internal enum class SealWear { WOOLLY, BERET, HELMET, DIVING, SCARF, SHADES, NIGHTCAP, PARTY }

internal val SetupScene.wear: SealWear?
    get() = when (this) {
        SetupScene.PEAKS, SetupScene.SNOWFALL -> SealWear.WOOLLY
        SetupScene.RAINBOW -> SealWear.BERET
        SetupScene.FLOES -> SealWear.HELMET
        SetupScene.UNDERWATER -> SealWear.DIVING
        SetupScene.WIND -> SealWear.SCARF
        SetupScene.SUNSET -> SealWear.SHADES
        SetupScene.NIGHT -> SealWear.NIGHTCAP
        SetupScene.SUNRISE -> SealWear.PARTY
        // The first steps show Voima as the logo has it, and stick lights need the whole body.
        SetupScene.CLOUDS, SetupScene.COAST, SetupScene.GLOW -> null
    }

/** What Voima wears inside a step. */
internal val LocalSealWear = staticCompositionLocalOf<SealWear?> { null }

private fun path(d: String): Path = PathParser().parsePathString(d).toPath()

private val CAP = path("M41 41C40.4 27.6 67.6 27.6 67 41Z")
private val BAND = path("M35.6 58.6Q54 67 72.4 58.6Q73.8 61 73.2 63.8Q54 72.4 34.8 63.8Q34.2 61 35.6 58.6Z")
private val BERET = path("M38.6 39.4C34 31.4 46 26.6 56.4 27.6C67.4 28.6 74.6 33.6 69 38.6C62 42 46 42 38.6 39.4Z")
private val SHELL = path("M40.6 39.6C40.6 25 67.4 25 67.4 39.6Z")
private val SLEEVE = path("M41 40.4C42 30 51 25.4 61 26.4C72 27.6 78.4 34 78 43C74.4 37.6 70.4 36.6 67 40.4Z")
private val CONE = path("M45.4 37.6L55.4 15.6L63.4 37Q54.4 40.6 45.4 37.6Z")
private val SNORKEL = path("M66.4 55.4Q73.4 56.4 73.4 49.6V31")

private val RED = Color(0xFFFF7F8C)
private val RED_LINE = Color(0xFFD9566A)
private val CREAM = Color(0xFFFFF6E8)
private val GOLD = Color(0xFFFFC94D)
private val GOLD_LINE = Color(0xFFD9962B)
private val VIOLET = Color(0xFF8E9BF5)
private val VIOLET_LINE = Color(0xFF6673D6)

/** In the logo's units, over the drawing of Voima. [wave] runs from -1 to 1 and moves what hangs loose. */
private val BERET_SHINE = path("M45 32.6Q51 29.6 58 30.4")
private val HELMET_RIDGE = path("M50.4 38V28.4Q54 27 57.6 28.4V38Z")

internal fun DrawScope.drawWear(wear: SealWear, wave: Float) {
    fun part(shape: Path, fill: Color, line: Color) { drawPath(shape, fill); drawPath(shape, line, style = Stroke(1.3f, join = StrokeJoin.Round)) }
    fun ball(at: Offset, r: Float, line: Color) { drawCircle(CREAM, r, at); drawCircle(line, r, at, style = Stroke(1.1f)) }
    fun brim(line: Color) {
        drawRoundRect(CREAM, Offset(38.8f, 37.6f), Size(30.4f, 5.4f), CornerRadius(2.7f))
        drawRoundRect(line, Offset(38.8f, 37.6f), Size(30.4f, 5.4f), CornerRadius(2.7f), style = Stroke(1.1f))
    }
    when (wear) {
        SealWear.WOOLLY -> {
            scarf(Offset(44f, 66f), 6f + 7f * wave, ::part)
            part(CAP, RED, RED_LINE)
            for (x in floatArrayOf(47.4f, 54f, 60.6f)) drawLine(CREAM.copy(alpha = 0.55f), Offset(54f + (x - 54f) * 0.5f, 32.6f), Offset(x, 37.4f), 1.5f, StrokeCap.Round)
            brim(RED_LINE)
            ball(Offset(54f + 0.5f * wave, 29.2f), 3.8f, RED_LINE)
        }
        SealWear.SCARF -> scarf(Offset(41f, 65f), 72f + 16f * wave, ::part)
        SealWear.BERET -> {
            drawLine(VIOLET_LINE, Offset(56f, 28.4f), Offset(57.4f, 24.8f), 1.8f, StrokeCap.Round)
            part(BERET, VIOLET, VIOLET_LINE)
            drawPath(BERET_SHINE, Color.White.copy(alpha = 0.55f), style = Stroke(1.6f, cap = StrokeCap.Round))
        }
        SealWear.HELMET -> {
            part(SHELL, GOLD, GOLD_LINE)
            drawPath(HELMET_RIDGE, Color(0xFFFFE08F))
            drawRoundRect(GOLD, Offset(37.4f, 37.6f), Size(33.2f, 4.2f), CornerRadius(2.1f))
            drawRoundRect(GOLD_LINE, Offset(37.4f, 37.6f), Size(33.2f, 4.2f), CornerRadius(2.1f), style = Stroke(1.2f))
        }
        SealWear.DIVING -> {
            drawPath(SNORKEL, RED_LINE, style = Stroke(4.4f, cap = StrokeCap.Round))
            drawPath(SNORKEL, RED, style = Stroke(2.6f, cap = StrokeCap.Round))
            drawLine(CREAM, Offset(73.4f, 34.4f), Offset(73.4f, 31f), 2.6f, StrokeCap.Round)
            val at = Offset(38.8f, 42.4f)
            val size = Size(30.4f, 11.4f)
            drawRoundRect(Color(0xFF9BE4F7).copy(alpha = 0.34f), at, size, CornerRadius(5f))
            drawLine(Color.White.copy(alpha = 0.85f), Offset(42.4f, 47.4f), Offset(45f, 44.6f), 1.5f, StrokeCap.Round)
            drawRoundRect(RED_LINE, at, size, CornerRadius(5f), style = Stroke(3f))
            drawRoundRect(RED, at, size, CornerRadius(5f), style = Stroke(1.7f))
        }
        SealWear.SHADES -> {
            drawLine(Color(0xFF2D3648), Offset(37.6f, 45.8f), Offset(70.4f, 45.8f), 1.5f, StrokeCap.Round)
            for (x in floatArrayOf(46.8f, 61.2f)) {
                val lens = Path().apply {
                    moveTo(x - 6f, 44.8f); lineTo(x + 6f, 44.8f); quadraticTo(x + 6.2f, 52.4f, x, 52.4f); quadraticTo(x - 6.2f, 52.4f, x - 6f, 44.8f); close()
                }
                drawPath(lens, Brush.verticalGradient(listOf(Color(0xFF2D3648), Color(0xFF8A5A86), Color(0xFFFFA873)), 44.8f, 54f))
                clipPath(lens) { rotate(24f, Offset(x, 48f)) { drawRect(Color.White.copy(alpha = 0.45f), Offset(x - 3.6f + 1.6f * wave, 40f), Size(2f, 16f)) } }
                drawPath(lens, Color(0xFF2D3648), style = Stroke(1.2f, join = StrokeJoin.Round))
            }
        }
        SealWear.NIGHTCAP -> {
            part(SLEEVE, VIOLET, VIOLET_LINE)
            for (at in listOf(Offset(50f, 33.6f), Offset(59.4f, 30.8f), Offset(69f, 33f))) drawCircle(Color(0xFFFFF0B0), 1.2f, at)
            brim(VIOLET_LINE)
            ball(Offset(78.2f + 0.7f * wave, 44.6f), 3.4f, VIOLET_LINE)
        }
        SealWear.PARTY -> {
            drawPath(CONE, RED)
            clipPath(CONE) {
                for (i in 0..3) drawLine(if (i % 2 == 0) GOLD else CREAM, Offset(42f, 38f - i * 6.6f), Offset(68f, 31f - i * 6.6f), 2.6f)
            }
            drawPath(CONE, RED_LINE, style = Stroke(1.3f, join = StrokeJoin.Round))
            for (i in 0..5) rotate(i * 60f + 14f * wave, Offset(55.4f, 15.4f)) { drawLine(GOLD, Offset(55.4f, 15.4f), Offset(55.4f, 11f), 1.7f, StrokeCap.Round) }
        }
    }
}

/** Around the neck, with a loose end that hangs from [knot]. */
private fun DrawScope.scarf(knot: Offset, swing: Float, part: (Path, Color, Color) -> Unit) {
    rotate(swing, knot) {
        part(Path().apply {
            moveTo(knot.x - 3.4f, knot.y - 1f); lineTo(knot.x + 3.4f, knot.y - 1f); lineTo(knot.x + 4f, knot.y + 12f); lineTo(knot.x - 4f, knot.y + 12f); close()
        }, RED, RED_LINE)
        drawLine(CREAM, Offset(knot.x - 3.2f, knot.y + 8.6f), Offset(knot.x + 3.2f, knot.y + 8.6f), 1.8f)
    }
    part(BAND, RED, RED_LINE)
}
