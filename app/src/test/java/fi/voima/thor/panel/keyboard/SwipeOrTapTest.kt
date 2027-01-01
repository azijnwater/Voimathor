package fi.voima.thor.panel.keyboard

import java.io.File
import java.text.Normalizer
import java.util.Random
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Whether swiping gets in the way of tapping: the same strokes have to type the same with it on as with it off. How far thumbs
 * slip and how fast they go is a guess. The curve, pace and tremor of the recorded ones are a real thumb's, from swipes over the
 * top screen, turned and scaled to go from key to key: nobody has recorded typing on a Thor.
 */
class SwipeOrTapTest {
    private class Touch(val at: Float, val id: Int, val what: Char, val x: Float = 0f, val y: Float = 0f)
    private class Stroke(val t: List<Float>, val x: List<Float>, val y: List<Float>)

    private val layout = KeyboardLayouts.type(TypePage.LETTERS, FieldKind.TEXT, suggest = true)
    private val letters = layout.keys.filter { it.isLetter }
    private val list = File("src/main/assets/words/en.txt").readLines()

    /** Real strokes of a thumb, each from (0, 0). */
    private val recorded = File("src/test/resources/recents/strokes.txt").readLines().filter { it.isNotBlank() }.map { line ->
        val points = line.substringAfterLast('|').split(';').map { p -> p.split(',').map(String::toFloat) }
        Stroke(points.map { it[0] }, points.map { it[1] - points[0][1] }, points.map { it[2] - points[0][2] })
    }

    /** The ones that end where they went, so they can be turned towards another key. */
    private val moves = recorded.filter { s ->
        val path = (1 until s.x.size).sumOf { hypot(s.x[it] - s.x[it - 1], s.y[it] - s.y[it - 1]).toDouble() }
        hypot(s.x.last(), s.y.last()) > 0.8 * path
    }

    /** What a thumb that rests does, step by step, from the still ends of the recorded holds. */
    private val tremor = recorded.filter { it.t.last() > 800 }.flatMap { s ->
        (s.x.size * 2 / 3 until s.x.size).map { s.x[it] - s.x[it - 1] to s.y[it] - s.y[it - 1] }
    }

    private fun type(touches: List<Touch>, swipeable: Boolean, onSwipe: (SwipePath) -> Unit = {}): String {
        val text = StringBuilder()
        var now = 0f
        val due = ArrayList<Pair<Float, () -> Unit>>()
        val typist = Typist(object : TypingSink {
            override fun commit(text1: String) { text.append(text1) }
            override fun deleteBefore(count: Int) = text.setLength(text.length - count)
            override fun backspace(count: Int) = text.setLength(text.length - count)
            override fun enter(action: EnterAction) = Unit
            override fun key(scan: Int, down: Boolean) = Unit
        })
        typist.start(TextFieldInfo(FieldKind.TEXT, suggest = true), "")
        val keys = KeyTouches(typist, object : KeyActions {
            override fun mode(mode: KeyboardMode) = Unit
            override fun close() = Unit
            override fun key(scan: Int, down: Boolean) = Unit
            override fun button(button: Int, down: Boolean) = Unit
            override fun cursor(step: Int) = Unit
            override fun swiped(path: SwipePath) { text.append('~'); onSwipe(path) }
        }, object : KeyTimer {
            override fun after(ms: Long, block: () -> Unit): KeyTimer.Cancel {
                val e = now + ms to block
                due += e
                return KeyTimer.Cancel { due -= e }
            }
        })
        keys.swipeable = swipeable
        for (e in touches.sortedBy { it.at }) {
            while (true) {
                val next = due.filter { it.first <= e.at }.minByOrNull { it.first } ?: break
                due -= next
                now = next.first
                next.second()
            }
            now = e.at
            when (e.what) {
                'd' -> layout.keyAt(e.x, e.y)?.let { keys.down(e.id, it, e.x, now.toLong(), e.y) { layout.keyAt(e.x, e.y) } }
                'm' -> keys.move(e.id, e.x, e.y, layout)
                else -> keys.up(e.id, now.toLong())
            }
        }
        return text.toString()
    }

    /** A finger that is down from [from] for [ms] and goes where [at] says, read every [every] ms. */
    private fun finger(id: Int, from: Float, ms: Float, every: Float, at: (Float) -> Pair<Float, Float>): List<Touch> {
        val out = ArrayList<Touch>()
        var t = 0f
        while (t < ms) {
            val (x, y) = at(t)
            out += Touch(from + t, id, if (t == 0f) 'd' else 'm', x, y)
            t += every
        }
        val (x, y) = at(ms)
        out += Touch(from + ms - 0.01f, id, 'm', x, y)
        out += Touch(from + ms, id, 'u')
        return out
    }

    private fun Random.gauss(sd: Float) = nextGaussian().toFloat() * sd
    private fun Random.within(from: Float, to: Float) = from + nextFloat() * (to - from)

    /** How often each of [cases] types something else with swiping on. */
    private fun differences(cases: List<List<Touch>>): List<String> =
        cases.mapNotNull { c -> (type(c, false) to type(c, true)).takeIf { it.first != it.second }?.let { "${it.first}>${it.second}" } }

    @Test fun fastTapsOfTwoThumbsThatDriftTypeTheSame() {
        val random = Random(21)
        val cases = List(400) {
            var t = 0f
            val out = ArrayList<Touch>()
            val line = List(8) { list[random.nextInt(1500)] }.joinToString("").lowercase().filter { it in 'a'..'z' }
            // Often the next one lands first, but a thumb has to lift before it lands again.
            val steps = line.map { random.within(55f, 130f) }
            line.forEachIndexed { i, c ->
                val k = letters.first { it.label[0] == c }
                val x = k.centerX + random.gauss(27f)
                val y = k.centerY + 20f + random.gauss(27f)
                // Most taps slip by a mm or two, one in ten by up to a key.
                val slip = if (random.nextInt(10) == 0) random.within(40f, 122f) else random.within(0f, 40f)
                val way = random.within(0f, 6.283f)
                val ms = minOf(random.within(45f, 150f), steps[i] + (steps.getOrNull(i + 1) ?: 0f) - 5f)
                out += finger(i % 2, t, ms, 1000f / 60) { at -> x + slip * cos(way) * at / ms + random.gauss(1.5f) to y + slip * sin(way) * at / ms + random.gauss(1.5f) }
                t += steps[i]
            }
            out
        }
        assertEquals(emptyList<String>(), differences(cases))
    }

    @Test fun tapsWithTheTremorAndTheStartOfARealThumbTypeTheSame() {
        val random = Random(22)
        val cases = List(3_000) {
            val k = letters[random.nextInt(letters.size)]
            val x = random.within(k.x, k.right)
            val y = random.within(k.y, k.bottom)
            val ms = random.within(40f, 300f)
            val stroke = recorded[random.nextInt(recorded.size)]
            var tx = 0f
            var ty = 0f
            // The first part of a real swipe is the worst a hurried tap can slip: here at most one key.
            val slip = random.within(0f, 122f) / stroke.x.indices.maxOf { hypot(stroke.x[it], stroke.y[it]) }
            val end = stroke.t.last()
            finger(0, 0f, ms, 1000f / 60) { at ->
                val i = stroke.t.indexOfLast { it <= at / ms * end }.coerceAtLeast(0)
                tremor[random.nextInt(tremor.size)].let { tx += it.first; ty += it.second }
                x + stroke.x[i] * slip + tx to y + stroke.y[i] * slip + ty
            }
        }
        assertEquals(emptyList<String>(), differences(cases))
    }

    private fun beside(a: Key, b: Key) = a != b && kotlin.math.abs(a.centerX - b.centerX) < 1.2f * a.w && kotlin.math.abs(a.centerY - b.centerY) < 1.2f * a.h

    /** From somewhere on one key to somewhere on a key beside it, along a real thumb's curve, after resting for a moment. */
    private fun corrections(random: Random, times: Int, halfKey: Boolean): List<List<Touch>> = letters.flatMap { a ->
        letters.filter { beside(a, it) }.flatMap { b ->
            List(times) {
                val fromX = random.within(a.x + 8f, a.right - 8f)
                val fromY = random.within(a.y + 8f, a.bottom - 8f)
                var toX = random.within(b.x + 8f, b.right - 8f)
                var toY = random.within(b.y + 8f, b.bottom - 8f)
                // Half a key: only just far enough over the edge to count.
                if (halfKey) {
                    toX = fromX.coerceIn(b.x + 30f, b.right - 30f)
                    toY = fromY.coerceIn(b.y + 30f, b.bottom - 30f)
                }
                val stroke = moves[random.nextInt(moves.size)]
                val endX = stroke.x.last()
                val endY = stroke.y.last()
                val d2 = endX * endX + endY * endY
                val re = ((toX - fromX) * endX + (toY - fromY) * endY) / d2
                val im = ((toY - fromY) * endX - (toX - fromX) * endY) / d2
                val rest = random.within(0f, 280f)
                val move = random.within(60f, 260f)
                finger(0, 0f, rest + move + random.within(10f, 200f), if (random.nextBoolean()) 1000f / 60 else 1000f / 120) { at ->
                    val i = stroke.t.indexOfLast { it <= ((at - rest) / move).coerceIn(0f, 1f) * stroke.t.last() }.coerceAtLeast(0)
                    val sx = stroke.x[i]
                    val sy = stroke.y[i]
                    fromX + sx * re - sy * im + random.gauss(1.5f) to fromY + sx * im + sy * re + random.gauss(1.5f)
                }
            }
        }
    }

    @Test fun slidingToTheKeyBesideTypesTheSame() {
        val cases = corrections(Random(23), 40, halfKey = false)
        val other = differences(cases)
        assertTrue("${other.size} of ${cases.size}: ${other.take(40)}", other.isEmpty())
    }

    @Test fun slidingHalfAKeyTypesTheSame() {
        val cases = corrections(Random(24), 40, halfKey = true)
        val other = differences(cases)
        assertTrue("${other.size} of ${cases.size}: ${other.take(40)}", other.isEmpty())
    }

    @Test fun aSwipeWithAnotherFingerDownIsTyping() {
        val a = letters.first { it.label == "a" }
        val p = letters.first { it.label == "p" }
        val resting = finger(0, 0f, 500f, 20f) { a.centerX to a.centerY }
        val slipping = finger(1, 100f, 200f, 20f) { p.centerX - 500f * it / 200f to p.centerY }
        assertEquals("ay", type(resting + slipping, true).filter { it != '1' })
    }

    /** From the finger to the word: also counts the words that go to neighbours only, which stay a tap that was corrected. */
    @Test fun aWordDrawnOverTheKeysIsFound() {
        val matcher = SwipeMatcher(list, layout.keys)
        fun plain(word: String) = Normalizer.normalize(word.lowercase(), Normalizer.Form.NFD)
        val common = list.filter { SwipeHand.keysOf(plain(it), letters).size > 1 }.take(1000)
        val out = StringBuilder()
        var normal = 0.0
        for (hand in listOf(SwipeHand.NEAT, SwipeHand.NORMAL, SwipeHand.SLOPPY)) {
            val random = Random(15)
            var first = 0
            var three = 0
            val taps = LinkedHashSet<String>()
            for (word in common) {
                val path = hand.draw(plain(word), letters, random)
                var found = emptyList<String>()
                var swiped = false
                type(finger(0, 0f, (path.x.size - 1) * 1000f / 60, 1000f / 60) { at -> (at * 60 / 1000 + 0.5f).toInt().let { path.x[it] to path.y[it] } }, true) {
                    swiped = true
                    found = matcher.match(it.x, it.y, it.size, limit = 3)
                }
                if (!swiped) taps += word
                if (found.firstOrNull() == word) first++
                if (word in found) three++
            }
            out.append("${hand.name} first ${first / 10.0} three ${three / 10.0} taps ${taps.size}: ${taps.take(18).joinToString(" ")}; ")
            if (hand === SwipeHand.NORMAL) normal = first / 10.0
        }
        assertTrue(out.toString(), normal >= 88)
    }
}
