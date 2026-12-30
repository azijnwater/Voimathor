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
        custom: Boolean = false,
        leftSpot: ScreenSpot = ScreenSpot.LEFT,
        rightSpot: ScreenSpot = ScreenSpot.RIGHT,
    ) {
        player.inputs(60, charging = beat, brightness = "1.0", sticks = "1,1", bottomOnly = bottom)
        player.play(Look(effect = Effect.SCREEN, screenCustom = custom, leftSpot = leftSpot, rightSpot = rightSpot), ms, beat)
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
        play(custom = true, leftSpot = ScreenSpot(20, 80), rightSpot = ScreenSpot(80, 20))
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
        const val WHITE = 0xffffffff.toInt()
        const val BLACK = 0xff000000.toInt()
    }
}
