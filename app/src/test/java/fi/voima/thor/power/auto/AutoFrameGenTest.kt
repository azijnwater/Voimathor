package fi.voima.thor.power.auto

import fi.voima.thor.power.device.BufferFates
import fi.voima.thor.power.device.Bursts
import fi.voima.thor.power.device.FrameProbe
import fi.voima.thor.power.device.FrameRead
import fi.voima.thor.power.device.FrameWindow
import fi.voima.thor.power.device.OverlayLayer
import fi.voima.thor.power.device.RefreshRates
import fi.voima.thor.power.engine.Readings
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.PowerSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.math.roundToInt

/** Whole Auto sessions with a game that generates frames: what it renders depends on the GPU level Auto picks. */
@RunWith(RobolectricTestRunner::class)
class AutoFrameGenTest {
    private val pkg = "com.studio.game"
    private val host = FakeHost().also { it.game = pkg }
    private val io = FakeIo()
    private var hz = 120
    private var settings = PowerSettings(park = false)
    private var clock = 0L
    private val memory = AutoMemory(InMemoryStorage())
    private val display = object : MainDisplay {
        override fun modesHz() = listOf(60f, 120f)
        override fun currentHz() = hz.toFloat()
    }
    private val runner = AutoRunner(host, io, { settings }, { RefreshRates("$hz.0", "$hz.0") }, display, memory, { clock }, frameGenOn = true)
        .also { it.attach() }

    /** Frames the game could render itself per second at each of the nine GPU levels. */
    private var reach = listOf(70, 64, 58, 52, 46, 40, 32, 24, 16)

    /** The game's own cap, and how many frames each rendered one becomes. */
    private var ownCap = 40
    private var multiplier = 3
    private var overlay = false
    private var repeats = 0L

    private val levels = mutableListOf(0)
    private val level get() = levels.last()
    private val rendered get() = minOf(ownCap, reach[level]).let { if (waits) 120 / ((120 + it - 1) / it) else it }

    /** The game waits for the screen: a frame that takes a little too long waits a whole refresh, and the GPU rests. */
    private var waits = false

    private fun run(seconds: Int) = repeat(seconds) {
        val real = rendered
        val out = real * multiplier
        val shown = minOf(out, hz)
        io.gpuBusy = "${(real * 100.0 / reach[level]).roundToInt().coerceAtMost(99)} %"
        io.read = { _, probed ->
            if (overlay) {
                FrameRead(
                    FrameWindow(real.toLong(), real.toDouble(), 0),
                    FrameProbe(BufferFates(real, 0), Bursts(real, real), OverlayLayer("com.fg.overlay/Overlay#9", shown.toDouble())).takeIf { probed },
                    FrameWindow(shown.toLong(), shown.toDouble(), 0),
                )
            } else {
                val probe = FrameProbe(BufferFates(shown, out - shown), Bursts(out, real), null)
                FrameRead(FrameWindow(shown.toLong(), shown.toDouble(), repeats, repeats), probe.takeIf { probed })
            }
        }
        host.tick(Readings(cpuC = 60, gpuC = 60))
        clock += 1_000
        levels += host.last!!.gpuLevel
    }

    private fun target(share: FrameShare) {
        settings = settings.copy(frameShare = share)
    }

    @Test fun aTargetOf40KeepsTheGamesOwn40FramesWith3x() {
        target(FrameShare.THIRD)
        waits = true
        reach = listOf(80, 72, 60, 53, 48, 37, 29, 23, 16)
        run(300)
        assertEquals("the game's own frames, 120 shown", 40, rendered)
        assertTrue("and the GPU still slows down as far as it can, but was at $level", level in 3..5)
        assertNull("no cap: it would drop generated frames", host.last!!.frameFps)
        val from = levels.lastIndex
        run(600)
        val short = levels.drop(from).count { reach[it] < 38 }
        assertTrue("$short of 600 seconds under the target", short < 30)
    }

    @Test fun theTargetRowSaysWhatIsCounted() {
        target(FrameShare.THIRD)
        run(5)
        assertEquals("Frame generation is on: the target counts the game's own frames.", FrameGenText.note(runner.status.value))
        assertNull(FrameGenText.note(runner.status.value!!.copy(frameGen = null)))
    }

    @Test fun aSlowLevelLearnedBeforeIsLeftAndForgotten() {
        target(FrameShare.THIRD)
        memory.remember(pkg, 40, 8)
        run(120)
        assertEquals(40, rendered)
        host.game = null
        host.tick()
        assertTrue("remembered ${memory.level(pkg, 40)}", (memory.level(pkg, 40) ?: 0) <= 5)
    }

    @Test fun jitterOfGeneratedFramesDoesNotKeepTheGpuFast() {
        target(FrameShare.THIRD)
        repeats = 4
        run(300)
        assertTrue("at level $level", level >= 3)
        assertEquals(40, rendered)
    }

    @Test fun aGameLockedTo30With2xDoesNotRunAtFullSpeedForATargetOf60() {
        target(FrameShare.HALF)
        ownCap = 30
        multiplier = 2
        run(300)
        assertTrue("at level $level", level >= 5)
        assertEquals(30, rendered)
        val from = levels.lastIndex
        run(3_600)
        val fast = levels.drop(from).count { it <= 1 }
        assertTrue("$fast of 3600 seconds near full speed", fast < 200)
        assertTrue("never under the 60 shown for long", levels.drop(from).count { reach[it] < 28 } < 200)
    }

    @Test fun aGameThatOnlyReaches40With2xGoesBackToTheLevelThatShows60() {
        target(FrameShare.HALF)
        memory.remember(pkg, 60, 5)
        reach = listOf(40, 38, 36, 34, 32, 30, 26, 22, 16)
        ownCap = 120
        multiplier = 2
        run(3_600)
        assertTrue("at level $level", level >= 4)
        assertTrue(rendered >= 29)
        val fast = levels.count { it <= 1 }
        assertTrue("$fast of 3600 seconds near full speed", fast < 200)
    }

    @Test fun aGameThatReaches60With2xKeepsItsOwn60() {
        target(FrameShare.HALF)
        ownCap = 60
        multiplier = 2
        run(300)
        assertTrue("rendered $rendered", rendered >= 58)
    }

    @Test fun theOwn60ComesBackAfterAnOpeningLockedTo30() {
        target(FrameShare.HALF)
        ownCap = 30
        multiplier = 2
        run(120)
        ownCap = 60
        run(240)
        assertTrue("rendered $rendered", rendered >= 58)
    }

    @Test fun aLongCutsceneAt30KeepsAGameThatHeld60AtItsOwnFrames() {
        target(FrameShare.HALF)
        ownCap = 60
        multiplier = 2
        run(200)
        ownCap = 30
        run(60)
        ownCap = 60
        run(40)
        assertTrue("rendered $rendered", rendered >= 58)
    }

    @Test fun whereTheScreenCannotShowTheTargetTimesTheMultiplierItHoldsWhatTheScreenCan() {
        target(FrameShare.HALF)
        multiplier = 3
        run(300)
        assertEquals("60 x 3 doesn't fit 120, 40 x 3 does", 40, rendered)
    }

    @Test fun aTargetOf60On60HzStaysTheShownRate() {
        hz = 60
        target(FrameShare.HALF)
        ownCap = 30
        multiplier = 2
        run(300)
        assertTrue("at level $level", level in 5..6)
        assertTrue(rendered >= 29)
        assertEquals(60, host.last!!.frameFps)
        assertFalse(runner.status.value!!.capLifted)
    }

    @Test fun anotherAppsOverlayCountsTheGamesOwnFramesToo() {
        target(FrameShare.THIRD)
        overlay = true
        run(300)
        assertEquals(40, rendered)
        assertEquals("the cap is the game's own rate", 40, host.last!!.frameFps)
        assertEquals("late against its own 40", 40, io.frameCalls.last().second)
    }
}
