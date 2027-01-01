package fi.voima.thor.lights

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Screen: from a small picture to the two sticks, and what it costs. */
class ScreenLightsTest {
    private val sticks = FakeSticks()
    private val start = 50_000L
    private var ms = start
    private var picture: ScreenPicture? = halves(RED, BLUE)
    private val reads = mutableListOf<Pair<Long, Boolean>>()
    private val player = LightsPlayer(
        sticks.writer, now = { ms }, temperatureC = { null }, chip = sticks.chip(), spawn = { _, _ -> },
        screen = { reads += ms to it; picture },
    )
    private var fastest = 0

    private fun halves(left: Int, right: Int, secure: Boolean = false) = ScreenPicture(IntArray(W * H) { if (it % W < W / 2) left else right }, W, secure)

    private fun play(
        beat: Boolean = false,
        bottom: Boolean = false,
        area: ScreenArea = ScreenArea.AUTO,
        leftSpot: ScreenSpot = ScreenSpot.LEFT,
        rightSpot: ScreenSpot = ScreenSpot.RIGHT,
    ) {
        player.inputs(60, charging = beat, brightness = "1.0", sticks = "1,1", bottomOnly = bottom)
        player.play(Look(effect = Effect.SCREEN, screenArea = area, leftSpot = leftSpot, rightSpot = rightSpot), ms, beat)
    }

    /** Also measures the largest step of the left stick between two moments 100 ms apart. */
    private fun runFor(forMs: Long, each: () -> Unit = {}) {
        val until = ms + forMs
        var before = left()
        var at = ms
        while (true) {
            each()
            val wait = player.step(ms)
            if (ms - at >= 100) {
                fastest = maxOf(fastest, abs(left().r - before.r), abs(left().g - before.g), abs(left().b - before.b))
                before = left()
                at = ms
            }
            if (wait == null || ms + wait > until) break
            ms += wait.coerceAtLeast(1)
        }
        ms = until
    }

    private fun rgb(s: String) = s.ifEmpty { "1-0:0:0" }.substringAfter('-').split(':').map { it.toInt() }.let { (r, g, b) -> Rgb(r, g, b) }
    private fun change(a: Rgb, b: Rgb) = maxOf(abs(a.r - b.r), abs(a.g - b.g), abs(a.b - b.b))
    private fun left() = rgb(sticks.left)
    private fun right() = rgb(sticks.right)

    @Test fun eachStickTakesItsOwnSide() {
        play()
        runFor(8_000)
        assertTrue("left ${sticks.left}", left().r > 200 && left().b < 20)
        assertTrue("right ${sticks.right}", right().b > 200 && right().r < 20)
    }

    /** Ten flashes a second are what players complained of elsewhere. */
    @Test fun aFlashingPictureNeverStrobes() {
        play()
        runFor(8_000)
        fastest = 0
        val seen = mutableSetOf<Int>()
        runFor(10_000) {
            picture = if (ms / 130 % 2 == 0L) halves(WHITE, WHITE) else halves(BLACK, BLACK)
            seen += left().r
        }
        assertTrue("largest step in 0.1 s: $fastest of 255", fastest <= 32)
    }

    @Test fun dynamicNeverStrobesEither() {
        play(area = ScreenArea.DYNAMIC)
        runFor(3_000)
        val shown = mutableListOf<Triple<Long, Rgb, Rgb>>()
        var drawnAt = ms
        runFor(10_000) {
            shown += Triple(drawnAt, left(), right())
            drawnAt = ms
            picture = if (ms / 130 % 2 == 0L) halves(WHITE, RED) else halves(BLACK, BLUE)
        }
        for (a in shown) for (b in shown) {
            val time = b.first - a.first
            if (time !in 100..200) continue
            val step = maxOf(change(a.second, b.second), change(a.third, b.third))
            assertTrue("$step of 255 in $time ms", step <= Glow.MAX_PER_100MS * time / 100 + 2)
        }
        assertTrue("and it does light up", shown.any { it.second.r > 200 } && shown.any { it.third.r > 200 })
    }

    private fun patch(colour: Int, left: Boolean, right: Boolean, ground: (Int) -> Int = { GREY }) = ScreenPicture(
        IntArray(W * H) { val x = it % W; if (it / W in 6..18 && (left && x in 3..12 || right && x in 35..44)) colour else ground(it) }, W, false,
    )

    /** Grey stripes that drift by four times a second: the picture moves, but no stick changes. */
    private fun drifting(i: Int): Int = if ((i % W + ms / 250) % 2 == 0L) 0xff585858.toInt() else 0xff686868.toInt()

    private fun drift() {
        picture = patch(GREY, left = false, right = false, ::drifting)
    }

    @Test fun dynamicKeepsLookingWhileThePictureMovesThoughTheSticksDoNotChange() {
        drift()
        play(area = ScreenArea.DYNAMIC)
        runFor(12_000) { drift() }
        reads.clear()
        val calm = left() to right()
        runFor(60_000) { drift() }
        assertTrue("${reads.size} looks in a calm minute that moves", reads.size in 475..482)
        assertEquals("the sticks", calm, left() to right())
        runFor(2_000)
        reads.clear()
        runFor(60_000)
        assertTrue("${reads.size} looks in a still minute", reads.size in 115..122)
        player.stop()
        reads.clear()
        runFor(5_000) { drift() }
        assertEquals("looks with the lights off", 0, reads.size)
    }

    @Test fun autoAndCustomLookTwiceASecondWhenOnlyThePictureMoves() {
        for (area in listOf(ScreenArea.AUTO, ScreenArea.CUSTOM)) {
            // At the edge, where Custom's spots don't see it.
            fun edge() {
                picture = patch(GREY, left = false, right = false) { if (it % W in 1..2) drifting(it) else GREY }
            }
            edge()
            play(area = area)
            runFor(12_000) { edge() }
            reads.clear()
            runFor(60_000) { edge() }
            assertTrue("$area: ${reads.size} looks", reads.size in 115..122)
        }
    }

    @Test fun twoPointsOfNoiseDoNotKeepDynamicLooking() {
        fun noise() {
            val n = ms.toInt() / 10
            picture = patch(GREY, left = false, right = false) { if (it == n * 37 % (W * H) || it == n * 101 % (W * H)) WHITE else GREY }
        }
        noise()
        play(area = ScreenArea.DYNAMIC)
        runFor(12_000) { noise() }
        reads.clear()
        runFor(60_000) { noise() }
        assertTrue("${reads.size} looks", reads.size in 115..122)
    }

    /** Whenever it comes between two looks: at most 0.125 s to the next look, and as long to rise. */
    @Test fun aSwordDrawnInACalmSceneThatMovesComesUpAtOnce() {
        for (after in 0L..450L step 50) {
            drift()
            play(area = ScreenArea.DYNAMIC)
            runFor(6_000 + after) { drift() }
            val drawn = ms
            val shown = shownFor(700) { picture = patch(WHITE, left = true, right = false, ::drifting) }
            val full = shown.firstOrNull { it.second.r > 235 }?.first ?: Long.MAX_VALUE
            assertTrue("$after: full after ${full - drawn} ms", full - drawn <= 290)
        }
    }

    /** What shows, at every step of the player. */
    private fun shownFor(forMs: Long, each: () -> Unit = {}): List<Triple<Long, Rgb, Rgb>> {
        val shown = mutableListOf<Triple<Long, Rgb, Rgb>>()
        var drawnAt = ms
        runFor(forMs) {
            shown += Triple(drawnAt, left(), right())
            drawnAt = ms
            each()
        }
        return shown
    }

    private fun darker(a: Rgb, b: Rgb) = maxOf(a.r - b.r, a.g - b.g, a.b - b.b)

    /** A blade flashes for a quarter of a second: full 0.125 s after the look that saw it, and dark again slowly. */
    @Test fun dynamicRisesAtOnceForAFlashAndFallsSlowly() {
        picture = patch(GREY, left = false, right = false)
        play(area = ScreenArea.DYNAMIC)
        runFor(5_000)
        reads.clear()
        val calm = left()
        picture = patch(WHITE, left = true, right = false)
        val up = shownFor(750)
        val seen = reads.first { it.first > up.first().first }.first
        val full = up.first { it.second.r > 235 }.first
        assertTrue("full ${full - seen} ms after the look", full - seen in 90..150)
        assertTrue("the right stick doesn't: ${up.maxOf { it.third.r }}", up.all { change(it.third, up[0].third) < 20 })
        picture = patch(GREY, left = false, right = false)
        val down = shownFor(5_000)
        assertTrue("calm again: ${left()}", change(left(), calm) < 10)
        for (a in down) for (b in down) if (b.first - a.first in 100..200) {
            val step = darker(a.second, b.second)
            assertTrue("$step darker in ${b.first - a.first} ms", step <= Glow.MAX_PER_100MS * (b.first - a.first) / 100 + 2)
        }
    }

    /** A patch flashes in every rhythm: at most two fast rises a second, over both sticks, and nothing falls fast. */
    @Test fun dynamicDoesNotStrobeWithAFlashingPatch() {
        val grounds = listOf<(Int) -> Int>({ GREY }, ::drifting)
        for (ground in grounds) for (flash in listOf(90L, 130L, 170L, 270L, 330L, 500L)) for (sides in 0..2) {
            picture = patch(GREY, left = false, right = false, ground)
            play(area = ScreenArea.DYNAMIC)
            runFor(4_000) { picture = patch(GREY, left = false, right = false, ground) }
            var turn = 0L
            val shown = shownFor(8_000) {
                turn = ms / flash
                val on = turn % 2 == 0L
                val first = turn / 2 % 2 == 0L
                picture = patch(if (turn % 3 == 0L) RED else WHITE, on && (sides == 2 || first == (sides == 0)), on && (sides == 2 || !first), ground)
            }
            val fast = mutableListOf<Long>()
            for (stick in 0..1) {
                fun of(k: Int) = if (stick == 0) shown[k].second else shown[k].third
                var last = -1_000L
                for (a in shown.indices) for (b in a + 1 until shown.size) {
                    val time = shown[b].first - shown[a].first
                    if (time > 200) break
                    if (time < 100) continue
                    val most = Glow.MAX_PER_100MS * time / 100 + 2
                    assertTrue("$flash ms: ${darker(of(a), of(b))} darker in $time ms", darker(of(a), of(b)) <= most)
                    // One rise lasts 125 ms and shows in every window that touches it.
                    if (darker(of(b), of(a)) > most && shown[a].first - last > 330) {
                        fast += shown[a].first
                        last = shown[a].first
                    }
                }
            }
            // A window can start up to 0.2 s before the rise it sees.
            fast.sorted().windowed(3).forEach { (a, _, c) -> assertTrue("$flash ms, sides $sides: $fast", c - a >= 1_000 - 200) }
            assertTrue("$flash ms, sides $sides: it does light up", shown.any { it.second.r > 200 } || shown.any { it.third.r > 200 })
        }
    }

    @Test fun dynamicLooksTwiceASecondAtAStillPictureAndFollowsAnEvent() {
        val dim = halves(GREY, GREY)
        picture = dim
        play(area = ScreenArea.DYNAMIC)
        runFor(12_000)
        reads.clear()
        val settings = player.writes
        runFor(60_000)
        assertTrue("${reads.size} looks in a still minute", reads.size in 115..122)
        picture = ScreenPicture(IntArray(W * H) { if (it % W >= 40 && it / W in 8..18) RED else GREY }, W, false)
        runFor(1_600)
        assertTrue("right ${sticks.right}", right().r > 200 && right().b < 20)
        assertTrue("left ${sticks.left}", left().r == left().b)
        picture = dim
        runFor(6_000)
        assertTrue("calm again: ${sticks.right}", right().r < 100)
        assertEquals("nothing goes to the settings", settings, player.writes)
    }

    @Test fun aSceneChangeArrivesWithinOneAndAHalfSeconds() {
        play()
        runFor(8_000)
        picture = halves(GREEN, GREEN)
        runFor(1_400)
        assertTrue(sticks.left, left().g > 200 && left().r < 40)
    }

    @Test fun transitionsGlideAtThirtyFramesPerSecondOnChip() {
        play()
        runFor(3_000)
        sticks.chipWrites = 0
        picture = halves(GREEN, GREEN)
        runFor(1_000)
        // 30 fps on both sticks during the ~850 ms fade = ~50 chip writes, with smooth small steps.
        assertTrue("chip writes during 1 s fade: ${sticks.chipWrites}", sticks.chipWrites >= 36)
        assertEquals(LightsPlayer.SCREEN_FPS, player.stats().fps)
    }

    /** Every colour costs the chip about 17 transfers, which a hot game pays for. */
    @Test fun aPictureThatBarelyMovesDoesNotKeepTheChipBusy() {
        play()
        runFor(8_000)
        sticks.chipWrites = 0
        val from = ms
        runFor(4_000) {
            val red = 240 - ((ms - from) / 250).toInt()
            picture = halves(0xff000000.toInt() or (red shl 16), 0xff000000.toInt() or red)
        }
        assertTrue("chip writes in 4 s: ${sticks.chipWrites}", sticks.chipWrites in 8..40)
    }

    /** A step too small to be drawn leaves the stick brighter than the fade thinks, and the way down is steeper from there. */
    @Test fun aFadeAfterAStepThatWasLeftOutKeepsToTheLimitToo() {
        fun grey(v: Int) = (0xff000000.toInt() or (v shl 16) or (v shl 8) or v).let { halves(it, it) }
        for (area in listOf(ScreenArea.AUTO, ScreenArea.CUSTOM)) for (held in 0L..600L step 50) {
            picture = grey(203)
            play(area = area)
            runFor(5_000)
            picture = grey(200)
            val shown = shownFor(held) + run {
                picture = halves(BLACK, BLACK)
                shownFor(1_500)
            }
            for (a in shown) for (b in shown) if (b.first - a.first in 100..200) {
                val time = b.first - a.first
                val step = darker(a.second, b.second)
                assertTrue("$area, black after $held ms: $step darker in $time ms", step <= Glow.MAX_PER_100MS * time / 100 + 2)
            }
        }
    }

    @Test fun customSpotsSampleChosenScreenLocations() {
        // Four quadrants: top-left RED, top-right GREEN, bottom-left BLUE, bottom-right WHITE.
        picture = ScreenPicture(
            IntArray(W * H) { i ->
                val x = i % W
                val y = i / W
                when {
                    x < W / 2 && y < H / 2 -> RED
                    x >= W / 2 && y < H / 2 -> GREEN
                    x < W / 2 -> BLUE
                    else -> WHITE
                }
            },
            W,
            secure = false,
        )
        play(area = ScreenArea.CUSTOM, leftSpot = ScreenSpot(20, 80), rightSpot = ScreenSpot(80, 20))
        runFor(2_000)
        assertTrue("left bottom-left BLUE: ${sticks.left}", left().b > 200 && left().r < 40)
        assertTrue("right top-right GREEN: ${sticks.right}", right().g > 200 && right().r < 40)
    }

    @Test fun aStillPictureCostsTwoSmallLooksASecondAndNoSettings() {
        play()
        runFor(12_000)
        reads.clear()
        val settings = player.writes
        runFor(60_000)
        assertTrue("${reads.size} looks in a minute", reads.size in 115..122)
        assertEquals(settings, player.writes)
    }

    @Test fun aMovingPictureIsReadEightTimesASecond() {
        play()
        var n = 0
        runFor(60_000) { if (reads.size > n) { n = reads.size; picture = if (n % 2 == 0) halves(RED, BLUE) else halves(GREEN, RED) } }
        assertTrue("${reads.size} looks", reads.size in 470..482)
        assertTrue("settings only at the start: ${player.writes}", player.writes <= LightsPlayer.START_WRITES)
    }

    @Test fun nothingIsReadWithAnotherEffectWhenStoppedOrForTheBatteryColour() {
        play()
        runFor(2_000)
        player.play(Look(effect = Effect.CYCLE), ms, false)
        reads.clear()
        runFor(5_000)
        play(beat = true)
        runFor(5_000)
        play()
        player.stop()
        runFor(5_000)
        assertEquals(emptyList<Any>(), reads)
    }

    @Test fun theBottomScreenIsReadWhileItIsTheOnlyOne() {
        play(bottom = true)
        runFor(1_000)
        assertTrue(reads.isNotEmpty() && reads.all { it.second })
    }

    @Test fun aScreenThatCannotBeReadIsNotAskedAllTheTime() {
        picture = null
        play()
        runFor(120_000)
        assertTrue("${reads.size}", reads.size in 5..10)
        picture = halves(RED, RED)
        runFor(40_000)
        assertTrue("and it comes back", left().r > 200)
    }

    /** AYN's app paints an old colour over it after a change of brightness; the next look puts the right one back. */
    @Test fun aynsOldColourIsGoneWithinASecond() {
        play()
        runFor(12_000)
        val right = sticks.left
        sticks.aynPaints()
        runFor(1_100)
        assertEquals(right, sticks.left)
    }

    @Test fun blackBarsAndAFewLitPointsDontCountAndGreyStaysGrey() {
        fun shown(at: (x: Int, y: Int) -> Int) = ScreenColours.of(ScreenPicture(IntArray(W * H) { at(it % W, it / W) }, W, false)).left
        val wide = shown { _, y -> if (y in 6..20) RED else BLACK }
        assertTrue("$wide", wide.r > 230)
        assertTrue("stars in the night", shown { x, y -> if (x % 12 == 0 && y % 9 == 0) WHITE else BLACK }.r < 40)
        shown { _, _ -> 0xff808080.toInt() }.let { assertTrue("$it", it.r == it.g && it.g == it.b && it.r in 120..200) }
        assertEquals("a bit of colour in a grey picture tints it", true, shown { x, _ -> if (x % 4 == 0) BLUE else 0xff606060.toInt() }.let { it.b > it.r * 2 })
    }

    @Test fun protectedVideoGivesASoftLight() {
        assertEquals(ScreenColours.PROTECTED, ScreenColours.of(halves(BLACK, BLACK, secure = true)))
        assertEquals(StickPair.both(Rgb(0, 0, 0)), ScreenColours.of(halves(BLACK, BLACK)))
    }

    @Test fun ledShapingProducesVividColoursWhilePreservingNeutralsAndDarkScenes() {
        // Sky blue on an sRGB screen would look pastel on a linear-PWM LED without gamma + saturation shaping.
        val skyBlue = ScreenColours.forLed(Rgb(60, 140, 230))
        assertEquals(230, skyBlue.b)
        assertTrue("red floor should be suppressed to avoid pastel washout: $skyBlue", skyBlue.r <= 5)
        assertTrue("green secondary channel should be gamma-deepened: $skyBlue", skyBlue.g in 30..85)

        // Sunset orange should stay fiery orange rather than milky peach.
        val sunset = ScreenColours.forLed(Rgb(246, 142, 62))
        assertEquals(246, sunset.r)
        assertEquals(0, sunset.b)
        assertTrue("sunset green deepened for linear LED: $sunset", sunset.g in 25..65)

        // Pure white and neutral greys stay strictly neutral.
        assertEquals(Rgb(255, 255, 255), ScreenColours.forLed(Rgb(255, 255, 255)))
        assertEquals(Rgb(128, 128, 128), ScreenColours.forLed(Rgb(128, 128, 128)))
        assertEquals(Rgb(0, 0, 0), ScreenColours.forLed(Rgb(0, 0, 0)))

        // Dark scene stays dim.
        val dark = ScreenColours.of(halves(0xff141820.toInt(), 0xff141820.toInt())).left
        assertTrue("dark scene stays dim: $dark", dark.b <= 45 && dark.r <= 10)
    }

    @Test fun previewDrivesSticksThroughSameSmoothingAndClearsCleanly() {
        play()
        runFor(2_000)
        val preview = StickPair(Rgb(0, 255, 0), Rgb(255, 255, 0))
        player.preview(preview)
        runFor(1_500)
        assertTrue("left preview GREEN: ${sticks.left}", left().g > 200 && left().r < 40)
        assertTrue("right preview YELLOW: ${sticks.right}", right().r > 200 && right().g > 200)
        player.preview(null)
        runFor(1_500)
        // Back to the real picture (RED left, BLUE right).
        assertTrue("left back to RED: ${sticks.left}", left().r > 200 && left().g < 40)
        assertTrue("right back to BLUE: ${sticks.right}", right().b > 200 && right().r < 40)
    }

    private companion object {
        const val W = 48
        const val H = 27
        const val RED = 0xffff0000.toInt()
        const val GREEN = 0xff00ff00.toInt()
        const val BLUE = 0xff0000ff.toInt()
        const val GREY = 0xff606060.toInt()
        const val WHITE = 0xffffffff.toInt()
        const val BLACK = 0xff000000.toInt()
    }
}
