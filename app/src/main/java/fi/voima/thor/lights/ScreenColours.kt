package fi.voima.thor.lights

import android.hardware.HardwareBuffer
import android.os.IBinder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A small picture of a screen: [argb] in rows of [width]. [secure]: something on it may not be captured, and is black here. */
class ScreenPicture(val argb: IntArray, val width: Int, val secure: Boolean)

/** Reads a small picture of the top screen, or of the bottom one while that is the only one in use. Null when it can't. */
fun interface ScreenReader {
    fun read(bottom: Boolean): ScreenPicture?
}

/** The two colours Screen draws, each on its way from the one before. [atMs] is on the frame's clock, as in [Heat]. */
data class Glow(val from: StickPair, val to: StickPair, val atMs: Long) {
    /** Adaptive fade length: snappy for small shifts, capped to at most [MAX_PER_100MS] per 0.1 s so flashes never strobe. */
    val fadeMs: Long = max(MIN_FADE_MS, (delta(from, to) * 100L + MAX_PER_100MS - 1) / MAX_PER_100MS)

    fun at(elapsedMs: Long): StickPair {
        val f = ((elapsedMs - atMs).toDouble() / fadeMs).coerceIn(0.0, 1.0)
        return StickPair(Rgb.blend(from.left, to.left, f), Rgb.blend(from.right, to.right, f))
    }

    fun moving(elapsedMs: Long): Boolean = from != to && elapsedMs - atMs < fadeMs

    /**
     * The next reading. It starts from what shows now, and its fade length keeps every channel within [MAX_PER_100MS]
     * per 0.1 s, so a picture that flashes never strobes while normal scene changes keep up smoothly.
     */
    fun next(read: StickPair, atMs: Long): Glow = if (delta(read, to) < SAME) this else Glow(at(atMs), read, atMs)

    companion object {
        const val MIN_FADE_MS = 350L
        const val MAX_PER_100MS = 30
        private const val SAME = 3

        private fun delta(a: StickPair, b: StickPair): Int {
            val l = max(max(kotlin.math.abs(a.left.r - b.left.r), kotlin.math.abs(a.left.g - b.left.g)), kotlin.math.abs(a.left.b - b.left.b))
            val r = max(max(kotlin.math.abs(a.right.r - b.right.r), kotlin.math.abs(a.right.g - b.right.g)), kotlin.math.abs(a.right.b - b.right.b))
            return max(l, r)
        }
    }
}

/** From a picture to the colour of each stick. */
object ScreenColours {
    /** What the sticks show for a protected video: a soft warm light, instead of going dark as if they were broken. */
    val PROTECTED = StickPair.both(Rgb(70, 48, 24))
    private const val DARK = 24
    private const val SPOT_RX = 3
    private const val SPOT_RY = 2
    private const val SATURATION = 1.5

    /** Auto: left stick from the left side, right from the right. Custom: each stick from its spot on the picture. */
    fun of(
        p: ScreenPicture,
        custom: Boolean = false,
        left: ScreenSpot = ScreenSpot.LEFT,
        right: ScreenSpot = ScreenSpot.RIGHT,
    ): StickPair {
        val raw = sampleOf(p, custom, left, right)
        fun dark(c: Rgb) = max(max(c.r, c.g), c.b) < DARK
        return if (p.secure && dark(raw.left) && dark(raw.right)) PROTECTED else forLed(raw)
    }

    /** Sampled sRGB pair before LED shaping, for on-screen UI indicators that already render in sRGB. */
    fun sampleOf(
        p: ScreenPicture,
        custom: Boolean = false,
        left: ScreenSpot = ScreenSpot.LEFT,
        right: ScreenSpot = ScreenSpot.RIGHT,
    ): StickPair {
        val rows = p.argb.size / p.width
        return if (custom) {
            StickPair(spot(p, rows, left), spot(p, rows, right))
        } else {
            val part = (p.width * 45 / 100).coerceAtLeast(1)
            StickPair(average(p, 0 until part, 0 until rows), average(p, p.width - part until p.width, 0 until rows))
        }
    }

    /**
     * Shapes an sRGB colour for the Thor's linear-PWM stick LEDs: pushes away from grey and squares the relative
     * channel ratios (gamma 2.0) so secondary channels don't wash colours into pastel, while keeping neutral
     * whites/greys neutral and preserving overall brightness.
     */
    fun forLed(c: Rgb): Rgb {
        val high = max(max(c.r, c.g), c.b)
        if (high == 0) return c
        fun channel(v: Int): Int {
            val stretched = ((high - (high - v) * SATURATION) / high).coerceIn(0.0, 1.0)
            return (stretched * stretched * high).roundToInt().coerceIn(0, 255)
        }
        return Rgb(channel(c.r), channel(c.g), channel(c.b))
    }

    fun forLed(pair: StickPair): StickPair = StickPair(forLed(pair.left), forLed(pair.right))

    private fun spot(p: ScreenPicture, rows: Int, spot: ScreenSpot): Rgb {
        val cx = (spot.x * (p.width - 1) / 100.0).roundToInt().coerceIn(0, p.width - 1)
        val cy = (spot.y * (rows - 1) / 100.0).roundToInt().coerceIn(0, rows - 1)
        val cols = (cx - SPOT_RX).coerceAtLeast(0)..(cx + SPOT_RX).coerceAtMost(p.width - 1)
        val ys = (cy - SPOT_RY).coerceAtLeast(0)..(cy + SPOT_RY).coerceAtMost(rows - 1)
        return average(p, cols, ys)
    }

    /**
     * Colours count for more than greys, or most pictures would average to mud. How bright it is comes from the whole part but its
     * black bars, so a night scene stays dim and a film doesn't get dimmer for being wide.
     */
    private fun average(p: ScreenPicture, columns: IntRange, rowRange: IntRange): Rgb {
        var r = 0.0
        var g = 0.0
        var b = 0.0
        var weight = 0.0
        var light = 0.0
        var lit = 0
        for (y in rowRange) for (x in columns) {
            val c = p.argb[y * p.width + x]
            val cr = c shr 16 and 0xff
            val cg = c shr 8 and 0xff
            val cb = c and 0xff
            val high = max(max(cr, cg), cb)
            if (high < 8) continue
            val w = (0.1 + (high - min(min(cr, cg), cb)).toDouble() / high) * high
            r += cr * w
            g += cg * w
            b += cb * w
            weight += w
            light += high
            lit++
        }
        if (lit == 0) return Rgb(0, 0, 0)
        r /= weight
        g /= weight
        b /= weight
        // A few lit points in the dark don't light the room.
        val area = rowRange.count() * columns.count()
        val covered = min(1.0, lit * 5.0 / area.coerceAtLeast(1))
        val value = min(255.0, light / lit * 1.3) * covered
        val high = max(max(r, g), b)
        fun channel(c: Double) = (c / high * value).roundToInt().coerceIn(0, 255)
        return Rgb(channel(r), channel(g), channel(b))
    }

    /** Downscales [bitmap] into a 48x27 [ScreenPicture] for live spot colour sampling; nothing is stored. */
    fun pictureFrom(bitmap: android.graphics.Bitmap): ScreenPicture? = runCatching {
        val soft = if (bitmap.config == android.graphics.Bitmap.Config.HARDWARE) {
            bitmap.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
        } else {
            bitmap
        } ?: return null
        val small = android.graphics.Bitmap.createScaledBitmap(soft, 48, 27, true)
        if (soft !== bitmap) soft.recycle()
        val pixels = IntArray(48 * 27)
        small.getPixels(pixels, 0, 48, 0, 0, 48, 27)
        if (small !== bitmap) small.recycle()
        ScreenPicture(pixels, 48, secure = false)
    }.getOrNull()
}

/**
 * [ScreenReader] for a root process. SurfaceFlinger draws the screen once more at [WIDTH] x [HEIGHT], which costs the GPU next to nothing in
 * pixels, and gives a buffer that the native part copies out. Nothing of it is kept.
 */
class SurfaceFlingerReader : ScreenReader {
    private val control = Class.forName("android.view.SurfaceControl")
    private val argsType = Class.forName("android.view.SurfaceControl\$DisplayCaptureArgs")
    private val builderType = Class.forName("android.view.SurfaceControl\$DisplayCaptureArgs\$Builder")
    private val capture = control.getMethod("captureDisplay", argsType)
    private val args = HashMap<Boolean, Any>()

    override fun read(bottom: Boolean): ScreenPicture? {
        val shot = capture.invoke(null, args.getOrPut(bottom) { argsFor(bottom) }) ?: return null
        val buffer = shot.javaClass.getMethod("getHardwareBuffer").invoke(shot) as? HardwareBuffer ?: return null
        return buffer.use {
            val pixels = IntArray(it.width * it.height)
            if (!copy(it, pixels)) return null
            ScreenPicture(pixels, it.width, shot.javaClass.getMethod("containsSecureLayers").invoke(shot) as Boolean)
        }
    }

    private fun argsFor(bottom: Boolean): Any {
        val ids = control.getMethod("getPhysicalDisplayIds").invoke(null) as LongArray
        val id = ids.getOrElse(if (bottom) 1 else 0) { ids.first() }
        val token = control.getMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType).invoke(null, id) as IBinder
        val builder = builderType.getConstructor(IBinder::class.java).newInstance(token)
        builderType.getMethod("setSize", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).invoke(builder, WIDTH, HEIGHT)
        return builderType.getMethod("build").invoke(builder)!!
    }

    private external fun copy(buffer: HardwareBuffer, argb: IntArray): Boolean

    private companion object {
        const val WIDTH = 48
        const val HEIGHT = 27
    }
}
