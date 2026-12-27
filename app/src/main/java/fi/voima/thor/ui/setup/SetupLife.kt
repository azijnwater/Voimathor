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
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

private fun path(d: String): Path = PathParser().parsePathString(d).toPath()

/** Voima's friends, on the body Voima has, as the website and Discord draw them. */
internal enum class Friend(val fur: Color, val line: Color, val belly: Color) {
    PENGUIN(Color(0xFF5A6B8C), Color(0xFF36435F), Color.White),
    BUNNY(Color(0xFFF3ECFB), Color(0xFFA894CC), Color.White),
    CHICK(Color(0xFFFFE27A), Color(0xFFD9A52E), Color(0xFFFFF3BF)),
    HAMSTER(Color(0xFFF2C793), Color(0xFFB98548), Color(0xFFFFFAF2)),
}

private val PENGUIN_WING = path("M37 54Q26.6 60 29.4 69.4Q35 70.4 38.4 64.6Z")
private val CHICK_WING = path("M37 57Q28.4 57.6 28 65Q33.6 69.6 38 66Z")
private val CHICK_TUFT = path("M54 35Q51.4 28.6 47.4 29.6M54 35Q54 27.4 54.6 26M54 35Q57 29.2 60.6 30.4")
private val EAR = path("M43.4 38Q36.4 18.4 41.6 17Q48.6 16.4 50.8 35.4Z")
private val EAR_INSIDE = path("M44.6 33Q40.6 21.4 42.8 20.6Q46.4 21.4 48 33Z")
private val HAMSTER_EAR = path("M44.8 38.4Q35.4 40.4 37 34T44.4 31.2Q48.4 33 48.6 35.6Z")
private val HAMSTER_EAR_INSIDE = path("M43.6 36.4Q39 37.2 39.8 34.6T44.8 34Z")
private val SEED = path("M50.6 66L54 60.8L57.4 66Q54 68.4 50.6 66Z")
private val BEAK = path("M50.4 52.2Q54 49.4 57.6 52.2Q54 57 50.4 52.2Z")
private val GRIN = path("M50.1,54.5 Q52.0,56.8 54.0,54.5 Q56.0,56.8 57.9,54.5")
private val INK = Color(0xFF1E2430)

/** One friend standing on [foot], [tall] pixels high. [hop] is 0 on the ground and 1 at the top of a jump. */
internal fun DrawScope.friend(who: Friend, foot: Offset, tall: Float, hop: Float = 0f, lean: Float = 0f, wing: Float = 0f, tone: (Color) -> Color = { it }) {
    val k = tall / 46f
    drawOval(Color(0xFF102A54).copy(alpha = 0.13f * (1f - 0.5f * hop)), foot + Offset(-20f * k, -3.8f * k), Size(40f * k, 7.6f * k))
    withTransform({
        translate(foot.x - 54f * k, foot.y - (77.5f + 26f * hop) * k)
        scale(k, k, Offset.Zero)
        rotate(lean, Offset(54f, 76f))
    }) {
        val fur = tone(who.fur)
        val line = tone(who.line)
        fun both(draw: DrawScope.() -> Unit) { draw(); scale(-1f, 1f, Offset(54f, 0f)) { draw() } }
        val feet = if (who == Friend.BUNNY) Color.White else if (who == Friend.HAMSTER) who.fur else Color(0xFFFFB04D)
        for (x in listOf(47f, 61f)) drawOval(tone(feet), Offset(x - 5f, 74.2f), Size(10f, 4.8f))
        when (who) {
            Friend.BUNNY -> both { drawPath(EAR, fur); drawPath(EAR, line, style = Stroke(1.5f)); drawPath(EAR_INSIDE, tone(Color(0xFFFFB3C2))) }
            Friend.HAMSTER -> both { drawPath(HAMSTER_EAR, fur); drawPath(HAMSTER_EAR, line, style = Stroke(1.5f)); drawPath(HAMSTER_EAR_INSIDE, tone(Color(0xFFFFB3C2))) }
            Friend.PENGUIN, Friend.CHICK -> both {
                val shape = if (who == Friend.CHICK) CHICK_WING else PENGUIN_WING
                rotate(wing, Offset(38f, 56f)) { drawPath(shape, tone(if (who == Friend.CHICK) Color(0xFFFFD34F) else Color(0xFF4A5A7A))); drawPath(shape, line, style = Stroke(1.4f)) }
            }
        }
        if (who == Friend.CHICK) drawPath(CHICK_TUFT, line, style = Stroke(1.8f, cap = StrokeCap.Round))
        drawPath(BODY, fur)
        clipPath(BODY) {
            drawOval(tone(who.belly).copy(alpha = 0.85f), Offset(42.4f, 57.6f), Size(23.2f, 18.8f))
            if (who == Friend.PENGUIN) {
                for (x in listOf(47.4f, 60.6f)) drawOval(tone(Color.White), Offset(x - 8.6f, 41.2f), Size(17.2f, 17.6f))
                drawOval(tone(Color.White), Offset(41f, 54.4f), Size(26f, 23.2f))
            }
            if (who == Friend.HAMSTER) for (x in listOf(42f, 66f)) drawOval(tone(who.belly), Offset(x - 8.4f, 49.4f), Size(16.8f, 13.2f))
        }
        drawPath(BODY, line, style = Stroke(1.5f))
        for (x in listOf(43.2f, 64.8f)) drawOval(Color(0xFFFF9EB5).copy(alpha = 0.55f), Offset(x - 2.8f, 50.5f), Size(5.6f, 3.4f))
        for (x in listOf(46.8f, 61.2f)) {
            if (hop > 0.05f) drawPath(Path().apply { moveTo(x - 2.4f, 49.2f); quadraticTo(x, 46f, x + 2.4f, 49.2f) }, INK, style = Stroke(1.4f, cap = StrokeCap.Round))
            else { drawCircle(INK, 2.6f, Offset(x, 48.2f)); drawCircle(Color.White, 0.95f, Offset(x - 0.75f, 47.3f)) }
        }
        if (who == Friend.HAMSTER) {
            drawPath(SEED, tone(Color(0xFF6B5B4A)))
            for (x in listOf(50f, 58f)) { drawCircle(fur, 2.3f, Offset(x, 66f)); drawCircle(line, 2.3f, Offset(x, 66f), style = Stroke(1f)) }
        }
        if (who == Friend.BUNNY || who == Friend.HAMSTER) {
            drawOval(Color(0xFFFF8FA3), Offset(52.1f, 50.5f), Size(3.8f, 2.6f))
            drawPath(GRIN, Color(0xFF2D3648), style = Stroke(1.35f, cap = StrokeCap.Round))
        } else { drawPath(BEAK, Color(0xFFFFB04D)); drawPath(BEAK, Color(0xFFCC7A1A), style = Stroke(0.9f, join = StrokeJoin.Round)) }
    }
}

/** Who comes by in a place: [first] so many seconds after setup starts, then again [every] so many. A visit [lasts] so long. */
private enum class Visitor(val first: Float, val every: Float, val lasts: Float) {
    WHALE(1.4f, 12f, 4.4f), DOLPHINS(0.6f, 10f, 2.4f), SHINE(1.2f, 9f, 2.2f);

    fun since(t: Float, doings: Doings?) = (t - (doings?.came ?: first)).let { if (it < 0f) null else it % every }
}

/** Before setup began, in seconds. */
internal const val LONG_AGO = -1000f
/** How long the slowest answer to a choice takes, in seconds. */
private const val ANSWER = 3.2f

/** What the player set off in a place. Something that is still moving is left to finish: starting it again would make it jump. */
internal class Doings(scene: SetupScene) {
    private val visitor = when (scene) {
        SetupScene.FLOES -> Visitor.WHALE
        SetupScene.SUNSET -> Visitor.DOLPHINS
        SetupScene.RAINBOW -> Visitor.SHINE
        else -> null
    }
    var picked = LONG_AGO; private set
    var times = 0; private set
    var came = visitor?.first ?: 0f; private set

    fun pick(now: Float) {
        if (now - picked > ANSWER) { picked = now; times++ }
        val since = visitor?.since(now, this)
        if (visitor != null && (since == null || since > visitor.lasts)) came = now
    }
}

/**
 * What lives in the places of setup. [t] is in seconds, [u] is one dp on the top screen, [doings] is what the player
 * set off, and [tone] dims a colour with the place. Everything follows from the time, so nothing else is kept.
 */
internal class SetupLife(private val d: DrawScope, private val t: Float, private val u: Float, private val doings: Doings?, private val tone: (Color) -> Color) {
    /** How many seconds ago the player chose something. */
    private val picked = t - (doings?.picked ?: LONG_AGO)
    private val w = d.size.width
    private val h = d.size.height
    private fun turn(x: Float) = sin(x * 2 * PI).toFloat()
    /** From 1 straight after a choice to 0 [lasts] seconds later. */
    fun cheer(lasts: Float) = (1f - picked / lasts).coerceIn(0f, 1f)
    /** How far a hurry has taken something: one more for every choice, each in [lasts] seconds. */
    private fun hurried(lasts: Float) = if (doings == null || doings.times == 0) 0f else doings.times - 1f + soft(1f - cheer(lasts))
    private fun at(x: Float, y: Float) = Offset(x * w, y * h)
    private fun soft(x: Float) = x.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }

    // ---- Sea ice: a whale -----------------------------------------------------------------------------

    /** Comes up for air at [x], blows, and shows its tail on the way down. It also comes when the player chooses something. */
    fun whale(x: Float, y: Float, scale: Float) {
        val p = Visitor.WHALE.since(t, doings) ?: return
        if (p > Visitor.WHALE.lasts) return
        val k = scale * u
        val sea = y * h
        val deep = tone(Color(0xFF3F78B8))
        val dark = tone(Color(0xFF2F5F9C))
        val back = p / 2.3f
        val up = if (back < 0.3f) soft(back / 0.3f) else 1f - soft((back - 0.55f) / 0.45f)
        d.clipRect(bottom = sea + 2f * k) {
            // The head comes up, looks around and rolls forward again.
            if (back < 1f) withTransform({
                translate(x * w, sea + (78f * (1f - up) - 20f * up) * k); scale(k, k, Offset.Zero); rotate(9f - 16f * back, Offset(10f, 40f))
            }) {
                drawPath(WHALE, Brush.verticalGradient(listOf(tone(Color(0xFF5C97D6)), deep), -46f, 30f))
                clipPath(WHALE) {
                    drawPath(WHALE_BELLY, tone(Color(0xFFE6F4FF)))
                    for (i in 0..3) drawPath(Path().apply { moveTo(-90f + i * 5f, 21f + i * 8f); quadraticTo(-56f, 25f + i * 8f, -22f + i * 5f, 30f + i * 8f) }, tone(Color(0xFFB4D3F0)), style = Stroke(1.8f))
                    drawOval(Color.White.copy(alpha = 0.24f), Offset(-52f, -43f), Size(66f, 13f))
                }
                drawPath(WHALE, dark, style = Stroke(2.2f, join = StrokeJoin.Round))
                drawPath(WHALE_SMILE, dark, style = Stroke(2.6f, cap = StrokeCap.Round))
                drawOval(Color(0xFFFF9EB5).copy(alpha = 0.6f), Offset(-42f, 1f), Size(13f, 7.5f))
                if (back in 0.44f..0.50f) drawLine(INK, Offset(-55f, -6f), Offset(-46f, -6f), 2.4f, StrokeCap.Round)
                else { drawCircle(INK, 5f, Offset(-50.5f, -6.5f)); drawCircle(Color.White, 1.9f, Offset(-52.2f, -8.4f)) }
            }
            // Then the tail goes up, hangs there and slides away.
            val tail = (p - 2.0f) / 2.3f
            if (tail in 0f..1f) {
                val up = if (tail < 0.35f) soft(tail / 0.35f) else 1f - soft((tail - 0.45f) / 0.55f)
                val foot = Offset(x * w + 26f * k, sea + 12f * k)
                withTransform({ rotate(-9f + 16f * tail, foot); translate(foot.x, foot.y + 104f * k * (1f - up)); scale(k, k, Offset.Zero) }) {
                    drawPath(FLUKE, Brush.verticalGradient(listOf(deep, dark), -96f, 0f))
                    drawPath(FLUKE_SHINE, Color.White.copy(alpha = 0.22f))
                }
            }
        }
        // Its breath: a fountain that opens into two plumes.
        val blow = p - 0.62f
        if (blow in 0f..1.5f) {
            val top = Offset(x * w - 16f * k, sea - 62f * k)
            repeat(44) { i ->
                val seed = i * 0.6180339f % 1f
                val age = blow - seed * 0.55f
                if (age !in 0f..0.95f) return@repeat
                val side = if (i % 2 == 0) 1f else -1f
                val out = side * (10f + 34f * (i * 0.37f % 1f)) * age / 0.95f * 1.5f
                val high = 190f * age - 158f * age * age
                d.drawCircle(tone(Color.White).copy(alpha = 0.85f * (1f - age / 0.95f)), (3.4f + 7f * age) * k, top + Offset(out * k, -high * k))
            }
        }
        // Foam where it breaks the water.
        val tail = (p - 2.0f) / 2.3f
        fun foam(centre: Float, half: Float, strong: Float) = repeat(15) { i ->
            val along = (i - 7) / 7f
            d.drawCircle(tone(Color.White).copy(alpha = 0.92f * strong), (3.4f + 3.6f * (i * 0.6180339f % 1f) + turn(t * 1.3f + i * 0.3f)) * k * (1f - 0.4f * abs(along)),
                Offset(x * w + (centre + half * along) * k, sea + (2.5f + 1.8f * turn(t * 0.9f + i * 0.21f)) * k))
        }
        if (up > 0.02f && back < 1f) foam(0f, 60f + 36f * up, (up * 2f).coerceAtMost(1f))
        if (tail in 0f..1f) foam(26f, 28f, (sin(tail * PI).toFloat() * 2f).coerceAtMost(1f))
    }

    // ---- Snow: penguins on their way home -------------------------------------------------------------

    fun iglooLight(x: Float, y: Float) {
        val flicker = 0.82f + 0.12f * turn(t / 1.7f) + 0.06f * turn(t / 0.43f)
        val centre = at(x, y) + Offset(0f, 4f * u)
        d.withTransform({ scale(1f, 0.20f, centre) }) {
            drawCircle(Brush.radialGradient(listOf(tone(Color(0xFFFFCB6B)).copy(alpha = 0.75f * flicker), Color(0x00FFCB6B)), centre, 92f * u), 92f * u, centre)
        }
    }

    /** Smoke from the igloo's roof. */
    fun smoke(x: Float, y: Float) = repeat(6) { i ->
        val p = (t / 4.2f + i / 6f) % 1f
        val at = at(x, y) + Offset((10f * turn(t / 5f + i * 0.21f) * p + 26f * p * p) * u, -(6f + 62f * p) * u)
        d.drawCircle(tone(Color.White).copy(alpha = 0.60f * sin(p * PI).toFloat()), (3.5f + 9f * p) * u, at)
    }

    /** They hop when the player chooses something. */
    fun penguins(ground: (Float) -> Float, home: Float) = repeat(3) { i ->
        // One after the other over the hill, in at the door, and again.
        val way = (t * 0.020f + 0.50f - i * 0.082f).mod(1.25f)
        val x = 1.06f - way * (1.06f - home) / 1f
        val near = (x - home) / 0.05f
        if (x < home) return@repeat
        val step = t * 2.1f + i * 0.4f
        val hop = 0.10f * abs(turn(step / 2f)) + cheer(1.3f) * abs(turn((picked + i * 0.07f) * 1.6f)) * 0.9f
        val size = (if (i == 1) 34f else 44f) * u * near.coerceIn(0.45f, 1f)
        d.friend(Friend.PENGUIN, Offset(x * w, ground(x) + 9f * u), size, hop, 7f * turn(step / 2f + 0.25f), 28f * cheer(1.3f) + 6f * turn(step), tone)
    }

    /** Flakes close by, large and out of focus, so the snow has depth. */
    fun nearSnow() = repeat(9) { i ->
        val seed = i * 0.6180339f % 1f
        val y = (i * 0.29f + t * (0.13f + 0.05f * seed)) % 1.24f - 0.12f
        val x = (seed + 0.03f * turn(t / 7f + seed)).mod(1f)
        val r = (13f + 12f * (i * 0.37f % 1f)) * u
        d.drawCircle(Brush.radialGradient(listOf(tone(Color.White).copy(alpha = 0.62f), Color(0x00FFFFFF)), at(x, y), r), r, at(x, y))
    }

    // ---- Under water ----------------------------------------------------------------------------------

    fun jellyfish(x: Float, y: Float, size: Float, color: Color, shift: Float) {
        val beat = (t / 2.6f + shift) % 1f
        // A quick squeeze lifts it, then it sinks a little.
        val squeeze = if (beat < 0.3f) sin(beat / 0.3f * PI / 2).toFloat() else cos((beat - 0.3f) / 0.7f * PI / 2).toFloat()
        val rise = 0.05f * turn(t / 23f + shift) - 0.012f * squeeze
        val centre = at(x + 0.008f * turn(t / 9f + shift), y + rise)
        val k = size * u
        val half = 25f * (1f - 0.20f * squeeze)
        val tall = 27f * (1f + 0.16f * squeeze)
        val skin = tone(color)
        val glow = 62f * k
        d.drawCircle(Brush.radialGradient(listOf(skin.copy(alpha = 0.42f + 0.2f * squeeze), skin.copy(alpha = 0f)), centre, glow), glow, centre)
        d.withTransform({ translate(centre.x, centre.y); scale(k, k, Offset.Zero) }) {
            repeat(5) { i ->
                val from = (i - 2) * half * 0.36f
                val sway = 7f * turn(t / 2.6f + shift - 0.18f + i * 0.09f)
                val long = 38f + 9f * (i % 2) - 8f * squeeze
                drawPath(Path().apply { moveTo(from, 0f); cubicTo(from + sway * 0.4f, long * 0.33f, from - sway, long * 0.66f, from * 0.7f + sway, long) },
                    skin.copy(alpha = 0.75f), style = Stroke(if (i == 2) 3.4f else 2f, cap = StrokeCap.Round))
            }
            val bell = Path().apply {
                moveTo(-half, 2f); cubicTo(-half * 1.05f, -tall * 1.25f, half * 1.05f, -tall * 1.25f, half, 2f)
                for (i in 0 until 5) half.let { val a = it - it * 0.4f * i; quadraticTo(a - it * 0.2f, 7f, a - it * 0.4f, 2f) }
                close()
            }
            drawPath(bell, Brush.verticalGradient(listOf(tone(Color.White).copy(alpha = 0.95f), skin.copy(alpha = 0.90f)), -tall, 6f))
            drawPath(bell, skin, style = Stroke(1.6f, join = StrokeJoin.Round))
            drawOval(Color.White.copy(alpha = 0.6f), Offset(-half * 0.55f, -tall * 0.72f), Size(half * 0.5f, tall * 0.26f))
        }
    }

    /** Small fish that swim as one, and dart away when the player chooses something. */
    fun shoal(y: Float, color: Color) {
        val lead = (t * 0.034f + 0.30f + 0.16f * hurried(1.6f)).mod(1.5f) - 0.25f
        repeat(22) { i ->
            val seed = i * 0.6180339f % 1f
            val row = (i * 0.7548777f % 1f) - 0.5f
            val x = lead - 0.17f * seed + 0.004f * turn(t / 1.9f + seed)
            val lift = 0.022f * turn(x * 1.4f + t / 11f) + 0.13f * row * (0.85f + 0.15f * turn(t / 3.3f + seed))
            val slope = 14f * cos((x * 1.4f + t / 11f) * 2 * PI).toFloat()
            d.withTransform({ translate(x * w, (y + lift) * h); rotate(slope * 0.5f, Offset.Zero); scale(u, u, Offset.Zero) }) {
                val tail = 2.4f * turn(t * 2.4f + seed)
                val body = tone(color)
                drawPath(Path().apply { moveTo(-5f, 0f); lineTo(-11f, -4f + tail); lineTo(-11f, 4f + tail); close() }, body.copy(alpha = 0.9f))
                drawOval(body, Offset(-7f, -3.6f), Size(15f, 7.2f))
                drawOval(tone(Color.White).copy(alpha = 0.55f), Offset(-3f, 0.2f), Size(9f, 2.6f))
                drawCircle(INK, 0.9f, Offset(5f, -0.9f))
            }
        }
    }

    // ---- Clouds: a balloon ----------------------------------------------------------------------------

    /** Drifts by, and its burner lifts it when the player chooses something. */
    fun balloon(x: Float, y: Float, size: Float) {
        val lift = cheer(3f).let { sin(it * PI).toFloat() }
        val at = at(x + 0.012f * turn(t / 17f), y + 0.014f * turn(t / 7f) - 0.05f * lift)
        val burning = maxOf(cheer(0.9f) * 3f, (turn(t / 6.5f) - 0.72f) * 5f).coerceIn(0f, 1f)
        d.withTransform({ translate(at.x, at.y); scale(size * u, size * u, Offset.Zero); rotate(3f * turn(t / 5f), Offset(0f, -60f)) }) {
            val rope = tone(Color(0xFFA97C5A))
            for (side in floatArrayOf(-1f, 1f)) drawLine(rope, Offset(side * 9f, 1f), Offset(side * 13f, -22f), 1.3f)
            clipPath(BALLOON) {
                BALLOON_COLORS.forEachIndexed { i, color ->
                    val half = 40f - i * 13.4f
                    drawOval(tone(color), Offset(-half, -104f), Size(2 * half, 96f))
                }
                drawOval(Color.White.copy(alpha = 0.34f), Offset(-27f, -92f), Size(17f, 34f))
                drawRect(Brush.verticalGradient(listOf(Color(0x00FFB443), Color(0xFFFFE08A).copy(alpha = 0.75f * burning)), -70f, -20f), Offset(-40f, -70f), Size(80f, 50f))
            }
            drawPath(BALLOON, tone(Color(0xFFD9566A)), style = Stroke(1.5f))
            if (burning > 0f) drawPath(Path().apply { moveTo(-3f, -13f); quadraticTo(-4f, -20f, 0f, -20f - 10f * burning - turn(t * 5f)); quadraticTo(4f, -20f, 3f, -13f); close() }, Color(0xFFFFC94D).copy(alpha = burning))
            // Someone is aboard.
            withTransform({ translate(-54f * 0.36f, -10f - 60f * 0.36f + 4f); scale(0.36f, 0.36f, Offset.Zero) }) {
                drawPath(BODY, tone(Color.White)); drawPath(BODY, tone(Color(0xFF7BA4D9)), style = Stroke(2.6f))
                for (ex in floatArrayOf(46.8f, 61.2f)) drawCircle(INK, 3f, Offset(ex, 48.2f))
                drawOval(INK, Offset(51.4f, 50.3f), Size(5.2f, 3.6f))
            }
            drawRoundRect(tone(Color(0xFFD9A06B)), Offset(-11f, 0f), Size(22f, 15f), CornerRadius(4f))
            drawRoundRect(rope, Offset(-11f, 0f), Size(22f, 15f), CornerRadius(4f), style = Stroke(1.3f))
            for (i in 0..1) drawLine(rope.copy(alpha = 0.7f), Offset(-10f, 5f + 5f * i), Offset(10f, 5f + 5f * i), 1f)
        }
    }

    // ---- Mountains: a fox -----------------------------------------------------------------------------

    /** Looks out from behind the trees now and then, and at once when the player chooses something. */
    fun fox(x: Float, y: Float, size: Float) {
        val own = soft((turn(t / 11f + 0.05f) - 0.1f) * 2.4f)
        val out = maxOf(own, soft(cheer(3.2f) * 4f) * soft(picked * 4f))
        if (out <= 0.01f) return
        val at = at(x, y)
        d.withTransform({ translate(at.x + 34f * u * size * (1f - out), at.y); scale(size * u, size * u, Offset.Zero); rotate(-10f * out + 1.5f * turn(t / 1.7f), Offset(12f, 0f)) }) {
            val fur = tone(Color(0xFFFF9A5C))
            val line = tone(Color(0xFFD9703A))
            withTransform({ rotate(10f * out, Offset(12f, 0f)) }) {
                for (x in floatArrayOf(8f, 17f, 36f)) drawRoundRect(line, Offset(x, -12f), Size(6f, 15f), CornerRadius(3f))
                drawRoundRect(fur, Offset(0f, -27f), Size(48f, 22f), CornerRadius(11f)); drawRoundRect(line, Offset(0f, -27f), Size(48f, 22f), CornerRadius(11f), style = Stroke(1.4f))
            }
            drawPath(FOX_EARS, fur); drawPath(FOX_EARS, line, style = Stroke(1.4f, join = StrokeJoin.Round))
            drawPath(FOX_HEAD, fur)
            clipPath(FOX_HEAD) { drawPath(FOX_CHEEKS, tone(Color(0xFFFFF6E8))) }
            drawPath(FOX_HEAD, line, style = Stroke(1.4f, join = StrokeJoin.Round))
            val shut = (t + 0.6f) % 3.7f < 0.14f
            for (ex in floatArrayOf(-8f, 8f)) if (shut) drawLine(INK, Offset(ex - 2f, -20f), Offset(ex + 2f, -20f), 1.5f, StrokeCap.Round) else {
                drawCircle(INK, 2.6f, Offset(ex, -20f)); drawCircle(Color.White, 0.9f, Offset(ex - 0.8f, -21f))
            }
            drawOval(INK, Offset(-2.6f, -13.6f), Size(5.2f, 3.8f))
        }
    }

    /** Morning mist between the mountains and the hill in front. */
    fun mist(y: Float) = repeat(3) { i ->
        val x = (i * 0.37f + t / (70f + 20f * i)).mod(1.4f) - 0.2f
        val wide = (0.46f + 0.10f * i) * w
        val centre = Offset(x * w, (y + 0.035f * i) * h)
        d.withTransform({ scale(1f, 0.13f, centre) }) {
            drawCircle(Brush.radialGradient(listOf(tone(Color.White).copy(alpha = 0.72f), Color(0x00FFFFFF)), centre, wide), wide, centre)
        }
    }

    // ---- Rainbow: a shine runs along it ---------------------------------------------------------------

    fun shine(centre: Offset, outer: Float, band: Float, bands: Int) {
        val p = (Visitor.SHINE.since(t, doings) ?: return) / Visitor.SHINE.lasts
        if (p > 1f) return
        val a = 180f + 180f * (p * p * (3f - 2f * p))
        val r = outer - band * (bands - 1) / 2f
        val strong = sin(p * PI).toFloat()
        repeat(12) { i ->
            d.drawArc(Color.White.copy(alpha = 0.075f * strong), a - 20f + i * 0.9f, 24f - i * 1.8f, false, centre - Offset(r, r), Size(2 * r, 2 * r), style = Stroke(band * bands))
        }
        repeat(16) { i ->
            val seed = i * 0.6180339f % 1f
            val behind = Math.toRadians((a - 3f - 34f * seed).toDouble())
            val out = r + band * bands * (0.75f * (i * 0.37f % 1f) - 0.2f) + 26f * u * seed
            twinkle(centre + Offset(out * cos(behind).toFloat(), out * sin(behind).toFloat()), (3f + 7f * (i * 0.7548777f % 1f)) * u * strong * (1f - 0.7f * seed), Color.White)
        }
    }

    private fun twinkle(at: Offset, r: Float, color: Color) = d.drawPath(Path().apply {
        moveTo(at.x, at.y - r); quadraticTo(at.x, at.y, at.x + r, at.y); quadraticTo(at.x, at.y, at.x, at.y + r)
        quadraticTo(at.x, at.y, at.x - r, at.y); quadraticTo(at.x, at.y, at.x, at.y - r)
    }, color)

    // ---- Wind: a kite, and grass that bends -----------------------------------------------------------

    fun kite(x: Float, y: Float, size: Float, hand: Offset) {
        val gust = cheer(2.4f) * sin(cheer(2.4f) * PI).toFloat()
        val at = at(x + 0.03f * turn(t / 6.1f) - 0.02f * gust, y + 0.035f * turn(t / 4.3f + 0.2f) - 0.05f * gust)
        val from = at(hand.x, hand.y)
        d.drawPath(Path().apply { moveTo(from.x, from.y); quadraticTo((from.x + at.x) / 2f, maxOf(from.y, at.y) - 6f * u, at.x, at.y) }, tone(Color(0xFF7FA894)).copy(alpha = 0.8f), style = Stroke(1.2f * u))
        d.withTransform({ translate(at.x, at.y); scale(size * u, size * u, Offset.Zero); rotate(24f + 12f * turn(t / 2.9f) + 26f * gust * turn(t * 1.2f), Offset.Zero) }) {
            val tail = Path().apply {
                moveTo(0f, 32f)
                for (i in 1..14) lineTo(7f * (i / 14f + 0.3f) * turn(i / 7f - t * 0.9f), 32f + i * 5f)
            }
            drawPath(tail, tone(Color(0xFFD9566A)), style = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            for (i in intArrayOf(4, 8, 12)) {
                val bow = Offset(7f * (i / 14f + 0.3f) * turn(i / 7f - t * 0.9f), 32f + i * 5f)
                drawPath(Path().apply { moveTo(bow.x - 6f, bow.y - 3.4f); lineTo(bow.x + 6f, bow.y + 3.4f); lineTo(bow.x + 6f, bow.y - 3.4f); lineTo(bow.x - 6f, bow.y + 3.4f); close() }, tone(KITE[i / 4 % 4]))
            }
            for (i in 0..3) drawPath(Path().apply {
                moveTo(0f, 0f)
                when (i) { 0 -> { lineTo(0f, -26f); lineTo(20f, 0f) }; 1 -> { lineTo(20f, 0f); lineTo(0f, 32f) }; 2 -> { lineTo(0f, 32f); lineTo(-20f, 0f) }; else -> { lineTo(-20f, 0f); lineTo(0f, -26f) } }
                close()
            }, tone(KITE[i]))
            drawPath(Path().apply { moveTo(0f, -26f); lineTo(20f, 0f); lineTo(0f, 32f); lineTo(-20f, 0f); close() }, tone(Color.White), style = Stroke(1.8f, join = StrokeJoin.Round))
        }
    }

    fun grass(ground: (Float) -> Float) = repeat(64) { i ->
        val x = (i + (i * 0.6180339f % 1f)) / 64f
        val gust = turn(x * 1.6f - t / 2.6f)
        val lean = (7f + 6f * gust + 13f * cheer(2f)) * u
        val tall = (13f + 12f * (i * 0.7548777f % 1f)) * u
        val foot = Offset(x * w, ground(x) + (4f + 12f * (i * 0.37f % 1f)) * u)
        d.drawPath(Path().apply { moveTo(foot.x, foot.y); quadraticTo(foot.x, foot.y - tall * 0.6f, foot.x + lean, foot.y - tall) },
            tone(GRASS[i % 3]), style = Stroke(2.4f * u, cap = StrokeCap.Round))
        if (i % 9 == 4) d.drawCircle(tone(KITE[i % 4]), 3.4f * u, Offset(foot.x + lean, foot.y - tall))
    }

    /** Seeds on the wind. */
    fun seeds() = repeat(12) { i ->
        val seed = i * 0.6180339f % 1f
        val x = (seed + t * (0.05f + 0.03f * seed) + 0.12f * hurried(2f)).mod(1.1f) - 0.05f
        val at = at(x, 0.30f + 0.52f * (i * 0.7548777f % 1f) + 0.03f * turn(t / 3.7f + seed))
        for (k in 0..4) {
            val a = Math.toRadians(-150.0 + 30.0 * k + 12f * turn(t / 2.3f + seed))
            d.drawLine(tone(Color.White), at, at + Offset(9f * u * cos(a).toFloat(), 9f * u * sin(a).toFloat()), 1.4f * u, StrokeCap.Round)
        }
        d.drawLine(tone(Color(0xFFBFD9C4)), at, at + Offset(-1.5f * u, 7f * u), 1.2f * u, StrokeCap.Round)
    }

    // ---- Sunset: dolphins -----------------------------------------------------------------------------

    /** Two jump across the sun's path, one just after the other. */
    fun dolphins(y: Float) {
        val p = Visitor.DOLPHINS.since(t, doings) ?: return
        val sea = y * h
        for (i in 0..1) {
            val x = (p - i * 0.30f) / 1.35f
            if (x > -0.1f && x < 2f) {
                val from = (0.31f - 0.045f * i) * w
                val far = 0.25f * w
                val high = (68f - 12f * i) * u
                if (x in 0f..1f) {
                    val at = Offset(from + far * x, sea + 12f * u - high * 4f * x * (1f - x))
                    val slope = Math.toDegrees(kotlin.math.atan2(-high * 4f * (1f - 2f * x), far).toDouble()).toFloat()
                    d.clipRect(bottom = sea + 3f * u) {
                        withTransform({ translate(at.x, at.y); rotate(slope, Offset.Zero); scale((0.86f - 0.14f * i) * u, (0.86f - 0.14f * i) * u, Offset.Zero) }) {
                            drawPath(DOLPHIN, Brush.verticalGradient(listOf(tone(Color(0xFF6D5A9E)), tone(Color(0xFF8E77B8))), -16f, 14f))
                            clipPath(DOLPHIN) { drawPath(DOLPHIN_BELLY, tone(Color(0xFFFFD9C9))) }
                            drawCircle(INK, 2f, Offset(26f, -3f))
                        }
                    }
                }
                for ((start, across) in listOf(0.06f to 0.03f, 0.95f to 0.97f)) d.splash(Offset(from + far * across, sea + 3f * u), (x - start) * 1.35f, 0.42f, u, tone(Color(0xFFF0A090)))
            }
        }
    }

    // ---- Finish: friends and fireworks ----------------------------------------------------------------

    fun party(ground: (Float) -> Float) = PARTY.forEachIndexed { i, (who, side) ->
        val x = if (side < 0f) 1f + side * u / w else side * u / w
        val beat = t * 1.25f + i * 0.21f
        val hop = abs(turn(beat / 2f)).let { it * it } * (0.42f + 0.5f * cheer(2f))
        d.friend(who, Offset(x * w, ground(x) + 12f * u), (if (i % 2 == 0) 56f else 46f) * u, hop, 7f * turn(beat / 2f + 0.1f), 30f + 24f * turn(beat), tone)
    }

    /** Five in turn, and three more when the player chooses something. */
    fun fireworks() = repeat(8) { i ->
        val seed = i * 0.6180339f % 1f
        val own = (t / 4.4f + i / 5f) % 1f * 4.4f
        val age = if (i < 5) own else picked - (i - 5) * 0.18f
        // Beside the step, above the middle.
        val at = at(if (i % 2 == 0) 0.05f + 0.09f * seed else 0.95f - 0.09f * seed, 0.16f + 0.26f * (i * 0.7548777f % 1f))
        val burst = age - 0.45f
        if (age in 0f..0.45f) {
            val up = age / 0.45f
            val from = at + Offset((if (i % 2 == 0) 26f else -26f) * u, 210f * u)
            val head = from + (at - from) * (1f - (1f - up) * (1f - up))
            d.drawLine(Color(0xFFFFC94D).copy(alpha = 0.9f * up), head, head + (from - at) * (0.16f * (1f - up)), 2.4f * u, StrokeCap.Round)
        }
        if (burst in 0f..1.25f) {
            val k = burst / 1.25f
            val reach = (30f + 34f * seed + 24f) * u * (1f - (1f - k) * (1f - k) * (1f - k))
            repeat(18) { n ->
                val a = n / 18f * 2 * PI
                val far = reach * (if (n % 2 == 0) 1f else 0.62f)
                val tip = at + Offset(far * cos(a).toFloat(), far * sin(a).toFloat() + 26f * u * k * k)
                val color = tone(KITE[(n % 2 + i) % 4]).copy(alpha = 1f - k * k * k)
                d.drawLine(color, tip, tip - Offset(cos(a).toFloat(), sin(a).toFloat()) * (12f * u * (1f - k)), (4.2f - 1.8f * k) * u, StrokeCap.Round)
            }
            if (k < 0.25f) d.drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.8f * (1f - k * 4f)), Color(0x00FFFFFF)), at, 40f * u), 40f * u, at)
        }
    }

    // ---- Night: the stars join up into Voima ----------------------------------------------------------

    fun constellation(x: Float, y: Float, size: Float) {
        val k = size * u
        val origin = at(x, y)
        fun star(p: Offset) = origin + Offset((p.x - 54f) * k, (p.y - 56f) * k)
        // It draws itself, shows who it is, fades, and comes back later. A still picture has all of it.
        val time = if (t == 0f) 9f else (t - 1.2f).let { if (it < 0f) return else it % 24f }
        val drawn = soft(time / 3.4f)
        val shown = 1f - soft((time - 17f) / 2f)
        if (shown <= 0f) return
        val blue = Color(0xFFBFE9FF)
        val known = soft((time - 3.2f) / 1.4f) * shown
        if (known > 0f) d.withTransform({ translate(origin.x - 54f * k, origin.y - 56f * k); scale(k, k, Offset.Zero) }) {
            drawPath(BODY, Brush.verticalGradient(listOf(blue.copy(alpha = 0.34f * known), blue.copy(alpha = 0.10f * known)), 34f, 76f))
            val ink = Color.White.copy(alpha = 0.9f * known)
            drawOval(ink, Offset(52f, 50.4f), Size(4f, 2.8f))
            drawPath(GRIN, ink, style = Stroke(1.4f, cap = StrokeCap.Round))
        }
        for (line in SEAL_LINES) {
            val length = LENGTHS.getValue(line)
            var left = length * drawn
            for (i in 0 until line.size - 1) {
                if (left <= 0f) break
                val step = (line[i + 1] - line[i]).getDistance()
                val part = (left / step).coerceAtMost(1f)
                val from = star(line[i])
                d.drawLine(blue.copy(alpha = 0.55f * shown), from, from + (star(line[i + 1]) - from) * part, 1.3f * u, StrokeCap.Round)
                left -= step
            }
            line.forEachIndexed { i, p ->
                val lit = soft((drawn * line.size - i + 0.6f) * 1.4f) * shown
                val r = (1.2f + 0.5f * (i % 3) + 0.3f * turn(t / 3f + i * 0.31f)) * u
                d.drawCircle(blue.copy(alpha = 0.22f * lit), r * 2.6f, star(p))
                d.drawCircle(Color.White.copy(alpha = lit), r, star(p))
            }
        }
    }

    private companion object {
        val BALLOON = path("M-9 -16C-16 -30 -40 -40 -40 -66C-40 -90 -22 -104 0 -104C22 -104 40 -90 40 -66C40 -40 16 -30 9 -16Z")
        val BALLOON_COLORS = listOf(Color(0xFFFF7F8C), Color(0xFFFFF6E8), Color(0xFFFFC94D))
        val FOX_HEAD = path("M0 -4C-10 -6 -19 -13 -19 -23C-19 -31 -10 -34 0 -34C10 -34 19 -31 19 -23C19 -13 10 -6 0 -4Z")
        val FOX_EARS = path("M-18 -24L-17 -45L-4 -33ZM18 -24L17 -45L4 -33Z")
        val FOX_CHEEKS = path("M-22 -20C-12 -19 -5 -17 0 -22C5 -17 12 -19 22 -20V0H-22Z")
        val KITE = listOf(Color(0xFFFF7F9D), Color(0xFFFFB443), Color(0xFF4A8FF0), Color(0xFFA78BFA))
        val GRASS = listOf(Color(0xFF8FD3A8), Color(0xFFA9DFBD), Color(0xFF79C497))
        val DOLPHIN = path("M46 3C40 -1 36 -2 33 -6C26 -15 12 -18 2 -16C-1 -24 -8 -28 -16 -28C-12 -23 -11 -18 -12 -12C-24 -7 -34 1 -42 4C-48 0 -56 0 -61 4C-55 5 -51 8 -49 11C-52 15 -52 20 -50 25C-45 18 -40 12 -34 10C-18 14 4 14 14 11C12 17 8 22 4 25C14 23 21 17 24 9C32 8 40 7 46 3Z")
        val DOLPHIN_BELLY = path("M46 4C28 2 8 6 -34 12V28H46Z")
        val PARTY = listOf(Friend.BUNNY to 42f, Friend.CHICK to 100f, Friend.PENGUIN to -42f, Friend.HAMSTER to -100f)
        val WHALE = path("M-80 64C-98 24 -82 -34 -34 -44C8 -52 44 -30 62 -2C74 14 90 20 106 16V64Z")
        val WHALE_BELLY = path("M-98 10C-70 20 -40 14 -18 26C0 36 4 50 6 66H-98Z")
        val WHALE_SMILE = path("M-86 10C-72 19 -56 17 -44 10")
        val FLUKE = path("M-11 0C-9 -30 -8 -44 -14 -58C-30 -60 -50 -70 -62 -92C-40 -92 -14 -88 0 -72C14 -88 40 -92 62 -92C50 -70 30 -60 14 -58C8 -44 9 -30 11 0Z")
        val FLUKE_SHINE = path("M-52 -87C-34 -86 -12 -80 -3 -68C-20 -72 -38 -76 -52 -87Z")
        val SEAL_LINES = listOf(
            listOf(Offset(54f, 34.5f), Offset(66f, 39.5f), Offset(72f, 52f), Offset(79.5f, 57f), Offset(73f, 64f), Offset(68f, 74f), Offset(54f, 76.2f), Offset(40f, 74f), Offset(29f, 66f), Offset(35.4f, 58f), Offset(42f, 39.5f), Offset(54f, 34.5f)),
            listOf(Offset(47f, 49f)), listOf(Offset(61f, 49f)),
        )
        val LENGTHS = SEAL_LINES.associateWith { line -> line.zipWithNext { a, b -> (b - a).getDistance() }.sum() }
    }
}
