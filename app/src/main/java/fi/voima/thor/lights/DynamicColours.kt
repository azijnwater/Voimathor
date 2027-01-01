package fi.voima.thor.lights

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Screen's Dynamic: each stick shows the most striking thing on its half of the picture. Give it every picture that is read, in order.
 *
 * Colours are sorted by hue. For each half it knows how much of each hue there usually is, so a flame, a spell or a flash of
 * white is a hue that is suddenly there much more: an event, shown strong and for at least [HOLD_MS]. The rest of the time a
 * stick shows the strongest hue of its half, purer and dimmer than Auto, so an event stands out. How fast the sticks may
 * change is up to [Glow]; [leftRises] and [rightRises] say when one may flare up.
 *
 * A reading allocates nothing but the colours it returns.
 */
class DynamicColours {
    private val left = Half()
    private val right = Half()
    private var before = IntArray(0)

    /** For how long each point stood still, as an edge, while the picture around it moved: health bars, maps and buttons do. */
    private var overlay = IntArray(0)
    private var lastAt = 0L

    /** The part of the picture that changed since the last one: clearly, and at all. */
    private var changed = 0.0
    private var stirred = 0.0
    private var brightness = 0.0

    /** How many points of each hue have a strong colour, and how many of those changed clearly. */
    private val points = IntArray(BINS)
    private val changedPoints = IntArray(BINS)

    /** Whether the stick may take the colours of the last [next] at once: an event started there. */
    var leftRises = false
        private set
    var rightRises = false
        private set

    /** The picture when it last moved. Compared with this one, what moves slowly adds up until it counts. */
    private var stood = IntArray(0)

    /** Whether the picture of the last [next] moved, also when the sticks stay as they are. */
    var moves = false
        private set

    /** The last two times that a stick did. */
    private var rose = Long.MIN_VALUE / 2
    private var roseBefore = Long.MIN_VALUE / 2

    /** The sticks for [p], read at [atMs]. */
    fun next(p: ScreenPicture, atMs: Long): StickPair {
        val size = p.argb.size
        val first = before.size != size || atMs < lastAt || atMs - lastAt > FORGET_MS
        if (first) startOver(p.argb)
        val dt = if (first) 0 else min(500L, atMs - lastAt).toInt()
        lastAt = atMs
        moves = moved(p.argb)

        left.clear()
        right.clear()
        val seen = look(p, dt)
        // Another scene or a menu, not a light.
        val darker = changed > 0.6 && seen < brightness
        val was = brightness
        brightness = seen
        left.weigh(known = first || darker)
        right.weigh(known = first || darker)
        left.rest(atMs, right)
        right.rest(atMs, left)
        left.pick(right, changed, atMs, dt)
        right.pick(left, changed, atMs, dt)
        leftRises = left.flares && rises(left.hue, was, size, atMs)
        rightRises = right.flares && rises(right.hue, was, size, atMs)
        left.learn(dt)
        right.learn(dt)
        if (p.secure && left.dark && right.dark) return ScreenColours.PROTECTED
        return StickPair(left.led(), right.led())
    }

    /**
     * An event leaves most of the scene as it was; after a cut, a turn of the camera or a black screen the sticks fade as
     * always. Two rises a second, both sticks together, so a picture that flashes can't make them strobe.
     */
    private fun rises(hue: Int, brightnessBefore: Double, size: Int, atMs: Long): Boolean {
        var others = size
        var othersChanged = (changed * size).roundToInt()
        for (i in 0 until BINS) if (near(i, hue)) {
            others -= points[i]
            othersChanged -= changedPoints[i]
        }
        val stays = brightnessBefore >= 8 && others * 3 >= size * 2 && othersChanged * 4 < others
        if (!stays || atMs - roseBefore < 1_000) return false
        roseBefore = rose
        rose = atMs
        return true
    }

    private fun moved(argb: IntArray): Boolean {
        var points = 0
        for (i in argb.indices) if (difference(argb[i], stood[i]) >= SMALL_CHANGE && ++points > NOISE) {
            argb.copyInto(stood)
            return true
        }
        return false
    }

    private fun startOver(argb: IntArray) {
        before = argb.copyOf()
        stood = argb.copyOf()
        overlay = IntArray(argb.size)
        changed = 0.0
        stirred = 0.0
        brightness = 0.0
        left.startOver()
        right.startOver()
    }

    /** Sorts every point into the two halves; returns how bright the picture is. */
    private fun look(p: ScreenPicture, dt: Int): Double {
        val argb = p.argb
        val width = p.width
        val moving = stirred > 0.2
        points.fill(0)
        changedPoints.fill(0)
        var clearly = 0
        var atAll = 0
        var total = 0L
        for (i in argb.indices) {
            val c = argb[i]
            val r = c shr 16 and 0xff
            val g = c shr 8 and 0xff
            val b = c and 0xff
            val high = max(max(r, g), b)
            val chroma = high - min(min(r, g), b)
            val change = difference(c, before[i])
            before[i] = c
            total += high
            if (change >= CLEAR_CHANGE) clearly++
            if (change >= SMALL_CHANGE) {
                atAll++
                overlay[i] = max(0, overlay[i] - dt * 2)
            } else if (moving && i >= width && (edge(high, argb[i - width]) || i + width < argb.size && edge(high, argb[i + width]))) {
                overlay[i] = min(OVERLAY_MS * 2, overlay[i] + dt)
            }
            val counts = 1 - min(OVERLAY_MS, overlay[i]) * 0.99 / OVERLAY_MS

            val hue: Int
            val weight: Double
            val striking: Double
            if (chroma * 5 < high || chroma == 0) {
                hue = WHITE
                val over = max(0, high - 150)
                weight = over * over / 105.0
                striking = weight
            } else {
                hue = when (high) {
                    r -> ((g - b) * 2 + if (g < b) HUES * chroma else 0) / chroma % HUES
                    g -> ((b - r) * 2 + 4 * chroma) / chroma
                    else -> ((r - g) * 2 + 8 * chroma) / chroma
                }
                // Pure colours count for much more than pale ones.
                val over = max(0, chroma - 16)
                weight = over * over / 60.0
                striking = max(0, chroma - 70) * 1.3
            }
            // The middle counts for both sticks, the outer 30 % for its own only.
            val across = (i % width + 0.5) / width
            val moved = change >= CLEAR_CHANGE
            if (striking > 0) {
                points[hue]++
                if (moved) changedPoints[hue]++
            }
            left.add(r, g, b, high, chroma, hue, weight, striking, moved, counts, min(1.0, (0.70 - across) / 0.30))
            right.add(r, g, b, high, chroma, hue, weight, striking, moved, counts, min(1.0, (across - 0.30) / 0.30))
        }
        changed = clearly.toDouble() / argb.size
        stirred = atAll.toDouble() / argb.size
        return total.toDouble() / argb.size
    }

    private fun edge(high: Int, beside: Int) = abs(high - max(max(beside shr 16 and 0xff, beside shr 8 and 0xff), beside and 0xff)) >= 40

    private class Half {
        private val much = DoubleArray(BINS)
        private val weights = DoubleArray(BINS)
        private val reds = DoubleArray(BINS)
        private val greens = DoubleArray(BINS)
        private val blues = DoubleArray(BINS)

        /** How much there is of each hue, counting only strong colours; [moving] is the part of it that changed. */
        private val striking = DoubleArray(BINS)
        private val moving = DoubleArray(BINS)
        private val usual = DoubleArray(BINS)
        private val gain = DoubleArray(BINS)
        private var area = 0.0
        private var red = 0.0
        private var green = 0.0
        private var blue = 0.0
        private var weight = 0.0
        private var light = 0.0
        private var lit = 0.0

        /** What shows without an event: its hue, its colour with the largest channel 1, how strong that is, how bright. */
        private var calmHue = NONE
        private var calmSince = 0L
        private var calmRed = 0.0
        private var calmGreen = 0.0
        private var calmBlue = 0.0
        private var strong = 0.0
        private var value = 0.0

        /** The event: its hue, when it started, when it was last there, its colour, and how much of it shows. */
        var hue = NONE
            private set
        private var since = 0L
        private var seenAt = 0L
        private var eventRed = 0.0
        private var eventGreen = 0.0
        private var eventBlue = 0.0
        private var level = 0.0
        private var mean = 0.0

        /** An event started with this picture, nearly all of it new. */
        var flares = false
            private set

        /** What [deepen] made. */
        private var pureRed = 0.0
        private var pureGreen = 0.0
        private var pureBlue = 0.0

        private var r = 0
        private var g = 0
        private var b = 0
        private var shown = Rgb.OFF
        private var shownFor = NONE

        val dark: Boolean get() = max(max(r, g), b) < ScreenColours.DARK

        fun startOver() {
            calmHue = NONE
            hue = NONE
            level = 0.0
            usual.fill(0.0)
        }

        fun clear() {
            much.fill(0.0)
            weights.fill(0.0)
            reds.fill(0.0)
            greens.fill(0.0)
            blues.fill(0.0)
            striking.fill(0.0)
            moving.fill(0.0)
            area = 0.0
            red = 0.0
            green = 0.0
            blue = 0.0
            weight = 0.0
            light = 0.0
            lit = 0.0
        }

        fun add(
            r: Int, g: Int, b: Int, high: Int, chroma: Int, hue: Int, weight: Double, striking: Double, moved: Boolean, counts: Double, share: Double,
        ) {
            if (share <= 0) return
            area += share
            if (high >= 8) {
                val w = (0.1 + chroma.toDouble() / high) * high * share * counts
                red += r * w
                green += g * w
                blue += b * w
                this.weight += w
                light += high * share
                lit += share
            }
            val w = weight * share * counts
            much[hue] += share * counts
            weights[hue] += w
            reds[hue] += r * w
            greens[hue] += g * w
            blues[hue] += b * w
            val s = striking * share * counts
            this.striking[hue] += s
            if (moved) moving[hue] += s
        }

        /** [known]: what is there now is nothing new. */
        fun weigh(known: Boolean) {
            for (i in 0 until BINS) {
                striking[i] /= area
                moving[i] /= area
                if (known && striking[i] > usual[i]) usual[i] = striking[i]
            }
            for (i in 0 until BINS) gain[i] = max(0.0, around(striking, i) - around(usual, i))
        }

        /**
         * The strongest colour of this half, as pure as its purest parts. A small spot only tints the average, and a grey picture
         * stays grey.
         */
        fun rest(atMs: Long, other: Half) {
            val strongest = strongestHue(atMs, other)
            strong = 0.0
            value = 0.0
            if (weight <= 0) return
            val high = max(max(red, green), blue)
            calmRed = red / high
            calmGreen = green / high
            calmBlue = blue / high
            var bright = light / lit
            if (strongest != NONE && strongest != WHITE) {
                // Measured against the light there is: a fire lights a dark room.
                strong = min(1.0, sqrt(around(weights, strongest) / area / 25 / min(1.0, max(0.2, bright / 128)))) *
                    min(1.0, around(much, strongest) / area * 4)
                val hr = around(reds, strongest, PURE)
                val hg = around(greens, strongest, PURE)
                val hb = around(blues, strongest, PURE)
                deepen(hr, hg, hb)
                val mix = min(1.0, strong * 1.6)
                calmRed += (pureRed - calmRed) * mix
                calmGreen += (pureGreen - calmGreen) * mix
                calmBlue += (pureBlue - calmBlue) * mix
                bright += (max(max(hr, hg), hb) / around(weights, strongest, PURE) - bright) * 0.5 * strong
            }
            value = min(255.0, bright * 1.3) * min(1.0, lit * 5 / area) * (0.4 + 0.4 * strong)
        }

        fun pick(other: Half, changed: Double, atMs: Long, dt: Int) {
            var restRed = 0.0
            var restGreen = 0.0
            var restBlue = 0.0
            if (value > 0) {
                restRed = calmRed
                restGreen = calmGreen
                restBlue = calmBlue
                var v = value
                if (other.value > 0 && near(calmHue, other.calmHue)) {
                    // Two sides of one sunset: what sets them apart shows more.
                    val more = min(strong, other.strong)
                    restRed = apart(restRed, other.calmRed, more)
                    restGreen = apart(restGreen, other.calmGreen, more)
                    restBlue = apart(restBlue, other.calmBlue, more)
                    v *= min(1.25, max(0.7, sqrt(value / other.value)))
                }
                v = min(v, 200.0) / max(max(restRed, restGreen), restBlue)
                restRed *= v
                restGreen *= v
                restBlue *= v
            }
            follow(other, changed, atMs, dt)
            r = (restRed + (eventRed - restRed) * level).roundToInt().coerceIn(0, 255)
            g = (restGreen + (eventGreen - restGreen) * level).roundToInt().coerceIn(0, 255)
            b = (restBlue + (eventBlue - restBlue) * level).roundToInt().coerceIn(0, 255)
        }

        private fun apart(own: Double, other: Double, more: Double) =
            min(1.0, max(0.0, own + min(0.1, max(-0.1, (own - other) * more))))

        /** The largest channel becomes 1 and the colour a bit purer. A pastel stays one, and what is pure already keeps its hue. */
        private fun deepen(r: Double, g: Double, b: Double) {
            val top = max(max(r, g), b)
            val saturation = 1 - min(min(r, g), b) / top
            val more = 1 + 0.5 * min(1.0, max(0.0, saturation - 0.25) * 2) * min(1.0, max(0.0, 0.9 - saturation) * 4)
            pureRed = max(0.0, 1 - (1 - r / top) * more)
            pureGreen = max(0.0, 1 - (1 - g / top) * more)
            pureBlue = max(0.0, 1 - (1 - b / top) * more)
        }

        /**
         * What this half has more of than the other counts for more. The hue that shows has the edge, or two that are as strong
         * would take turns.
         */
        private fun strongestHue(atMs: Long, other: Half): Int {
            var best = NONE
            var most = 0.0
            for (i in 0 until BINS) {
                val own = around(weights, i)
                if (own <= 0) continue
                val part = own / (own + around(other.weights, i))
                var v = own * (if (i == WHITE) 0.15 else 1.0) * part * part
                if (i == calmHue) v *= if (atMs - calmSince < 1000) 3.0 else 1.4
                if (v > most) {
                    most = v
                    best = i
                }
            }
            if (best != calmHue) {
                calmHue = best
                calmSince = atMs
            }
            return best
        }

        /** Starts, keeps or ends the event. The more of the picture [changed], as when the camera turns, the more a hue has to gain. */
        private fun follow(other: Half, changed: Double, atMs: Long, dt: Int) {
            var up = NONE
            var strength = 0.0
            for (i in 0 until BINS) {
                val over = gain[i] - 0.4 * other.gain[i] - if (i == WHITE) 1.0 + 8 * changed else 1.0 + 4 * changed
                if (over > 0 && over / (over + 3) > strength) {
                    strength = over / (over + 3)
                    up = i
                }
            }
            flares = false
            val same = up != NONE && near(up, hue)
            // A camera that turns brings a hue into view bit by bit, an event is new at once.
            val fresh = if (up == NONE) 0.0 else around(moving, up) / around(striking, up)
            val starts = fresh >= (if (up == WHITE) 0.6 else 0.3) && (same || level < 0.2 || atMs - since >= 700 && atMs - seenAt >= 250)
            if (strength > 0.12 && (same && level >= 0.5 || starts)) {
                val much = around(striking, up)
                if (!same || level < 0.5) {
                    since = atMs
                    mean = much
                    flares = fresh >= 0.7
                }
                // A flame gets larger and smaller all the time, and the stick with it.
                val burn = max(0.7, min(1.0, 1 + 2.5 * (much / mean - 1)))
                mean += (much - mean) * dt / (400.0 + dt)
                hue = up
                seenAt = atMs
                val hr = around(reds, up)
                val hg = around(greens, up)
                val hb = around(blues, up)
                val top = max(max(hr, hg), hb)
                val value = 255 * min(1.0, 0.65 + 0.5 * strength) * (0.4 + 0.6 * top / around(weights, up) / 255) * burn
                deepen(hr, hg, hb)
                eventRed = pureRed * value
                eventGreen = pureGreen * value
                eventBlue = pureBlue * value
                level = max(level, min(1.0, 0.6 + strength * 1.5))
            }
            if (atMs - since >= HOLD_MS && atMs - seenAt >= 250) level -= level * dt / (450.0 + dt)
        }

        /** What stays becomes usual after some seconds, later while it moves. White only flashes. */
        fun learn(dt: Int) {
            for (i in 0 until BINS) {
                val alive = if (striking[i] > 0) moving[i] / striking[i] else 0.0
                val time = when {
                    i == WHITE -> 200.0
                    striking[i] > usual[i] -> 2500 + 5000 * alive
                    else -> 8000.0
                }
                usual[i] += (striking[i] - usual[i]) * dt / (time + dt)
            }
        }

        fun led(): Rgb {
            val rgb = r shl 16 or (g shl 8) or b
            if (rgb != shownFor) {
                shownFor = rgb
                shown = ScreenColours.forLed(Rgb(r, g, b))
            }
            return shown
        }

        /** [i] with the hues beside it: fire is red, orange and yellow. */
        private fun around(a: DoubleArray, i: Int, beside: Double = 0.6) =
            if (i == WHITE) a[WHITE] else a[i] + beside * (a[(i + HUES - 1) % HUES] + a[(i + 1) % HUES])
    }

    private companion object {
        /** Twelve hues of 30 degrees, and everything without a colour. */
        const val HUES = 12
        const val WHITE = HUES
        const val BINS = HUES + 1
        const val NONE = -1

        /** An event shows at least this long: a flash that is over at once needs it to be seen. */
        const val HOLD_MS = 800L

        /** After this long without a picture the next one is the first. Readings of a still picture are 0.5 s apart. */
        const val FORGET_MS = 2_000L
        const val OVERLAY_MS = 2_000
        const val CLEAR_CHANGE = 24
        const val SMALL_CHANGE = 10

        /** So many changed points are no movement: two that flicker, where they are now and where they were. */
        const val NOISE = 4

        /** How much of the hues beside it goes into a calm colour: little, or it turns muddy. */
        const val PURE = 0.2

        /** Of the channel that differs most. */
        fun difference(a: Int, b: Int): Int =
            max(max(abs((a shr 16 and 0xff) - (b shr 16 and 0xff)), abs((a shr 8 and 0xff) - (b shr 8 and 0xff))), abs((a and 0xff) - (b and 0xff)))

        fun near(a: Int, b: Int): Boolean =
            a == b || a != NONE && b != NONE && a != WHITE && b != WHITE && abs(a - b).let { it == 1 || it == HUES - 1 }
    }
}
