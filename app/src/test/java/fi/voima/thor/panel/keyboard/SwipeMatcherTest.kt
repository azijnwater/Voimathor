package fi.voima.thor.panel.keyboard

import java.io.File
import java.text.Normalizer
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeMatcherTest {
    private val keys = KeyboardLayouts.type(TypePage.LETTERS, FieldKind.TEXT, suggest = true).keys
    private val list = File("src/main/assets/words/en.txt").readLines()
    private val common = list.filter { SwipeHand.keysOf(plain(it), keys).size > 1 }.take(1500)

    private fun plain(word: String) = Normalizer.normalize(word.lowercase(), Normalizer.Form.NFD)

    private class Count(val first: Double, val three: Double, val misses: List<String>)

    private fun count(matcher: SwipeMatcher, words: List<String>, hand: SwipeHand, seed: Long, times: Int): Count {
        val random = Random(seed)
        var first = 0
        var three = 0
        val misses = ArrayList<String>()
        for (word in words) repeat(times) {
            val path = hand.draw(plain(word), keys, random)
            val found = matcher.match(path.x, path.y, limit = 3)
            if (found.firstOrNull() == word) first++ else misses += "$word>${found.firstOrNull()}"
            if (word in found) three++
        }
        val all = words.size * times / 100.0
        return Count(first / all, three / all, misses)
    }

    private fun check(hand: SwipeHand, first: Int, three: Int) {
        val c = count(full, common, hand, seed = 2, times = 2)
        assertTrue("${hand.name}: first %.1f, top three %.1f, ".format(c.first, c.three) + c.misses.take(20), c.first >= first && c.three >= three)
    }

    private val full by lazy { SwipeMatcher(list, keys) }

    @Test fun aNeatHandGetsItsWord() = check(SwipeHand.NEAT, first = 97, three = 99)
    @Test fun aNormalHandGetsItsWord() = check(SwipeHand.NORMAL, first = 93, three = 99)
    @Test fun aVerySloppyHandMostlyFindsItsWordInTheThree() = check(SwipeHand.SLOPPY, first = 75, three = 91)

    @Test fun wordsOnTheSamePathComeByHowCommonTheyAre() {
        val matcher = SwipeMatcher(listOf("to", "were", "too", "we're", "tot"), keys)
        for ((word, all) in listOf("too" to listOf("to", "too"), "were" to listOf("were", "we're"))) {
            val path = SwipeHand.NEAT.draw(word, keys, Random(1))
            assertEquals(all, matcher.match(path.x, path.y, limit = 2))
        }
    }

    @Test fun anAccentGoesByTheLetterUnderIt() {
        val path = SwipeHand.NEAT.draw("cafe", keys, Random(1))
        assertEquals("café", SwipeMatcher(listOf("care", "café"), keys).match(path.x, path.y).first())
    }

    @Test fun aTapIsNoWord() {
        val t = keys.first { it.label == "t" }
        val x = floatArrayOf(t.centerX, t.centerX + 20, t.centerX + 26)
        val y = FloatArray(3) { t.y + t.h / 2 }
        assertEquals(emptyList<String>(), full.match(x, y))
        assertEquals(emptyList<String>(), full.match(x, y, n = 1))
    }

    @Test fun theKeysCanHaveAnySizeAndPlace() {
        val moved = keys.map { it.copy(x = 300 + it.x / 2, y = 40 + it.y / 2, w = it.w / 2, h = it.h / 2) }
        val path = SwipeHand.NEAT.draw("keyboard", keys, Random(1))
        val x = FloatArray(path.x.size) { 300 + path.x[it] / 2 }
        val y = FloatArray(path.y.size) { 40 + path.y[it] / 2 }
        assertEquals("keyboard", SwipeMatcher(list, moved).match(x, y).first())
        assertTrue(full.match(path.x, path.y) == SwipeMatcher(list, moved).match(x, y))
    }
}
