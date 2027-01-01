package fi.voima.thor.power.auto

import fi.voima.thor.power.store.Priority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoControllerTest {
    private fun sample(fps: Double = 60.0, late: Long = 0, busy: Int = 50, core: Int = 50, cpuC: Int? = 60, gpuC: Int? = 60, thermal: Int = 0) =
        AutoSample(fps, late, true, busy, core, cpuC, gpuC, thermal)

    private val idle = AutoSample(0.0, 0, false, 0, 0)

    private fun controller(priority: Priority = Priority.EFFICIENT, park: Boolean = false, start: Int = 0, fromMemory: Boolean = false) =
        AutoController(8, 60, priority, park, start, fromMemory)

    private fun AutoController.run(n: Int, s: AutoSample): AutoStep {
        var last = status
        repeat(n) { last = step(s) }
        return last
    }

    @Test fun aGameUnderItsTargetGetsTheGpuFloorUntilItKeepsUp() {
        val c = controller()
        val slow = sample(fps = 29.0, busy = 70, cpuC = 94)
        assertFalse(c.run(4, slow).holdFloor)
        assertTrue("also on a hot processor, where nothing else is left to try", c.step(slow).holdFloor)
        assertTrue(c.run(120, slow).holdFloor)
        assertTrue("a moment on target isn't enough", c.run(29, sample()).holdFloor)
        assertFalse(c.step(sample()).holdFloor)
    }

    @Test fun aHotProcessorDoesNotKeepAHeavyGameAtTheLevelOfItsMenu() {
        val c = controller()
        val menu = c.run(120, sample(busy = 20)).gpuLevel
        assertTrue(menu > 5)
        val heavy = sample(fps = 45.0, busy = 99, cpuC = 95, gpuC = 80)
        assertEquals(menu - 1, c.run(2, heavy).gpuLevel)
        assertEquals(0, c.run(30, heavy).gpuLevel)
        val hotGpu = controller(start = 5)
        assertEquals("the GPU's own heat still holds", 5, hotGpu.run(30, sample(fps = 45.0, busy = 99, cpuC = 95, gpuC = 91)).gpuLevel)
        val keepsUp = controller(start = 5)
        assertEquals("on target nothing changes", 5, keepsUp.run(30, sample(busy = 99, cpuC = 95)).gpuLevel)
    }

    /** Nothing says it is cool, so the processor's heat counts for it. */
    @Test fun aGpuThatCannotBeReadIsAsHotAsTheProcessor() {
        val unknown = sample(fps = 45.0, busy = 99, cpuC = 90, gpuC = null)
        val hot = controller(start = 5).run(30, unknown)
        assertEquals(5, hot.gpuLevel)
        assertFalse(hot.holdFloor)
        val c = fast()
        c.jump()
        assertTrue(c.jump().holdForJumps)
        assertFalse(c.step(sample(fps = 120.0, cpuC = 90, gpuC = null)).holdForJumps)
        assertTrue("a cool processor stops nothing", controller().run(5, unknown.copy(cpuC = 89)).holdFloor)
    }

    @Test fun aGameThatKeepsItsOwnRateLosesTheGpuFloor() {
        val c = controller()
        val own = sample(fps = 30.0, busy = 30)
        assertTrue(c.run(5, own).holdFloor)
        assertFalse("the GPU idles at it", c.run(5, own).holdFloor)
        assertFalse("and it isn't tried again for 2 minutes", c.run(100, own).holdFloor)
    }

    @Test fun aHotGpuAndAMenuGetNoGpuFloor() {
        assertFalse(controller().run(20, sample(fps = 29.0, busy = 70, gpuC = 90)).holdFloor)
        val c = controller()
        assertTrue(c.run(5, sample(fps = 29.0, busy = 70)).holdFloor)
        assertFalse(c.step(idle).holdFloor)
    }

    private fun fast(fps: Int = 120) = AutoController(8, fps, Priority.EFFICIENT, park = false, jumpLevel = 4)

    /** 6 light seconds and then a jump to a heavier 2. */
    private fun AutoController.jump(fps: Double = 120.0): AutoStep {
        run(6, sample(fps = fps, busy = 30))
        step(sample(fps = fps, late = 2, busy = 60))
        return step(sample(fps = fps, busy = 60))
    }

    @Test fun aFastGameWhoseLoadJumpsKeepsTheGpuReady() {
        val c = fast()
        assertEquals("a light game goes to the slowest level", 8, c.run(120, sample(fps = 120.0, busy = 20)).gpuLevel)
        assertFalse("one jump can be a new scene", c.jump().holdForJumps)
        val held = c.jump()
        assertTrue(held.holdForJumps)
        assertTrue("and Auto's own level isn't slower either", held.gpuLevel <= 4)
        assertTrue(c.run(250, sample(fps = 120.0, busy = 20)).let { it.holdForJumps && it.gpuLevel <= 4 })
        val after = c.run(100, sample(fps = 120.0, busy = 20))
        assertFalse(after.holdForJumps)
        assertEquals("then it saves power again", 8, after.gpuLevel)
        c.jump()
        c.jump()
        assertTrue("a game that jumps again keeps it twice as long", c.run(550, sample(fps = 120.0, busy = 20)).holdForJumps)
    }

    @Test fun aLevelThatGaveABetterRateStaysWhileJumpsHoldTheGpu() {
        val c = AutoController(7, 120, Priority.EFFICIENT, park = false, startLevel = 7, jumpLevel = 4)
        fun heavy(seconds: Int) = repeat(seconds) {
            c.step(sample(fps = if (c.level <= 3) 80.0 else if (c.level == 4) 70.0 else 50.0, busy = if (c.level == 7) 85 else 50))
        }
        heavy(20)
        assertEquals(3, c.level)
        // A light scene with a hot processor, whose load jumps. The check of the kept level comes due in it.
        repeat(140) { c.step(sample(fps = 120.0, busy = 50, cpuC = 92, late = if (it % 4 == 3) 2 else 0)) }
        assertTrue(c.status.holdForJumps)
        assertEquals(3, c.level)
        heavy(60)
        assertEquals(3, c.level)
    }

    @Test fun aGameKnownToJumpIsReadyFromTheStartUntilItNoLongerDoes() {
        val c = AutoController(8, 120, Priority.EFFICIENT, park = false, startLevel = 8, jumpLevel = 4, loadJumps = true)
        val first = c.step(sample(fps = 120.0, busy = 20))
        assertTrue(first.holdForJumps && first.gpuLevel <= 4)
        assertFalse("looks again after 20 minutes", c.run(20 * 60, sample(fps = 120.0, busy = 20)).holdForJumps)
        assertEquals(true, c.loadJumps)
        c.run(20 * 60, sample(fps = 120.0, busy = 20))
        assertEquals(false, c.loadJumps)
    }

    @Test fun whetherTheLoadJumpsIsOnlyKnownOfAFastGame() {
        val c = fast()
        assertEquals(false, c.loadJumps)
        c.jump()
        c.jump()
        assertEquals(true, c.loadJumps)
        c.retarget(60)
        assertNull(c.apply { step(sample()) }.loadJumps)
        c.retarget(120)
        assertTrue(c.step(sample(fps = 120.0)).holdForJumps)
    }

    @Test fun jumpsDoNotHoldAHotGpuOrASlowerGame() {
        val slow = fast(60)
        repeat(5) { assertFalse(slow.jump(60.0).holdForJumps) }
        val c = fast()
        c.jump()
        assertTrue(c.jump().holdForJumps)
        assertFalse(c.step(sample(fps = 120.0, gpuC = 90)).holdForJumps)
        assertTrue("back once it cooled down", c.step(sample(fps = 120.0)).holdForJumps)
        c.retarget(60)
        assertFalse(c.step(sample()).holdForJumps)
    }

    @Test fun lowersOneLevelAfterEachPrioritysSteadyTime() {
        for ((p, steady) in listOf(Priority.EFFICIENT to 5, Priority.BALANCED to 8, Priority.SMOOTH to 12)) {
            val c = controller(p)
            assertEquals("$p", 0, c.run(steady - 1, sample()).gpuLevel)
            assertEquals("$p", 1, c.step(sample()).gpuLevel)
        }
    }

    @Test fun lowersOnlyWhileTheGpuIsUnderThePrioritysLimit() {
        assertEquals(0, controller(Priority.EFFICIENT).run(30, sample(busy = 85)).gpuLevel)
        assertEquals(1, controller(Priority.EFFICIENT).run(5, sample(busy = 84)).gpuLevel)
        assertEquals(0, controller(Priority.BALANCED).run(30, sample(busy = 80)).gpuLevel)
        assertEquals(0, controller(Priority.SMOOTH).run(30, sample(busy = 70)).gpuLevel)
        assertEquals(1, controller(Priority.SMOOTH).run(12, sample(busy = 69)).gpuLevel)
    }

    @Test fun oneUnderTargetStillCountsAsOnTarget() {
        assertEquals(1, controller().run(5, sample(fps = 59.0)).gpuLevel)
        assertEquals(0, controller().run(30, sample(fps = 58.9)).gpuLevel)
    }

    @Test fun lateAllowanceIsPerTenTicksAndPerPriority() {
        val efficient = controller(start = 3)
        assertEquals(3, efficient.run(3, sample(late = 1, busy = 95)).gpuLevel)
        assertEquals("the 4th late in 10 ticks is over 3", 2, efficient.step(sample(late = 1, busy = 95)).gpuLevel)

        val smooth = controller(Priority.SMOOTH, start = 3)
        assertEquals(3, smooth.step(sample(late = 1, busy = 95)).gpuLevel)
        assertEquals(2, smooth.step(sample(late = 1, busy = 95)).gpuLevel)

        val spread = controller(start = 3)
        repeat(30) { i -> spread.step(sample(late = if (i % 4 == 0) 1 else 0, busy = 95)) }
        assertEquals("3 lates within any 10 ticks stay allowed", 3, spread.level)
    }

    @Test fun watchesFiveTicksThenLowersAgain() {
        val c = controller()
        c.run(5, sample())
        assertEquals(1, c.run(5, sample()).gpuLevel)
        assertEquals(2, c.step(sample()).gpuLevel)
    }

    @Test fun undoesALoweringThatDropsFramesAndBansThatLevelForTwoMinutes() {
        val c = controller()
        c.run(5, sample())
        assertEquals(1, c.level)
        assertEquals(0, c.step(sample(fps = 57.0)).gpuLevel)
        assertEquals("tick 125 is still inside the ban", 0, c.run(119, sample()).gpuLevel)
        assertEquals("the ban ends at tick 126", 1, c.step(sample()).gpuLevel)
    }

    @Test fun undoesALoweringThatMakesLateFrames() {
        val c = controller()
        c.run(5, sample())
        assertEquals(0, c.step(sample(late = 4)).gpuLevel)
    }

    @Test fun aSmallDipDuringTheWatchIsNoUndo() {
        val c = controller()
        c.run(5, sample())
        assertEquals(1, c.step(sample(fps = 58.0)).gpuLevel)
    }

    @Test fun raisesAfterTwoTicksFarUnderTargetWhileTheGpuIsBusy() {
        val c = controller(start = 3)
        assertEquals(3, c.step(sample(fps = 50.0, busy = 95)).gpuLevel)
        assertEquals(2, c.step(sample(fps = 50.0, busy = 95)).gpuLevel)
        assertEquals(2, c.step(sample(fps = 50.0, busy = 95)).gpuLevel)
        assertEquals(1, c.step(sample(fps = 50.0, busy = 90)).gpuLevel)
    }

    @Test fun holdsWhenUnderTargetWithAnIdleGpu() {
        assertEquals(3, controller(start = 3).run(20, sample(fps = 40.0, busy = 89)).gpuLevel)
        assertEquals(3, controller(start = 3).run(20, sample(late = 5, busy = 60)).gpuLevel)
    }

    @Test fun holdsAtTheTop() {
        assertEquals(0, controller().run(20, sample(fps = 30.0, busy = 100)).gpuLevel)
    }

    @Test fun notRenderingHoldsThenGoesToTheTopAfterTenTicks() {
        val c = controller(start = 4)
        val held = c.run(9, idle)
        assertEquals(4, held.gpuLevel)
        assertTrue(held.notRendering)
        assertEquals(0, c.step(idle).gpuLevel)
        assertFalse(c.step(sample()).notRendering)
    }

    @Test fun heatHoldsTheLevelAndShowsCooling() {
        val critical = controller(start = 3)
        val s = critical.run(5, sample(fps = 40.0, busy = 99, thermal = 4))
        assertEquals(3, s.gpuLevel)
        assertTrue(s.cooling)

        assertEquals(3, controller(start = 3).run(20, sample(gpuC = 90)).gpuLevel)
        assertEquals(3, controller(start = 3).run(20, sample(cpuC = 95)).gpuLevel)
        assertEquals(3, controller(start = 3).run(20, sample(fps = 40.0, busy = 99, gpuC = 90)).gpuLevel)
        assertEquals("severe (3) is not the heat rule", 4, controller(start = 3).run(5, sample(thermal = 3)).gpuLevel)
    }

    @Test fun aNewTargetResetsSteadyTime() {
        val c = controller()
        c.run(4, sample())
        c.retarget(30)
        assertEquals(0, c.step(sample(fps = 30.0)).gpuLevel)
        assertEquals(1, c.run(4, sample(fps = 30.0)).gpuLevel)
    }

    @Test fun aNewTargetClearsTheBans() {
        val c = controller()
        c.run(5, sample())
        c.step(sample(fps = 50.0))
        assertEquals(0, c.level)
        c.retarget(30)
        assertEquals(1, c.run(5, sample(fps = 30.0)).gpuLevel)
    }

    @Test fun parksAfterTwentyTicksOnTarget() {
        val c = controller(park = true)
        assertFalse(c.run(19, sample(busy = 86)).park)
        assertTrue(c.step(sample(busy = 86)).park)
    }

    @Test fun doesNotParkWithABusyCoreOrWithParkOff() {
        assertFalse(controller(park = true).run(40, sample(busy = 86, core = 90)).park)
        assertFalse(controller(park = false).run(40, sample(busy = 86)).park)
    }

    @Test fun lowersAndParksTogether() {
        val c = controller(park = true)
        val s = c.run(20, sample())
        assertTrue(s.park)
        assertTrue(s.gpuLevel > 0)
    }

    @Test fun unparksOnAMissNotRenderingHeatOrParkOff() {
        val misses = listOf(sample(late = 4, busy = 86), idle, sample(busy = 86, thermal = 4))
        for (miss in misses) {
            val c = controller(park = true)
            c.run(20, sample(busy = 86))
            assertFalse("$miss", c.step(miss).park)
        }
        val farUnder = controller(park = true)
        farUnder.run(20, sample(busy = 86))
        assertTrue("one tick far under is not yet a miss", farUnder.step(sample(fps = 50.0, busy = 86)).park)
        assertFalse(farUnder.step(sample(fps = 50.0, busy = 86)).park)

        val off = controller(park = true)
        off.run(20, sample(busy = 86))
        off.setPark(false)
        assertFalse(off.parked)
        assertFalse(off.run(30, sample(busy = 86)).park)
    }

    @Test fun parkingThatHurtsIsBannedForTwoFourEightThenSixteenMinutes() {
        val c = controller(park = true)
        c.run(20, sample(busy = 86))
        val gaps = (1..5).map {
            assertTrue(c.parked)
            c.step(sample(late = 4, busy = 86))
            var n = 0
            while (!c.parked) {
                c.step(sample(busy = 86))
                n++
            }
            n
        }
        assertEquals(listOf(120, 240, 480, 960, 960), gaps)
    }

    @Test fun unparkingForHeatOrPausesIsNoHurt() {
        val c = controller(park = true)
        c.run(20, sample(busy = 86))
        c.step(idle)
        assertFalse(c.parked)
        assertTrue(c.run(20, sample(busy = 86)).park)
    }

    @Test fun aMissLaterThanThirtySecondsAfterParkingIsNoHurt() {
        val c = controller(park = true)
        c.run(20, sample(busy = 86))
        c.run(31, sample(busy = 86))
        c.step(sample(late = 4, busy = 86))
        assertFalse(c.parked)
        assertTrue("parks again once 20 on-target ticks pass", c.run(29, sample(busy = 86)).park)
    }

    @Test fun remembersTheSlowestLevelHeldForSixtyTicks() {
        val c = controller(start = 3)
        c.run(59, sample(busy = 86))
        assertEquals(emptyMap<Int, Int>(), c.lowestHeld)
        c.step(sample(busy = 86))
        assertEquals(mapOf(60 to 3), c.lowestHeld)
    }

    @Test fun aMissInTheFirstTenTicksSaysTheRememberedLevelWasWrong() {
        val early = controller(start = 3, fromMemory = true)
        early.run(9, sample(busy = 86))
        early.step(sample(late = 4, busy = 86))
        assertTrue(early.memoryMissed)

        val late = controller(start = 3, fromMemory = true)
        late.run(10, sample(busy = 86))
        late.step(sample(late = 4, busy = 86))
        assertFalse(late.memoryMissed)

        val fresh = controller(start = 3)
        fresh.step(sample(late = 4, busy = 86))
        assertFalse(fresh.memoryMissed)
    }

    // ---- Frame generation ----

    private fun fg(fps: Double = 60.0, late: Long = 0, repeats: Long = 0, real: Double = 30.0, busy: Int = 50) =
        AutoSample(fps, late, true, busy, 50, 60, 60, repeats = repeats, frameGen = 2, realFps = real)

    @Test fun withFrameGenerationAFewOneRefreshRepeatsDoNotHoldTheGpuUp() {
        assertEquals("its pacing jitter isn't a miss", 1, controller().run(5, fg(late = 1, repeats = 1)).gpuLevel)
        assertEquals(1, controller().run(5, fg(late = 2, repeats = 2)).gpuLevel)
        val plain = AutoSample(60.0, 1, true, 50, 50, 60, 60, repeats = 1)
        assertEquals("the same repeats without it still count", 0, controller().run(30, plain).gpuLevel)
    }

    @Test fun withFrameGenerationRunsOfRepeatsAndLongGapsStillCount() {
        val runs = controller(start = 3)
        runs.step(fg(late = 3, repeats = 3, busy = 95))
        assertEquals("three repeats a second are more than jitter", 2, runs.step(fg(late = 3, repeats = 3, busy = 95)).gpuLevel)
        val long = controller(start = 3)
        repeat(3) { long.step(fg(late = 2, repeats = 1, busy = 95)) }
        assertEquals("a gap longer than one refresh counts", 2, long.step(fg(late = 2, repeats = 1, busy = 95)).gpuLevel)
    }

    @Test fun withFrameGenerationTheRealRateFallingShortIsAMiss() {
        val c = controller(start = 3)
        c.step(fg(real = 25.0, busy = 95))
        assertEquals("25 rendered times 2 is under 60", 2, c.step(fg(real = 25.0, busy = 95)).gpuLevel)
        assertEquals("29.5 rendered times 2 is on target", 1, controller().run(5, fg(real = 29.5)).gpuLevel)
        // A short rendered rate must not also count as on-target (which would lower GPU / park big core when idle).
        val idleGpu = controller(park = true)
        val after = idleGpu.run(25, fg(fps = 60.0, real = 25.0, busy = 50))
        assertEquals("short real rate never lowers GPU", 0, after.gpuLevel)
        assertFalse("short real rate never parks big core", after.park)
    }
}
