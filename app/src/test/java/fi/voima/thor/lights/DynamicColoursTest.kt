package fi.voima.thor.lights

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Screen's Dynamic: what wins in small made-up scenes, read eight times a second as the player does. */
class DynamicColoursTest {
    private val dynamic = DynamicColours()
    private var ms = 0L

    private fun scene(at: (x: Int, y: Int) -> Int) = ScreenPicture(IntArray(W * H) { at(it % W, it / W) }, W, false)

    private fun read(at: (x: Int, y: Int) -> Int): StickPair = dynamic.next(scene(at), ms).also { ms += 125 }

    /** A grey wall that drifts by as the camera turns; [turn] is how far. */
    private fun wall(x: Int, y: Int, turn: Int = 0): Int = (70 + ((x + turn) * 31 + y * 17) % 50).let { grey(it) }

    private fun grey(v: Int) = 0xff000000.toInt() or (v shl 16) or (v shl 8) or v
    private fun flame(x: Int, y: Int, cx: Int) = abs(x - cx) <= 4 && abs(y - 13) <= 3
    private fun top(c: Rgb) = maxOf(c.r, c.g, c.b)

    @Test fun aFlameBeforeAGreyWallBurnsOnItsOwnSide() {
        val fire = { x: Int, y: Int -> if (flame(x, y, cx = 40)) FIRE else wall(x, y) }
        var calm = read(::wall)
        repeat(20) { calm = read(::wall) }
        assertTrue("grey before: $calm", top(calm.right) < 110 && calm.right.r - calm.right.b < 20)
        var shown = calm
        repeat(4) { shown = read(fire) }
        assertTrue("fire: ${shown.right}", shown.right.r > 200 && shown.right.b < 20)
        assertEquals("the other side is as it was", calm.left, shown.left)
        val auto = ScreenColours.of(scene(fire)).right
        assertTrue("stronger than Auto's $auto", shown.right.r > auto.r + 60)
    }

    @Test fun anEventInTheMiddleShowsOnBothSticks() {
        repeat(8) { read(::wall) }
        var shown = read(::wall)
        repeat(4) { shown = read { x, y -> if (abs(x - 24) <= 5 && abs(y - 13) <= 5) VIOLET else wall(x, y) } }
        assertTrue("$shown", shown.left.b > 180 && shown.right.b > 180 && shown.left.g < 40)
    }

    /** A blade shines for one picture; the sticks need most of a second to get bright. */
    @Test fun aFlashStaysLongEnoughToBeSeenAndThenFades() {
        repeat(8) { read(::wall) }
        val calm = read(::wall)
        val flash = read { x, y -> if (x in 4..18 && abs(x - y) <= 1) WHITE else wall(x, y) }
        assertTrue("$flash", top(flash.left) > 170)
        repeat(5) { assertTrue("still there", top(read(::wall).left) > 170) }
        repeat(24) { read(::wall) }
        assertTrue("over: ${read(::wall)}", top(read(::wall).left) < top(calm.left) + 10)
    }

    @Test fun aCalmPictureStaysCalm() {
        val sky = { _: Int, y: Int -> if (y < 14) SKY else GRASS }
        val first = read(sky)
        assertTrue("dimmer than Auto", top(first.left) < top(ScreenColours.of(scene(sky)).left))
        repeat(80) { assertEquals(first, read(sky)) }
    }

    /** The bar is the only strong colour there is, and it changes colour while it empties. */
    @Test fun aHealthBarDoesNotWin() {
        val shown = (0 until 80).map { k ->
            val bar = if (k < 40) GREEN else RED
            read { x, y -> if (y in 1..2 && x in 2..18 - k / 8) bar else if (y in 1..2 && x in 2..18) BLACK else wall(x, y, turn = k) }
        }
        shown.drop(20).forEach { assertTrue("$it", top(it.left) < 130 && abs(it.left.r - it.left.g) < 45) }
    }

    @Test fun aMenuThatOpensIsNoEvent() {
        val grass = { x: Int, y: Int -> if ((x + y) % 2 == 0) GRASS else BRIGHT_GRASS }
        val menu = { x: Int, y: Int -> if (x in 5..18 && y in 6..7) SKY else grey(12) }
        repeat(16) { read(grass) }
        repeat(16) { read(menu).let { assertTrue("$it", top(it.left) < 60 && top(it.right) < 60) } }
        repeat(16) { read(grass).let { assertTrue("back in the game: $it", top(it.left) < 160) } }
    }

    @Test fun theFirstPictureAndTheOneAfterAPauseAreNoEvents() {
        val fire = { x: Int, y: Int -> if (flame(x, y, cx = 40)) FIRE else wall(x, y) }
        val first = read(fire)
        assertTrue("$first", top(first.right) < 170)
        repeat(16) { read(::wall) }
        ms += 60_000
        assertEquals(first, read(fire))
    }

    @Test fun aSecondEventTakesOverFromTheFirst() {
        repeat(8) { read(::wall) }
        repeat(8) { read { x, y -> if (flame(x, y, cx = 8)) FIRE else wall(x, y) } }
        var shown = read(::wall)
        repeat(4) { shown = read { x, y -> if (abs(x - 8) <= 6 && abs(y - 13) <= 6) CYAN else wall(x, y) } }
        assertTrue("$shown", shown.left.b > 180 && shown.left.r < 30)
    }

    private fun blade(x: Int, y: Int) = if (x in 4..18 && abs(x - 4 - y) <= 1) WHITE else wall(x, y)

    @Test fun onlyARealEventRisesAtOnce() {
        repeat(8) { read(::wall) }
        read(::blade)
        assertTrue("a blade on the left", dynamic.leftRises && !dynamic.rightRises)
        read(::wall)
        assertTrue("once", !dynamic.leftRises)
    }

    @Test fun aCutBetweenCalmScenesATurnAndAFlashOfTheWholeScreenRiseSlowly() {
        val scenes = listOf<(Int, Int) -> Int>(
            { x, y -> wall(x, y) },
            { x, y -> if (y < 14) SKY else wall(x, y) },
            { x, y -> grey(20 + (x * 7 + y * 3) % 9) },
            { x, y -> if (y < 18) SUNSET else grey(40 + (x + y) % 7) },
            { _, _ -> grey(215) },
            { _, _ -> BLACK },
            { x, y -> if (flame(x, y, cx = 40)) FIRE else BLACK },
            { _, _ -> WHITE },
        )
        for (from in scenes) for (to in scenes) {
            // A dark room where a fire is suddenly there: nothing tells a cut from a fire that is lit.
            if (from === scenes[2] && to === scenes[6]) continue
            repeat(10) { read(from) }
            repeat(3) {
                read(to)
                assertTrue("scene ${scenes.indexOf(from)} to ${scenes.indexOf(to)}", !dynamic.leftRises && !dynamic.rightRises)
            }
        }
    }

    /** Left and right in turns, both, and every rhythm from 2 to 8 flashes a second. */
    @Test fun atMostTwoRisesASecondOverBothSticks() {
        val rises = mutableListOf<Long>()
        for (rhythm in 1..4) for (k in 0 until 80) {
            val lit = k % rhythm == 0
            val side = if (k % 40 < 20) k / rhythm % 2 else 2
            val colour = listOf(WHITE, RED, CYAN, FIRE)[k / rhythm % 4]
            val at = ms
            read { x, y -> if (lit && y in 6..18 && (side != 1 && x in 3..12 || side != 0 && x in 35..44)) colour else wall(x, y) }
            if (dynamic.leftRises) rises += at
            if (dynamic.rightRises) rises += at
        }
        assertTrue("$rises", rises.size > 20)
        rises.windowed(3).forEach { (a, _, c) -> assertTrue("three from $a to $c", c - a >= 1_000) }
    }

    /** Too little from one look to the next, but it adds up. A point or two that flicker don't. */
    @Test fun whatMovesSlowlyMovesAndNoiseDoesNot() {
        read { _, _ -> grey(90) }
        val slow = (1..40).count { k ->
            read { x, y -> grey(if (y == 13 && x < k) 130 else 90) }
            dynamic.moves
        }
        assertEquals("every fifth look", 8, slow)
        repeat(40) { k ->
            read { x, y -> grey(if (y == 13 && x < 40 || y == 3 && (x == k || x == 47 - k)) 130 else 90) }
            assertTrue("noise, look $k", !dynamic.moves)
        }
    }

    /** A sunset is more than Auto's average of it, and its two sides are further apart. */
    @Test fun theStrongestColourShowsPurerThanAutosAverage() {
        val sunset = { x: Int, y: Int -> if (y > 19) grey(50) else if (y < 8) PALE_CLOUD else if (x < 24) SUNSET else GOLD }
        repeat(8) { read(sunset) }
        val shown = read(sunset)
        val auto = ScreenColours.of(scene(sunset))
        fun green(c: Rgb) = c.g / c.r.toDouble()
        assertTrue("$shown, Auto $auto", green(shown.left) < green(auto.left) * 0.5 && shown.left.b < 8)
        assertTrue("$shown, Auto $auto", green(shown.right) / green(shown.left) > green(auto.right) / green(auto.left))
        assertTrue("dimmer than an event: $shown", top(shown.left) <= 205)
    }

    @Test fun firelightOnAFaceInTheDarkIsMoreThanAutosAverage() {
        val face = { x: Int, y: Int -> if (abs(x - 24) <= 9 && abs(y - 13) <= 7) FIRELIGHT else grey(20) }
        repeat(8) { read(face) }
        val shown = read(face)
        val auto = ScreenColours.of(scene(face))
        assertTrue("$shown, Auto $auto", shown.left.r > auto.left.r * 1.3 && shown.left.g < 10)
        assertTrue("still calm: $shown", shown.left.r < 120)
    }

    @Test fun greysStayGreyAndPastelsPastel() {
        repeat(8) { read(::wall) }
        read(::wall).let { assertTrue("$it", it.left.r == it.left.g && it.left.g == it.left.b) }
        ms += 5_000
        val pastel = { x: Int, _: Int -> if (x < 24) 0xffe6c8d7.toInt() else 0xffc8e1d2.toInt() }
        repeat(8) { read(pastel) }
        read(pastel).let { assertTrue("$it", it.left.g > it.left.r / 2 && it.right.r > it.right.g / 2) }
    }

    @Test fun protectedVideoGivesTheSoftLight() {
        assertEquals(ScreenColours.PROTECTED, dynamic.next(ScreenPicture(IntArray(W * H) { BLACK }, W, secure = true), 0))
    }

    /** Pins every number of the rule, also for a picture of another size: fire, a blade, a pause and another scene. */
    @Test fun theRulesNumbersStayAsTuned() {
        val w = 16
        val h = 9
        val shown = (0 until 40).map { k ->
            val p = IntArray(w * h) {
                val x = it % w
                val y = it / w
                val v = (x * 7 + y * 13 + k * 3) % 40 + 50
                when {
                    k >= 32 -> 0x0a143c
                    k == 26 && x + y == 8 -> 0xffffff
                    k in 10..20 && abs(x - 11) + abs(y - 4) <= 2 + k % 3 -> 250 shl 16 or (120 + k * 17 % 60 shl 8) or 20
                    y == 0 && x < 5 -> 0xdc1e1e
                    else -> v shl 16 or (v + 4 shl 8) or v - 6
                }
            }
            dynamic.next(ScreenPicture(p, w, false), ms).also { ms += if (k == 24) 500 else 125 }.let { it.left.hex.drop(1) + it.right.hex.drop(1) }
        }
        assertEquals(TUNED, shown.chunked(8).joinToString("\n") { it.joinToString(" ") })
    }

    private companion object {
        const val W = 48
        const val H = 27
        const val FIRE = 0xfff08a1e.toInt()
        const val VIOLET = 0xffa040ff.toInt()
        const val CYAN = 0xff28d2ff.toInt()
        const val FIRELIGHT = 0xff82461e.toInt()
        const val SUNSET = 0xfff0966e.toInt()
        const val GOLD = 0xffebb45a.toInt()
        const val PALE_CLOUD = 0xfff0dcc8.toInt()
        const val SKY = 0xff5aa0e6.toInt()
        const val GRASS = 0xff506e28.toInt()
        const val BRIGHT_GRASS = 0xff6e8c3c.toInt()
        const val GREEN = 0xff28e63c.toInt()
        const val RED = 0xfffa1e1e.toInt()
        const val WHITE = 0xffffffff.toInt()
        const val BLACK = 0xff000000.toInt()
        val TUNED = """
            410000202618 410000212717 410000202618 410000212719 420000202618 410000212719 410000202618 410000202618
            420000202618 410000202618 3B0000FC4400 500100FC1100 390000B01800 3B0000FC3600 3E0100FC5100 390000B01100
            3A0000FC2B00 3F0100FC4200 340000B00C00 290000FC2000 2B0000FC3500 380000FC3500 380000CD2F00 370000A92C00
            3800008B2A00 410000562600 FFFFFF4C2802 FFFFFF422703 FFFFFF3C2405 FFFFFF362808 FFFFFF33280A FFFFFF2F260D
            FFFFFF00003D B0B8D500003D 7882B400003D 4C599B00003E 2F3C8700003E 1A297700003E 0D196B00003E 060F6100003E
        """.trimIndent()
    }
}
