package fi.voima.thor.ui.setup

import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

// ---- Northern lights ----------------------------------------------------------------------------------

/** The two ends of the northern lights. A new pair comes in from both sides, where the sticks are, and meets in the middle. */
@Stable
internal class SkyLight(private var to: Pair<Color, Color>) {
    /** The colours at both ends and in the middle when the last pair came, and how bright the sky was. */
    private var from = listOf(to.first, lerp(to.first, to.second, 0.5f), to.second)
    private var bright = 0f
    private val spread = Animatable(1f)

    /** How much brighter the sky is while the colour travels. */
    val flare get() = 1f + 0.7f * sin(spread.value * PI).toFloat() + bright * (1f - spread.value)

    fun at(x: Float): Color {
        val inward = 1f - abs(2f * x - 1f)
        val k = (spread.value * 1.7f - inward * 0.7f).coerceIn(0f, 1f)
        val now = lerp(to.first, to.second, x)
        return if (k >= 1f) now else lerp(if (x < 0.5f) lerp(from[0], from[1], 2f * x) else lerp(from[1], from[2], 2f * x - 1f), now, k)
    }

    suspend fun turn(next: Pair<Color, Color>) {
        if (next == to) return
        // Picked again while the last pair is still on its way: on from what the sky shows.
        val seen = listOf(at(0f), at(0.5f), at(1f))
        bright = flare - 1f
        spread.snapTo(0f)
        from = seen
        to = next
        spread.animateTo(1f, tween(1100, easing = FastOutSlowInEasing))
    }

    companion object {
        val STICKS = Color(0xFF53F5FF) to Color(0xFFFF76BE)
        val NIGHT = Color(0xFF43F2D3) to Color(0xFF5B9DFF)
    }
}

private val HIGH_AIR = Color(0xFF7A5CFF)

/**
 * One curtain of light. Its folds and rays are a mesh with a colour in every corner, so the whole curtain is one draw call.
 * [foot] and [tall] are fractions of the screen.
 */
internal fun DrawScope.curtain(light: SkyLight, t: Float, foot: Float, tall: Float, shift: Float, strength: Float) {
    val mesh = MESHES.get()!!
    val lit = strength * light.flare
    for (i in 0..COLUMNS) {
        val s = i / COLUMNS.toFloat()
        val fold = 0.045f * sin(s * 25f + t * 0.35f + shift * 9f)
        val x = (s * 1.24f - 0.12f + fold) * size.width
        val y = (foot + 0.055f * sin(s * 5.1f + t * 0.21f + shift * 6f) + 0.02f * sin(s * 13f - t * 0.3f + shift * 3f)) * size.height
        val ray = 0.56f + 0.30f * sin(s * 58f + 3f * sin(s * 9f + t * 0.25f + shift * 5f) + t * 0.5f) + 0.14f * sin(s * 117f - t * 0.9f)
        val swell = 0.74f + 0.26f * sin(s * 4.2f - t * 0.33f + shift * 2f)
        val top = tall * size.height * (0.78f + 0.22f * sin(s * 7f + t * 0.17f + shift * 4f)) * (0.7f + 0.5f * ray)
        val low = light.at(s)
        val high = lerp(low, HIGH_AIR.copy(alpha = low.alpha), 0.55f)
        for (row in RISE.indices) {
            val at = i * RISE.size + row
            mesh.points[at * 2] = x + top * RISE[row] * 0.10f
            mesh.points[at * 2 + 1] = y - top * RISE[row]
            val color = if (row < 2) low else high
            mesh.colors[at] = color.copy(alpha = (color.alpha * lit * GLOW[row] * ray * swell).coerceIn(0f, 1f)).toArgb()
        }
    }
    drawIntoCanvas {
        it.nativeCanvas.drawVertices(
            Canvas.VertexMode.TRIANGLES, mesh.points.size, mesh.points, 0, null, 0, mesh.colors, 0, TRIANGLES, 0, TRIANGLES.size, ADDED,
        )
    }
}

private const val COLUMNS = 150
/** How far up the curtain each row of the mesh is, and how bright. */
private val RISE = floatArrayOf(0f, 0.10f, 0.42f, 1f)
private val GLOW = floatArrayOf(0f, 1f, 0.40f, 0f)
private val ADDED = Paint().apply { color = android.graphics.Color.WHITE; blendMode = android.graphics.BlendMode.PLUS }
private val TRIANGLES = ShortArray(COLUMNS * (RISE.size - 1) * 6).also { list ->
    var n = 0
    for (i in 0 until COLUMNS) for (row in 0 until RISE.size - 1) {
        val a = i * RISE.size + row
        val b = a + RISE.size
        for (corner in intArrayOf(a, a + 1, b, b, a + 1, b + 1)) list[n++] = corner.toShort()
    }
}

private class Mesh {
    val points = FloatArray((COLUMNS + 1) * RISE.size * 2)
    val colors = IntArray((COLUMNS + 1) * RISE.size)
}

/** A wallpaper is drawn off the main thread, while setup may be drawing too. */
private val MESHES = ThreadLocal.withInitial { Mesh() }

/** One falls every seven seconds, never the same way twice in a row. */
internal fun DrawScope.shootingStar(t: Float, u: Float) {
    val since = t - 1.2f
    if (since < 0f) return
    val p = since % 7f / 0.95f
    if (p >= 1f) return
    val n = (since / 7f).toInt()
    val start = Offset(size.width * (0.12f + 0.42f * (n * 0.618f % 1f)), size.height * (0.05f + 0.10f * (n * 0.37f % 1f)))
    val way = Offset(size.width * 0.40f, size.height * 0.20f)
    val head = start + way * p
    val tail = start + way * (p - 0.38f).coerceAtLeast(0f)
    val shown = sin(p * PI).toFloat()
    drawLine(Brush.linearGradient(listOf(Color(0x00D0F4FF), Color(0xFFE9FBFF).copy(alpha = shown)), tail, head), tail, head, 2.6f * u, StrokeCap.Round)
    drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.9f * shown), Color(0x0053F5FF)), head, 11f * u), 11f * u, head)
}

// ---- Water --------------------------------------------------------------------------------------------

/** Where the water was touched. It is only read while the place is drawn, which happens every frame anyway. */
internal class WaterTouch {
    private class Ring(val at: Offset, val since: Float, val tap: Boolean)
    private val rings = ArrayDeque<Ring>()
    private var now = 0f

    /** A finger that is drawn along leaves a ring every [gap]. */
    fun touch(at: Offset, tap: Boolean, gap: Float) {
        if (!tap && rings.lastOrNull()?.let { (it.at - at).getDistance() < gap } == true) return
        if (rings.size == MOST) rings.removeFirst()
        rings.addLast(Ring(at, now, tap))
    }

    fun tick(seconds: Float) {
        now = seconds
        while (rings.firstOrNull()?.let { now - it.since > LASTS } == true) rings.removeFirst()
    }

    /** How far something floating at [at] is lifted, from -1 to 1 and dying out. */
    fun lift(at: Offset, u: Float): Float = rings.sumOf { ring ->
        val age = now - ring.since - hypot(ring.at.x - at.x, ring.at.y - at.y) / (420f * u)
        if (age <= 0f) 0.0 else (exp(-2.6f * age) * sin(age * 8.5f) / (1f + (ring.at - at).getDistance() / (190f * u))).toDouble()
    }.toFloat().coerceIn(-1f, 1f)

    /** The rings lie flat on water that begins at [surface], so they are small far away and wide close by. */
    fun DrawScope.drawRings(surface: Float, u: Float, foam: Color, deep: Color) {
        for (ring in rings) {
            val y = ring.at.y.coerceIn(surface + 8f * u, size.height)
            val near = ((y - surface) / (size.height - surface)).coerceIn(0f, 1f)
            val at = Offset(ring.at.x, y)
            val reach = (34f + 58f * near) * u * (if (ring.tap) 1.25f else 0.62f)
            repeat(if (ring.tap) 3 else 1) { i -> ripple(at, now - ring.since - i * 0.17f, reach, u, foam, deep) }
            if (ring.tap) drops(at, now - ring.since, 0.42f, 9, u, foam)
        }
    }

    private companion object {
        const val MOST = 14
        /** Seconds until the last ring of a touch, and what it set rocking, is still. */
        const val LASTS = 1.9f
    }
}

/** One ring, [age] seconds after it began. */
private fun DrawScope.ripple(at: Offset, age: Float, reach: Float, u: Float, foam: Color, deep: Color) {
    val p = age / 1.45f
    if (p <= 0f || p >= 1f) return
    val r = reach * (1f - (1f - p) * (1f - p))
    val left = (1f - p).pow(1.4f)
    fun ring(color: Color, r: Float, down: Float, width: Float) =
        drawOval(color, Offset(at.x - r, at.y - r * FLAT + down), Size(2 * r, 2 * r * FLAT), style = Stroke(width))
    ring(deep.copy(alpha = 0.45f * left), r, 2.4f * u, (1f + 3.4f * left) * u)
    ring(foam.copy(alpha = 0.95f * left), r, 0f, (0.8f + 2.6f * left) * u)
}

/** Drops thrown up at [at]. [force] 1 is Voima jumping. */
private fun DrawScope.drops(at: Offset, age: Float, force: Float, count: Int, u: Float, color: Color) {
    if (age <= 0f || age > 1.3f) return
    repeat(count) { i ->
        val seed = i * 0.6180339f % 1f
        val out = (i + 0.5f) / count * 2f - 1f
        val up = (230f + 210f * seed) * (1f - 0.45f * abs(out)) * force.pow(0.6f)
        val y = -up * age + 340f * age * age
        if (y > 0f) return@repeat
        drawCircle(color.copy(alpha = 0.95f), (1.8f + 3.8f * (i * 0.37f % 1f)) * u * (0.55f + 0.45f * force), at + Offset(out * (34f + 175f * age) * force * u, y * u))
    }
}

/** Water that closes over Voima, or opens for it, at [at]. [sea] is its colour where it isn't blue. */
internal fun DrawScope.splash(at: Offset, age: Float, force: Float, u: Float, sea: Color? = null) {
    if (age <= 0f) return
    repeat(3) { i -> ripple(at, age - i * 0.13f, 150f * u * force, u * 1.5f, Color.White, sea ?: Color(0xFF3E93D8)) }
    val p = age / 0.6f
    if (p < 1f) {
        // The crown: a sheet of water that rises in points and falls back.
        val half = (40f + 46f * p) * u * force
        val tall = 74f * u * force * sin(p.pow(0.7f) * PI).toFloat()
        val crown = Path().apply {
            moveTo(at.x - half * 0.72f, at.y + 5f * u)
            quadraticTo(at.x - half * 0.86f, at.y - tall * 0.1f, at.x - half, at.y - tall * 0.24f)
            // From one dip to the next over a rounded tongue of water, the middle ones the highest.
            for (i in 0 until TONGUES) {
                val x = (i + 0.5f) / TONGUES * 2f - 1f
                val high = tall * (0.95f + 0.75f * (1f - x * x)) * (if (i % 2 == 0) 1f else 0.76f)
                val dip = (i + 1f) / TONGUES * 2f - 1f
                quadraticTo(at.x + half * x * 1.35f, at.y - high, at.x + half * dip, at.y - tall * (0.24f + 0.16f * (1f - dip * dip)))
            }
            quadraticTo(at.x + half * 0.86f, at.y - tall * 0.1f, at.x + half * 0.72f, at.y + 5f * u)
            quadraticTo(at.x, at.y + 15f * u, at.x - half * 0.72f, at.y + 5f * u)
            close()
        }
        val fade = 1f - p * p
        drawPath(crown, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.95f * fade), (sea ?: Color(0xFFA6E2FB)).copy(alpha = 0.75f * fade)), at.y - tall, at.y))
    }
    drops(at, age, force, 26, u, Color.White)
}

/** Air that Voima leaves behind under water. [path] is where it was that many seconds ago. */
internal fun DrawScope.bubbles(u: Float, path: (Float) -> Offset?) = repeat(26) { i ->
    val seed = i * 0.6180339f % 1f
    val age = 0.05f + i * 0.034f
    val from = path(age) ?: return@repeat
    val left = 1f - age / 0.95f
    val at = from + Offset((seed - 0.5f) * 62f * u + 7f * u * sin(age * 14f + i), (30f - 95f * age) * u)
    val r = (2.5f + 6.5f * (i * 0.37f % 1f)) * u
    drawCircle(Color.White.copy(alpha = 0.35f * left), r, at)
    drawCircle(Color.White.copy(alpha = 0.95f * left), r, at, style = Stroke(1.4f * u))
}

private const val FLAT = 0.27f
private const val TONGUES = 7
