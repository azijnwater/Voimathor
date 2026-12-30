package fi.voima.thor.recents

import fi.voima.thor.panel.root.AndroidsSwipe
import fi.voima.thor.panel.root.AndroidsSwipe.End
import fi.voima.thor.panel.root.TopScreen
import fi.voima.thor.panel.root.TouchSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Strokes that were replayed on a Thor, each with what Android's own gesture made of them. */
class AndroidsSwipeTest {
    private class Stroke(val name: String, val android: List<String>, val up: Double, val points: List<TouchSample>)

    private val strokes = javaClass.getResource("/recents/strokes.txt")!!.readText().trim().lines().map { line ->
        val (name, android, up, points) = line.split("|")
        Stroke(name, android.split(","), up.toDouble(), points.split(";").map { p ->
            val (t, x, y) = p.split(",")
            TouchSample((t.toDouble() * 1e6).toLong(), x.toFloat(), y.toFloat())
        })
    }

    private fun play(stroke: Stroke, phaseMs: Double, frameMs: Double = 1000 / 60.0, with: (AndroidsSwipe) -> Unit = {}): End? {
        val swipe = AndroidsSwipe(DENSITY).also(with)
        val events = stroke.points.drop(1).map { it.at to { swipe.move(it) } } +
            (0..200).map { ((phaseMs + it * frameMs) * 1e6).toLong() }.filter { it < stroke.up * 1e6 }.map { at -> at to { swipe.frame(at) } }
        swipe.down(stroke.points.first())
        for ((at, run) in events.sortedBy { it.first }) { swipe.still(at); run() }
        val up = (stroke.up * 1e6).toLong()
        swipe.still(up)
        return swipe.up(up)
    }

    private fun named(end: End?) = when (end) { End.RECENTS -> "RECENTS"; End.HOME -> "HOME"; End.BACK -> "LAST_TASK"; null -> "NONE" }

    /** Where a stroke falls between two frames decides some of them, for Android too, so every such moment is played. */
    @Test fun endsAsAndroidDoes() {
        val off = strokes.mapNotNull { stroke ->
            val here = (0 until 16).map { named(play(stroke, it.toDouble())) }
            val android = stroke.android.groupingBy { it }.eachCount().maxBy { it.value }.key
            if (android in here) null else "${stroke.name}: Android ${stroke.android}, here ${here.groupingBy { it }.eachCount()}"
        }
        assertTrue(off.joinToString("\n"), off.isEmpty())
        assertTrue(strokes.size > 100)
    }

    /** Most have one outcome at any moment, and it is Android's. */
    @Test fun aStrokeThatIsClearEndsOneWay() {
        val clear = strokes.filter { s -> (0 until 16).map { play(s, it.toDouble()) }.distinct().size == 1 }
        assertTrue("only ${clear.size}", clear.size > 95)
    }

    /**
     * The owner's own swipes of 28 December, straight after each other and at a slant: the log's height, side, time and speed made into
     * strokes. Over the home screen all of them open recent apps but those thrown up, which Android's own takes for home as well.
     */
    @Test fun aSlantedThumbOpensOverHome() {
        val lines = javaClass.getResource("/recents/owner-thumb.txt")!!.readText().trim().lines()
        assertEquals(19, lines.size)
        for (line in lines) {
            val (name, _, speed, up, points) = line.split("|")
            val stroke = Stroke(name, emptyList(), up.toDouble(), points.split(";").map { p ->
                val (t, x, y) = p.split(",")
                TouchSample((t.toDouble() * 1e6).toLong(), x.toFloat(), y.toFloat())
            })
            for (rate in listOf(60, 120)) for (phase in 0 until 8) {
                lateinit var swipe: AndroidsSwipe
                val end = play(stroke, phase.toDouble(), 1000.0 / rate) { swipe = it }!!
                val opens = end == End.RECENTS || swipe.everPaused || swipe.opensOverHome(end)
                // Over the home screen, every clear upward swipe (including fast ones) opens recent apps.
                assertTrue("$name at $rate Hz, $phase ms: $end, ${swipe.speedY / DENSITY}", opens)
            }
        }
    }

    /** A finger that rests sends nothing at all. */
    @Test fun aFingerThatLiesStillPausesByItself() {
        val swipe = AndroidsSwipe(DENSITY)
        fun ms(at: Int) = at * 1_000_000L
        swipe.down(TouchSample(0, 900f, 1060f))
        for (i in 1..12) { swipe.move(TouchSample(ms(11 * i), 900f, 1060f - 40 * i)); swipe.frame(ms(11 * i + 6)) }
        assertFalse(swipe.everPaused)
        swipe.still(ms(300))
        assertFalse(swipe.everPaused)
        swipe.still(ms(460))
        assertTrue(swipe.paused)
        assertEquals(End.RECENTS, swipe.up(ms(500)))
    }

    /** Android didn't take it: no more than a tap or a touch that slides a little. */
    @Test fun aTouchThatHardlyMovesIsNoSwipe() {
        val swipe = AndroidsSwipe(DENSITY)
        swipe.down(TouchSample(0, 900f, 1060f))
        swipe.move(TouchSample(20_000_000, 905f, 1040f))
        assertNull(swipe.up(60_000_000))
    }

    /** Ours may not come up over the next app while Android goes there. */
    @Test fun aSwipeAlongTheEdgeMaySwitchAndOneStraightUpDoesNot() {
        fun after(dx: Int, dy: Int) = AndroidsSwipe(DENSITY).apply {
            down(TouchSample(0, 900f, 1060f))
            for (i in 1..10) { move(TouchSample(11_000_000L * i, 900f + dx * i, 1060f - dy * i)); frame(11_000_000L * i + 6_000_000) }
            up(116_000_000)
        }
        assertTrue(after(40, 3).maySwitch)
        assertTrue(after(-40, 30).maySwitch)
        assertFalse(after(4, 40).maySwitch)
    }

    /** Rotated as the touchscreen of the Thor is: upright, with the top screen on its side. */
    @Test fun theTouchscreensMeasuresBecomeTheScreens() {
        for ((rotation, width, height) in listOf(Triple(0, 1080, 1920), Triple(1, 1920, 1080), Triple(2, 1080, 1920), Triple(3, 1920, 1080))) {
            val screen = TopScreen(width, height, rotation, DENSITY)
            val there = screen.sample(0, screen.rawX(300f, 700f), screen.rawY(300f, 700f))
            assertEquals(300f, there.x, 2f)
            assertEquals(700f, there.y, 2f)
        }
        assertEquals(1070f, TopScreen(1920, 1080, 1, DENSITY).sample(0, 10, 960).y, 1f)
    }

    /** At 120 Hz (8.33 ms frames), every recorded RECENTS and HOME stroke still matches Android's verdict. */
    @Test fun endsAsAndroidDoesAt120Hz() {
        val off = strokes.mapNotNull { stroke ->
            val android = stroke.android.groupingBy { it }.eachCount().maxBy { it.value }.key
            if (android != "RECENTS" && android != "HOME") return@mapNotNull null
            val here = (0 until 8).map { named(play(stroke, it.toDouble(), frameMs = 1000 / 120.0)) }
            if (android in here) null else "${stroke.name}: Android ${stroke.android}, here120 ${here.groupingBy { it }.eachCount()}"
        }
        assertTrue(off.joinToString("\n"), off.isEmpty())
    }

    /** Pre-cancel moves fed before taken() keep a straight upward swipe from being misread as sideways. */
    @Test fun preCancelMovesPreventFalseSidewaysOnTaken() {
        val swipe = AndroidsSwipe(DENSITY)
        swipe.down(TouchSample(0, 960f, 1065f))
        swipe.move(TouchSample(10_000_000L, 960f, 1040f))
        swipe.move(TouchSample(20_000_000L, 960f, 1000f))
        swipe.taken()
        assertFalse(swipe.sideways)
        assertFalse(swipe.maySwitch)
    }

    /** Natural 25-40 degree slanted thumb swipes from report-4 (17:02:47-17:02:50) must not be classified as sideways. */
    @Test fun slantedThumbSwipesFromReport4AreNotSideways() {
        val report4 = listOf(
            // (upDp, sideDp, durationMs)
            Triple(183f, 144f, 118L),
            Triple(167f, 87f, 139L),
            Triple(165f, 78f, 193L),
            Triple(147f, 78f, 151L),
            Triple(146f, 81f, 216L),
            Triple(159f, 81f, 173L),
        )
        for ((upDp, sideDp, ms) in report4) {
            val swipe = AndroidsSwipe(DENSITY)
            swipe.down(TouchSample(0, 900f, 1065f))
            val steps = 10
            for (i in 1..steps) {
                val t = ms * 1_000_000L * i / steps
                val frac = i.toFloat() / steps
                swipe.move(TouchSample(t, 900f + sideDp * DENSITY * frac, 1065f - upDp * DENSITY * frac))
                swipe.frame(t + 4_000_000L)
            }
            swipe.up(ms * 1_000_000L + 5_000_000L)
            assertFalse("($upDp up, $sideDp side) should not be sideways", swipe.sideways)
            assertFalse("($upDp up, $sideDp side) should not be maySwitch", swipe.maySwitch)
        }
    }

    /** A swipe past minUp that stops dead still (0.0 dp/ms) before 300 ms still ends in RECENTS, not BACK. */
    @Test fun deadStillHoldPastMinUpEndsInRecents() {
        for ((upDp, sideDp) in listOf(130f to 5f, 150f to 94f, 140f to 109f)) {
            val swipe = AndroidsSwipe(DENSITY)
            swipe.down(TouchSample(0, 900f, 1068f))
            for (i in 1..10) {
                val t = 16_000_000L * i
                val f = i / 10f
                swipe.move(TouchSample(t, 900f + sideDp * DENSITY * f, 1068f - upDp * DENSITY * f))
                swipe.frame(t + 4_000_000L)
            }
            // Hold completely still for 220 ms (under STILL_NS = 300 ms), then lift.
            val end = swipe.up(380_000_000L)
            assertEquals("($upDp up, $sideDp side) dead-still hold should end in RECENTS", AndroidsSwipe.End.RECENTS, end)
            assertFalse("($upDp up, $sideDp side) should not be maySwitch", swipe.maySwitch)
        }
    }

    private companion object {
        const val DENSITY = 369 / 160f
    }
}
