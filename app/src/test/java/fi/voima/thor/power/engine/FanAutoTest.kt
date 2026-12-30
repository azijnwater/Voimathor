package fi.voima.thor.power.engine

import fi.voima.thor.power.store.FanPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class AutoTierPickerTest {
    private fun sig(
        drawW: Double? = 2.5,
        socC: Double? = 45.0,
        gpuBusy: Int? = 5,
        gaming: Boolean = false,
        docked: Boolean = false,
    ) = AutoSignals(gaming, drawW, gpuBusy, socC, docked)

    private fun AutoTierPicker.run(s: AutoSignals, seconds: Int): AutoTier {
        var t = update(s)
        repeat(seconds - 1) { t = update(s) }
        return t
    }

    @Test fun firstReadingPicksItsTierAtOnce() {
        assertEquals(AutoTier.QUIET, AutoTierPicker().update(sig()))
        assertEquals(AutoTier.BALANCED, AutoTierPicker().update(sig(drawW = 5.5)))
        assertEquals(AutoTier.PERFORMANCE, AutoTierPicker().update(sig(drawW = 13.0)))
    }

    @Test fun menusAndLightRetroStayQuiet() {
        val p = AutoTierPicker()
        // Home screen, then a 2D retro game at ~3 W: Quiet throughout.
        assertEquals(AutoTier.QUIET, p.run(sig(drawW = 2.0), 10))
        assertEquals(AutoTier.QUIET, p.run(sig(drawW = 3.0, gaming = true, socC = 50.0, gpuBusy = 20), 60))
    }

    @Test fun normalGamingRunsBalancedAndHeavy3dRunsPerformance() {
        val p = AutoTierPicker()
        p.update(sig())
        assertEquals(AutoTier.QUIET, p.run(sig(drawW = 6.5, gaming = true), 1))
        assertEquals(AutoTier.BALANCED, p.run(sig(drawW = 6.5, gaming = true), AutoTierPicker.RISE_S + 4))
        // Heavy sustained ~13.5 W load: the smoothed draw passes 13 W after 8 s, then RISE_S seconds raise the tier.
        assertEquals(AutoTier.PERFORMANCE, p.run(sig(drawW = 13.5, gaming = true, socC = 70.0), AutoTierPicker.RISE_S + 8))
    }

    @Test fun handheldRacitStaysBalanced() {
        // RACIT as measured on 2026-12-14: 10.8 W, GPU pegged, hottest core 94 C. Stock Smart ran 66-67 % here.
        val p = AutoTierPicker()
        assertEquals(AutoTier.BALANCED, p.run(sig(drawW = 10.8, gaming = true, socC = 94.0, gpuBusy = 99), 600))
    }

    @Test fun hotSocOrBusyGpuAloneRaisesTheTierEvenWhileCharging() {
        val p = AutoTierPicker()
        p.update(sig(drawW = null))
        assertEquals(AutoTier.PERFORMANCE, p.run(sig(drawW = null, socC = 97.0), AutoTierPicker.RISE_S))
        // A 94 C single-core hotspot on a 7 W medium load stays in Balanced rather than jumping to Performance.
        assertEquals(AutoTier.BALANCED, AutoTierPicker().update(sig(drawW = 7.0, socC = 94.0, gpuBusy = 50)))
        assertEquals(AutoTier.BALANCED, AutoTierPicker().update(sig(drawW = null, gpuBusy = 60)))
        // A game in front with no draw reading (charging) falls back to Balanced rather than Quiet.
        assertEquals(AutoTier.BALANCED, AutoTierPicker().update(sig(drawW = null, gaming = true)))
    }

    @Test fun dockedRunsPerformance() {
        val p = AutoTierPicker()
        p.update(sig())
        assertEquals(AutoTier.PERFORMANCE, p.run(sig(docked = true), AutoTierPicker.RISE_S))
    }

    @Test fun aLoadingSpikeDoesNotRaiseTheTier() {
        val p = AutoTierPicker()
        p.update(sig())
        // Two seconds of 12 W (a loading screen), then back to idle: the smoothed draw never holds long enough to rise.
        p.update(sig(drawW = 12.0))
        p.update(sig(drawW = 12.0))
        assertEquals(AutoTier.QUIET, p.run(sig(), 40))
    }

    @Test fun fallingNeedsThirtySecondsBelowTheStayThresholds() {
        val p = AutoTierPicker()
        assertEquals(AutoTier.PERFORMANCE, p.update(sig(drawW = 11.0, socC = 97.0)))
        // Draw eases to 9.0 W and the SoC to 93 C: below Performance's enter, above its stay. Holds forever.
        assertEquals(AutoTier.PERFORMANCE, p.run(sig(drawW = 9.0, socC = 93.0), 120))
        // Now a menu: everything below Balanced's stay. 29 s still Performance, the 30th drops straight to Quiet.
        val idle = sig(drawW = 2.0, socC = 45.0)
        assertEquals(AutoTier.PERFORMANCE, p.run(idle, AutoTierPicker.FALL_S - 1))
        assertEquals(AutoTier.QUIET, p.run(idle, 1))
    }

    @Test fun fallingStopsAtTheHighestTierWhoseStayHolds() {
        val p = AutoTierPicker()
        p.update(sig(drawW = 14.0))
        // 5.0 W: below Performance's stay (11 W) but above Balanced's stay (4.2 W). The smoothed draw takes 1 s to
        // pass under 11 W, then 30 s of it drop one tier.
        assertEquals(AutoTier.PERFORMANCE, p.run(sig(drawW = 5.0), AutoTierPicker.FALL_S))
        assertEquals(AutoTier.BALANCED, p.run(sig(drawW = 5.0), 1))
        assertEquals(AutoTier.BALANCED, p.run(sig(drawW = 5.0), 300))
    }

    @Test fun hoveringAroundAThresholdNeverFlaps() {
        val p = AutoTierPicker()
        val seen = mutableListOf(p.update(sig(drawW = 4.5)))
        // Ten minutes of 15 s at 6.5 W, 10 s at 4.5 W: across Balanced's 5.5 W enter every cycle, but never under
        // its 4.2 W stay. A single threshold would switch dozens of times; Auto rises once and holds.
        repeat(600) { i -> seen += p.update(sig(drawW = if ((i % 25) < 15) 6.5 else 4.5)) }
        val changes = seen.zipWithNext().count { (a, b) -> a != b }
        assertEquals(1, changes)
        assertEquals(AutoTier.BALANCED, seen.last())
    }

    @Test fun resetForgetsTheTier() {
        val p = AutoTierPicker()
        p.update(sig(drawW = 11.0))
        p.reset()
        assertEquals(null, p.current)
        assertEquals(AutoTier.QUIET, p.update(sig()))
    }
}

class AutoTierChoiceTest {
    private val weakGame = AutoSignals(gaming = true, drawW = 3.2, gpuBusy = 30, socC = 55.0, docked = false, drawIsPart = true)

    @Test fun aGameOnAWeakChargerCountsAsBalanced() {
        assertEquals(AutoTier.BALANCED, AutoTierChoice().update(weakGame))
        assertEquals("the whole draw is known to be light", AutoTier.QUIET, AutoTierChoice().update(weakGame.copy(drawIsPart = false)))
        assertEquals("no game", AutoTier.QUIET, AutoTierChoice().update(weakGame.copy(gaming = false)))
    }

    @Test fun theBatterysPartStillRaisesTheTier() {
        assertEquals(AutoTier.BALANCED, AutoTierChoice().update(weakGame.copy(gaming = false, drawW = 6.0)))
        assertEquals(AutoTier.PERFORMANCE, AutoTierChoice().update(weakGame.copy(drawW = 13.0)))
    }

    /** Random loads that change every few seconds, in and out of a weak charger. */
    @Test fun neverUnderThePickThatIgnoresTheWeakCharger() {
        val random = Random(1)
        repeat(300) {
            val choice = AutoTierChoice()
            val before = AutoTierPicker()
            repeat(40) {
                val s = AutoSignals(
                    gaming = random.nextBoolean(),
                    drawW = if (random.nextInt(5) == 0) null else random.nextDouble(0.0, 16.0),
                    gpuBusy = random.nextInt(0, 100),
                    socC = random.nextDouble(40.0, 100.0),
                    docked = random.nextInt(20) == 0,
                    drawIsPart = random.nextBoolean(),
                )
                repeat(random.nextInt(1, 40)) {
                    val was = before.update(s)
                    val now = choice.update(s)
                    assertTrue("$now under $was at $s", now >= was)
                }
            }
        }
    }

    @Test fun aHigherTierIsNeverASlowerFan() {
        for (t in 0..1100) {
            val duties = AutoTier.entries.map { FanSpeed.curve(FanProfiles.curveFor(it), t / 10.0, 0) }
            assertEquals("at ${t / 10.0}", duties.sorted(), duties)
        }
    }

    @Test fun withoutAWeakChargerNothingChanges() {
        val random = Random(2)
        val choice = AutoTierChoice()
        val before = AutoTierPicker()
        repeat(2_000) {
            val s = AutoSignals(random.nextBoolean(), random.nextDouble(0.0, 16.0), random.nextInt(0, 100), random.nextDouble(40.0, 100.0), false)
            repeat(random.nextInt(1, 40)) { assertEquals(before.update(s), choice.update(s)) }
        }
        choice.reset()
        assertEquals(null, choice.current)
    }
}

class ZeroRpmGateTest {
    private val quiet = listOf(FanPoint(52, 0), FanPoint(58, 20), FanPoint(88, 38))

    private fun ZeroRpmGate.at(t: Double) = apply(quiet, t, FanSpeed.curve(quiet, t, 0))

    @Test fun offWhenCoolOnAt58OffAgainOnlyAt52() {
        val g = ZeroRpmGate()
        assertEquals(0, g.at(40.0))
        // Warming through the 52..58 band: stays off.
        assertEquals(0, g.at(53.0))
        assertEquals(0, g.at(57.9))
        // 58 C: spins up at the stall floor.
        assertEquals(20, g.at(58.0))
        // Cooling back through the band: keeps spinning at the floor.
        assertEquals(20, g.at(57.0))
        assertEquals(20, g.at(52.5))
        // 52 C: off.
        assertEquals(0, g.at(52.0))
        assertEquals(0, g.at(55.0))
    }

    @Test fun wobbleAroundEitherEdgeDoesNotClick() {
        val g = ZeroRpmGate()
        val out = listOf(51.0, 54.0, 57.5, 54.5, 57.8, 58.5, 55.0, 53.0, 56.0, 52.8).map { g.at(it) }
        assertEquals(listOf(0, 0, 0, 0, 0, 20, 20, 20, 20, 20), out)
    }

    @Test fun aCurveWithoutZeroPassesThroughAndASpinningFanStaysOnWhenSwitchedOntoQuietMidBand() {
        val g = ZeroRpmGate()
        val balanced = FanProfiles.BALANCED_CURVE
        assertEquals(22, g.apply(balanced, 55.0, FanSpeed.curve(balanced, 55.0, 0)))
        // Auto drops to Quiet at 55 C: in the 52..58 band, the fan was spinning, so it keeps spinning.
        assertEquals(20, g.at(55.0))
        assertEquals(0, g.at(51.0))
    }

    @Test fun customZeroPointsGetTheSameHysteresis() {
        val g = ZeroRpmGate()
        val custom = listOf(FanPoint(40, 0), FanPoint(55, 0), FanPoint(60, 30), FanPoint(90, 100))
        fun at(t: Double) = g.apply(custom, t, FanSpeed.curve(custom, t, 0))
        assertEquals(0, at(50.0))
        assertEquals(0, at(58.0))
        assertEquals(30, at(60.0))
        assertEquals(20, at(56.0)) // 55..60 band while spinning: the floor.
        assertEquals(0, at(55.0))
    }

    @Test fun aSpinningPointBelowOneAtOffSpinsTheFan() {
        val g = ZeroRpmGate()
        val custom = listOf(FanPoint(40, 30), FanPoint(60, 0), FanPoint(70, 40), FanPoint(90, 100))
        fun at(t: Double) = g.apply(custom, t, FanSpeed.curve(custom, t, 0))
        assertEquals(30, at(35.0))
        assertEquals(20, at(50.0))
        assertEquals(20, at(59.9))
        assertEquals(0, at(60.0))
        // Between a point at Off and one that spins, on either side, it keeps doing what it did.
        assertEquals(0, at(59.0))
        assertEquals(0, at(65.0))
        assertEquals(0, at(41.0))
        assertEquals(30, at(40.0))
        assertEquals(20, at(50.0))
        assertEquals(40, at(70.0))
        assertEquals(20, at(61.0))
        assertEquals(0, at(60.0))
    }

    @Test fun aCurveThatIsAllOffNeverSpins() {
        val g = ZeroRpmGate()
        assertEquals(0, g.apply(FanProfiles.OFF_CURVE, 80.0, 0))
        assertEquals(0, g.apply(FanProfiles.OFF_CURVE, Double.NaN, FanSpeed.curve(FanProfiles.OFF_CURVE, Double.NaN, 0)))
    }

    @Test fun curveIsZeroAtOrBelowAZeroPointIgnoringShift() {
        assertEquals(0, FanSpeed.curve(quiet, 30.0, 10))
        assertEquals(0, FanSpeed.curve(quiet, 52.0, 10))
        assertEquals(20, FanSpeed.curve(quiet, 53.0, 0))
        // Floors keep 0 when nothing calls for cooling, and lift it only at real emergency temps.
        assertEquals(0, FanSpeed.floors(0, 45, 0, 30.0))
        assertEquals(0, FanSpeed.floors(0, 94, 0, 30.0))
        assertEquals(80, FanSpeed.floors(0, 98, 0, 30.0))
    }
}
