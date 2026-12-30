package fi.voima.thor.power.auto

import fi.voima.thor.power.store.Priority
import kotlin.math.ceil
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Auto against a made-up game that waits for the screen: a frame that takes a little longer than one refresh is shown for two,
 * so the rate halves and the GPU rests half of the time. The clocks are the Thor's own; the work of a frame is invented.
 */
class AutoHalfRateTest {
    private val mhz = listOf(680, 615, 550, 475, 401, 348, 295, 220)

    /** [gpuMs] is the GPU's part of a frame at 220 MHz, [cpuMs] the rest of the game's, and [lock] its own frame rate. */
    private class Game(var gpuMs: Double, var cpuMs: Double = 8.0, var lock: Int = 60, var waits: Boolean = true, val screenHz: Int = 60)

    private val levels = mutableListOf<Int>()
    private val rates = mutableListOf<Double>()

    private fun AutoController.play(game: Game, seconds: Int) = repeat(seconds) {
        val gpu = game.gpuMs * 220 / mhz[level]
        val frame = maxOf(gpu, game.cpuMs, 1000.0 / game.lock)
        val period = if (game.waits) ceil(frame * game.screenHz / 1000 - 0.001) * 1000 / game.screenHz else frame
        val fps = 1000 / period
        step(AutoSample(fps, late = if (fps < 59) fps.toLong() else 0, rendering = true, gpuBusy = (100 * gpu / period).toInt(), busiestCore = 50, cpuC = 60, gpuC = 60))
        levels += level
        rates += fps
    }

    private fun auto(start: Int) = AutoController(mhz.lastIndex, 60, Priority.EFFICIENT, park = false, startLevel = start)

    private fun seconds(from: Int = 0, test: (Double) -> Boolean) = rates.drop(from).count(test)

    @Test fun aGameThatJustMissesTheScreenGetsItsRateBack() {
        val auto = auto(start = 7)
        auto.play(Game(gpuMs = 18.3), 1)
        assertEquals("half the rate, and the GPU seems to have time left", 30.0, rates.last(), 0.1)
        auto.play(Game(gpuMs = 18.3), 600)
        assertTrue("${seconds { it < 59 }} s too slow, at ${levels.last()}", seconds { it < 59 } <= 15)
        assertEquals("and no faster than it needs", 6, levels.last())
    }

    @Test fun soDoesOneOnA120HzScreenWhereItFallsTo40() {
        val auto = auto(start = 7)
        auto.play(Game(gpuMs = 18.3, screenHz = 120), 600)
        assertEquals(40.0, rates.first(), 0.1)
        assertTrue("${seconds { it < 59 }} s too slow", seconds { it < 59 } <= 15)
        assertEquals(6, levels.last())
    }

    @Test fun aLevelThatHalvesTheRateIsTriedLessAndLessOften() {
        val auto = auto(start = 7)
        auto.play(Game(gpuMs = 18.3), 7200)
        assertTrue("${seconds { it < 59 }} s too slow in two hours", seconds { it < 59 } <= 25)
        assertEquals(mapOf(60 to 6), auto.lowestHeld)
        assertEquals("level 7 isn't remembered", mapOf(60 to 7), auto.tooSlow)
    }

    @Test fun aHeavierSceneGetsAFasterLevelAndGivesItBack() {
        val auto = auto(start = 5)
        val game = Game(gpuMs = 15.0)
        auto.play(game, 120)
        assertEquals(7, levels.last())
        game.gpuMs = 28.0
        val heavy = rates.size
        auto.play(game, 300)
        assertTrue("${seconds(heavy) { it < 59 }} s too slow", seconds(heavy) { it < 59 } <= 15)
        val light = rates.size
        game.gpuMs = 15.0
        auto.play(game, 1200)
        assertEquals("lower again once the scene is light", 7, levels.last())
        assertEquals("without losing a frame", 0, seconds(light) { it < 59 })
    }

    @Test fun aGameTheProcessorHoldsBackIsNotLeftAtAFasterLevel() {
        // 45 fps with the GPU half busy, and 30 fps when it waits for the screen.
        for (waits in listOf(false, true)) {
            levels.clear()
            val auto = auto(start = 5)
            auto.play(Game(gpuMs = 14.0, cpuMs = 22.0, waits = waits), 3600)
            assertTrue("faster than before for ${levels.count { it < 5 }} s of an hour", levels.count { it < 5 } <= 40)
            assertTrue("ends at ${levels.last()}", levels.last() >= 5)
        }
    }

    @Test fun aRateThatWandersDoesNotCreepUpTheLevels() {
        val auto = auto(start = 5)
        val chance = Random(7)
        val game = Game(gpuMs = 14.0, waits = false)
        repeat(7200) {
            if (it % 5 == 0) game.cpuMs = 20.0 + chance.nextDouble() * 9
            auto.play(game, 1)
        }
        val faster = levels.count { it < 5 }
        assertTrue("faster than before for $faster s of two hours", faster <= 7200 / 20)
        assertTrue("ends at ${levels.last()}", levels.last() >= 5)
    }

    @Test fun aGameLockedTo30GoesToALowLevelInsteadOfAHighOne() {
        for (start in listOf(0, 3, 7)) {
            levels.clear()
            rates.clear()
            val auto = auto(start)
            auto.play(Game(gpuMs = 14.0, lock = 30), 1800)
            assertEquals("never slower than its own rate", 0, seconds { it < 29 })
            assertTrue("from $start it ends at ${levels.last()}", levels.last() >= 6)
        }
    }

    @Test fun aLockedGameThatGoesTo60GetsIt() {
        val auto = auto(start = 0)
        val game = Game(gpuMs = 14.0, lock = 30)
        auto.play(game, 600)
        val from = rates.size
        game.lock = 60
        game.gpuMs = 20.0
        auto.play(game, 120)
        assertTrue("${seconds(from) { it < 59 }} s too slow", seconds(from) { it < 59 } <= 12)
    }

    @Test fun loadingAndHeatEndATry() {
        for (stop in listOf(
            AutoSample(0.0, 0, false, 0, 0),
            AutoSample(30.0, 30, true, 55, 50, cpuC = 92, gpuC = 60),
        )) {
            val auto = auto(start = 7)
            auto.play(Game(gpuMs = 18.3), 4)
            assertTrue("a try runs", auto.level < 7)
            assertEquals("the old level stands", 7, auto.step(stop).gpuLevel)
        }
    }
}
