package fi.voima.thor.ui.setup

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
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp

private val WOOD = Color(0xFFB9805A)
private val WOOD_LINE = Color(0xFF7D5139)
private val LAMP = Color(0xFFFFD98A)
private val DUSK = Color(0xFF3A3A78)

/** The gaps between the four buttons along the bottom of the panel. Whoever stands there is not behind a word. */
private const val LEFT_GAP = 0.325f
private const val MIDDLE = 0.515f
private const val RIGHT_GAP = 0.705f

/** Who lives in a wallpaper. A scene in setup has a step in front of it and moves; a wallpaper stands still and has the room. */
internal fun DrawScope.inhabit(scene: SetupScene) {
    val w = size.width
    val h = size.height
    val u = maxOf(w / 832f, h / 468f)
    fun at(x: Float, y: Float) = Offset(x * w, y * h)
    /** Voima with its belly on [foot]. */
    fun voima(mood: SealMood, foot: Offset, span: Float, wear: SealWear? = null, turn: Float = 0f, shadow: Boolean = true) =
        drawVoima(mood, 0.3f, foot - Offset(0f, 0.337f * span), span, turn = turn, shadow = shadow, wear = wear)
    when (scene) {
        SetupScene.COAST -> {
            boat(at(MIDDLE, 0.866f), 0.56f * u, Color(0xFFFF8C8C), Color.White)
            voima(SealMood.SLEEPY, at(RIGHT_GAP, 0.937f), 56f * u)
        }
        SetupScene.PEAKS -> {
            cabin(at(LEFT_GAP, 0.905f), 0.72f * u)
            voima(SealMood.WAVING, at(MIDDLE, 0.925f), 56f * u, SealWear.WOOLLY)
        }
        SetupScene.UNDERWATER -> {
            val swimmer = at(MIDDLE, 0.90f)
            voima(SealMood.PLAYING, swimmer, 66f * u, SealWear.DIVING, turn = 24f, shadow = false)
            for ((x, y, r) in listOf(Triple(26f, -52f, 3.4f), Triple(31f, -66f, 2.4f), Triple(25f, -80f, 4.4f))) {
                drawCircle(Color.White.copy(alpha = 0.30f), r * u, swimmer + Offset(x, y) * u)
                drawCircle(Color.White.copy(alpha = 0.85f), r * u, swimmer + Offset(x, y) * u, style = Stroke(1.2f * u))
            }
        }
        SetupScene.SUNSET -> {
            boat(at(LEFT_GAP, 0.875f), 0.80f * u, Color(0xFF9A5C86), Color(0xFFFFE3C2))
            boat(at(RIGHT_GAP, 0.846f), 0.42f * u, Color(0xFF9A5C86), Color(0xFFFFE3C2))
        }
        SetupScene.GLOW -> {
            // They look up at the lights, in the dark of the ridge.
            fun late(color: Color) = lerp(color, DUSK, 0.36f)
            friend(Friend.PENGUIN, at(LEFT_GAP, 0.945f), 42f * u, lean = 4f) { late(it) }
            friend(Friend.BUNNY, at(RIGHT_GAP, 0.945f), 42f * u, lean = -4f) { late(it) }
            voima(SealMood.PROUD, at(MIDDLE, 0.950f), 60f * u, SealWear.SCARF)
        }
        SetupScene.NIGHT -> {
            tent(at(LEFT_GAP, 0.945f), 0.78f * u)
            voima(SealMood.SLEEPY, at(MIDDLE, 0.950f), 58f * u, SealWear.NIGHTCAP)
        }
        else -> Unit
    }
}

/** A small sailing boat lying in the water at [at]. */
private fun DrawScope.boat(at: Offset, k: Float, hull: Color, sail: Color) = withTransform({ translate(at.x, at.y); scale(k, k, Offset.Zero) }) {
    drawOval(Color(0xFF1C4F86).copy(alpha = 0.18f), Offset(-40f, -4f), Size(80f, 10f))
    drawLine(WOOD_LINE, Offset(0f, -12f), Offset(0f, -78f), 3f, StrokeCap.Round)
    val main = Path().apply { moveTo(4f, -76f); quadraticTo(40f, -50f, 38f, -20f); lineTo(4f, -20f); close() }
    val jib = Path().apply { moveTo(-4f, -68f); quadraticTo(-14f, -40f, -32f, -20f); lineTo(-4f, -20f); close() }
    for (cloth in listOf(main, jib)) { drawPath(cloth, sail); drawPath(cloth, lerp(sail, hull, 0.35f), style = Stroke(2f, join = StrokeJoin.Round)) }
    val body = Path().apply { moveTo(-42f, -14f); lineTo(44f, -14f); quadraticTo(36f, 4f, 22f, 4f); lineTo(-24f, 4f); quadraticTo(-36f, 2f, -42f, -14f); close() }
    drawPath(body, hull)
    drawPath(body, lerp(hull, Color.Black, 0.25f), style = Stroke(2f, join = StrokeJoin.Round))
    drawLine(Color.White.copy(alpha = 0.7f), Offset(-34f, -9f), Offset(34f, -9f), 2f, StrokeCap.Round)
}

/** A log cabin with snow on the roof and the lamp on. */
private fun DrawScope.cabin(foot: Offset, k: Float) = withTransform({ translate(foot.x, foot.y); scale(k, k, Offset.Zero) }) {
    for ((x, y, r) in listOf(Triple(26f, -88f, 5f), Triple(31f, -101f, 7f), Triple(25f, -117f, 9.5f))) drawCircle(Color.White.copy(alpha = 0.75f - r * 0.04f), r, Offset(x, y))
    drawRect(Color(0xFF8C96AD), Offset(20f, -80f), Size(11f, 26f))
    drawRect(WOOD, Offset(-36f, -42f), Size(72f, 42f))
    for (i in 1..4) drawLine(WOOD_LINE.copy(alpha = 0.45f), Offset(-36f, -42f + i * 8.4f), Offset(36f, -42f + i * 8.4f), 1.4f)
    drawRect(WOOD_LINE, Offset(-36f, -42f), Size(72f, 42f), style = Stroke(2f))
    drawCircle(Brush.radialGradient(listOf(LAMP.copy(alpha = 0.55f), LAMP.copy(alpha = 0f)), Offset(17f, -22f), 34f), 34f, Offset(17f, -22f))
    drawRoundRect(LAMP, Offset(8f, -31f), Size(18f, 16f), CornerRadius(3f))
    drawRoundRect(WOOD_LINE, Offset(8f, -31f), Size(18f, 16f), CornerRadius(3f), style = Stroke(2f))
    drawLine(WOOD_LINE, Offset(17f, -31f), Offset(17f, -15f), 1.6f)
    drawRoundRect(Color(0xFF8A5A40), Offset(-24f, -30f), Size(17f, 30f), CornerRadius(4f))
    drawCircle(LAMP, 1.7f, Offset(-11f, -14f))
    val roof = Path().apply { moveTo(-46f, -38f); quadraticTo(-24f, -56f, 0f, -76f); quadraticTo(24f, -56f, 46f, -38f); quadraticTo(40f, -30f, 30f, -38f); quadraticTo(0f, -58f, -30f, -38f); quadraticTo(-40f, -30f, -46f, -38f); close() }
    drawPath(roof, Color.White)
    drawPath(roof, Color(0xFFB5D2EC), style = Stroke(2f, join = StrokeJoin.Round))
}

/** A tent with a lamp inside, so its cloth glows. */
private fun DrawScope.tent(foot: Offset, k: Float) = withTransform({ translate(foot.x, foot.y); scale(k, k, Offset.Zero) }) {
    drawCircle(Brush.radialGradient(listOf(LAMP.copy(alpha = 0.42f), LAMP.copy(alpha = 0f)), Offset(0f, -18f), 82f), 82f, Offset(0f, -18f))
    val cloth = Path().apply { moveTo(-46f, 0f); quadraticTo(-18f, -26f, 0f, -58f); quadraticTo(18f, -26f, 46f, 0f); close() }
    drawPath(cloth, Brush.verticalGradient(listOf(Color(0xFFE98A5B), Color(0xFFFFC172)), -58f, 0f))
    drawPath(cloth, Color(0xFFB25D3E), style = Stroke(2.2f, join = StrokeJoin.Round))
    drawPath(Path().apply { moveTo(-13f, 0f); quadraticTo(-4f, -20f, 0f, -42f); quadraticTo(4f, -20f, 13f, 0f); close() }, Color(0xFFFFF0C2))
    for (side in listOf(-1f, 1f)) drawLine(Color(0xFFB25D3E), Offset(side * 40f, -4f), Offset(side * 58f, 3f), 1.6f, StrokeCap.Round)
}
