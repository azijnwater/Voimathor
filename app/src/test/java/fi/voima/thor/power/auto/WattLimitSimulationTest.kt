package fi.voima.thor.power.auto

import fi.voima.thor.power.device.FrameWindow
import fi.voima.thor.power.device.RefreshRates
import fi.voima.thor.power.engine.Readings
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.device.PowerMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A whole Auto session against a made-up game that wants 12 W: its draw and frame rate follow the GPU level, and the
 * battery's reading follows the draw with a delay. The watts per level are invented; the timing is what's tested.
 */
@RunWith(RobolectricTestRunner::class)
class WattLimitSimulationTest {
    private val pkg = "com.studio.game"
    private val host = FakeHost().also { it.game = pkg }
    private val io = FakeIo()
    private var settings = PowerSettings(wattLimit = 8, frameShare = FrameShare.HALF, park = false)
    private var clock = 0L
    private val display = object : MainDisplay {
        override fun modesHz() = listOf(60f, 120f)
        override fun currentHz() = 60f
    }
    private val memory = AutoMemory(InMemoryStorage())
    private val runner = AutoRunner(host, io, { settings }, { RefreshRates("60.0", "60.0") }, display, memory, { clock }, frameGenOn = false).also { it.attach() }

    /** Watts at each of the nine GPU levels, and the fps the game reaches there. */
    private var watts = listOf(12.0, 11.0, 9.8, 9.1, 8.3, 7.5, 6.8, 6.2, 5.7)
    private var fps = listOf(60, 57, 52, 47, 42, 37, 32, 27, 22)
    private var busy = 98
    private var known = true
    private var cpuC = 60
    private var gpuC = 60
    private var shown = 0.0
    private val levels = mutableListOf(0)
    private val level get() = levels.last()

    /** Moves of the GPU level since tick [from]. */
    private fun moves(from: Int = 0) = levels.drop(from).zipWithNext().count { (a, b) -> a != b }

    private fun run(seconds: Int) = repeat(seconds) {
        val now = watts[level]
        shown = if (shown == 0.0) now else shown + (now - shown) * 0.6
        val rate = fps[level]
        io.window = { FrameWindow(rate.toLong(), rate.toDouble(), 0) }
        io.gpuBusy = "$busy %"
        host.tick(Readings(cpuC = cpuC, gpuC = gpuC, wholeDrawW = shown.takeIf { known }))
        clock += 1_000
        levels += host.last!!.gpuLevel
    }

    @Test fun aTwelveWattGameSettlesUnderEightWattsAndStaysThere() {
        run(60)
        assertEquals("the fastest level under 8 W", 5, level)
        assertEquals("seconds until it is there: 5, then 7 for each level", 33, levels.indexOf(5))
        assertEquals("one level at a time", listOf(0, 1, 2, 3, 4, 5), levels.distinct())

        val before = levels.lastIndex
        run(600)
        assertEquals("no more moves in ten minutes", 0, moves(before))
        assertEquals("the frame cap stays the target's", 60, host.last!!.frameFps)
    }

    @Test fun aGapBetweenLevelsWiderThanTheMarginSwingsRarely() {
        watts = listOf(12.0, 9.0, 6.0, 5.0, 4.5, 4.0, 3.8, 3.6, 3.4)
        run(60)
        assertEquals(2, level)
        val before = levels.lastIndex
        run(600)
        assertEquals("moves in ten minutes", 9, moves(before))
        assertEquals("seconds of those over the limit", 25, levels.drop(before).count { watts[it] > 8 })
    }

    @Test fun aLighterSceneGetsItsClocksBack() {
        run(60)
        watts = watts.map { it / 2 }
        run(120)
        assertEquals("the target needs the top level, and it draws 6 W now", 0, level)
    }

    @Test fun aShortSpikeChangesNothing() {
        watts = List(9) { 7.0 }
        run(30)
        watts = List(9) { 10.0 }
        run(1)
        watts = List(9) { 7.0 }
        run(30)
        assertEquals(0, moves())
    }

    @Test fun withoutAReadingAutoRunsAsWithNoLimit() {
        known = false
        run(120)
        assertEquals(0, moves())
    }

    @Test fun aMissedReadingChangesNothingAndALongGapEndsTheLimit() {
        run(60)
        known = false
        run(5)
        known = true
        run(20)
        assertEquals("five seconds without a reading keep the level", 5, level)

        // On the charger there is no reading at all.
        known = false
        run(60)
        assertEquals(0, level)
        known = true
        shown = 0.0
        run(60)
        assertEquals("back on battery", 5, level)
    }

    @Test fun theLimitNeverRaisesAHotGpu() {
        run(60)
        watts = watts.map { it / 2 }
        cpuC = 92
        gpuC = 92
        run(120)
        assertEquals(5, level)
    }

    @Test fun aLoadingScreenDoesNotGoOverTheLimit() {
        run(60)
        fps = List(9) { 0 }
        run(15)
        assertEquals(5, level)
    }

    @Test fun changingTheLimitWorksInARunningSession() {
        run(60)
        settings = settings.copy(wattLimit = 0)
        run(60)
        assertEquals(0, level)
        settings = settings.copy(wattLimit = 10)
        run(60)
        assertEquals(2, level)
    }

    @Test fun aGamesOwnLimitWins() {
        fun own(watts: Int) = settings.copy(perGame = true, games = mapOf(pkg to GameSettings(pkg, mode = GameMode.Of(PowerMode.AUTO), share = FrameShare.HALF, wattLimit = watts)))
        settings = own(0)
        run(60)
        assertEquals(0, moves())
        settings = own(10)
        run(60)
        assertEquals(2, level)
    }

    /** Frames missed because of the limit say nothing about the level the game holds without it. */
    @Test fun theLimitDoesNotSpoilWhatAutoRemembers() {
        memory.remember(pkg, 60, 1)
        fps = listOf(60, 40, 40, 40, 40, 40, 40, 40, 40)
        run(60)
        assertEquals(1, memory.level(pkg, 60))
    }

    @Test fun aGameUnderTheLimitIsLeftToAuto() {
        fps = List(9) { 60 }
        busy = 50
        watts = watts.map { it / 2 }
        run(12)
        val limited = levels.toList()
        settings = settings.copy(wattLimit = 0)
        host.game = null
        host.tick()
        host.game = pkg
        levels.clear()
        levels += 0
        run(12)
        assertEquals(levels.toList(), limited)
    }
}
