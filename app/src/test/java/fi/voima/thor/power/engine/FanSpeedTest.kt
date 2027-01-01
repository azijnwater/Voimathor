package fi.voima.thor.power.engine

import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.store.FanPoint
import fi.voima.thor.power.store.PowerSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FanSpeedTest {
    private val curve = listOf(FanPoint(30, 40), FanPoint(50, 50), FanPoint(80, 80), FanPoint(90, 100))

    @Test fun curveInterpolatesBetweenPoints() {
        assertEquals(45, FanSpeed.curve(curve, 40.0, 0))
        assertEquals(65, FanSpeed.curve(curve, 65.0, 0))
        assertEquals(90, FanSpeed.curve(curve, 85.0, 0))
        assertEquals(50, FanSpeed.curve(curve, 50.0, 0))
    }

    @Test fun curveIsFlatOutsideItsPoints() {
        assertEquals(40, FanSpeed.curve(curve, 10.0, 0))
        assertEquals(100, FanSpeed.curve(curve, 99.0, 0))
    }

    @Test fun shiftAddsAndTheResultStaysIn20To100() {
        assertEquals(75, FanSpeed.curve(curve, 65.0, 10))
        assertEquals(20, FanSpeed.curve(curve, 10.0, -30))
        assertEquals(100, FanSpeed.curve(curve, 85.0, 30))
        assertEquals(20, FanSpeed.curve(listOf(FanPoint(30, 20), FanPoint(95, 20)), 60.0, -10))
    }

    @Test fun floorsAlwaysWinForSocBatteryAndAndroidThermalStatus() {
        assertEquals(80, FanSpeed.floors(30, 98, 0))
        assertEquals(100, FanSpeed.floors(30, 102, 0))
        assertEquals(30, FanSpeed.floors(30, 94, 0))
        assertEquals(70, FanSpeed.floors(30, 60, 3))
        assertEquals(75, FanSpeed.floors(75, 60, 3))
        assertEquals(100, FanSpeed.floors(30, 60, 4))
        assertEquals(100, FanSpeed.floors(30, 60, 6))
        assertEquals(80, FanSpeed.floors(30, 50, 0, batteryC = 43.0))
        assertEquals(100, FanSpeed.floors(30, 50, 0, batteryC = 45.0))
        assertEquals(20, FanSpeed.floors(5, null, 0))
    }

    @Test fun multiSensorFusionTakesMaxOfSocBatterySkinAndSafetyFloors() {
        // Cool SoC (52 C -> 20% on Balanced), but warm battery (40 C -> 30%)
        val std = FanSpeed.fuse(
            socDuty = 20,
            batteryC = 40.0,
            skinC = 45.0,
            rawSocC = 52,
            thermalStatus = 0,
            batteryGuard = FanProfiles.BATTERY_GUARD,
            skinGuard = FanProfiles.SKIN_GUARD,
        )
        assertEquals(30, std.percent)
        assertTrue(std.boostedByBattery)
        assertFalse(std.boostedBySkin)

        // Quiet's Zero-RPM: a cool SoC asks for 0 and the guards stay quiet, so the fan stays off...
        val off = FanSpeed.fuse(
            socDuty = 0,
            batteryC = 33.0,
            skinC = 40.0,
            rawSocC = 45,
            thermalStatus = 0,
            batteryGuard = FanProfiles.BATTERY_GUARD,
            skinGuard = FanProfiles.SKIN_GUARD,
        )
        assertEquals(0, off.percent)
        // ...but a warm battery still spins it (the battery guard is on in every profile).
        val guarded = FanSpeed.fuse(0, 40.0, 40.0, 45, 0, FanProfiles.BATTERY_GUARD, FanProfiles.SKIN_GUARD)
        assertEquals(30, guarded.percent)
        assertTrue(guarded.boostedByBattery)
        // A SEVERE thermal status floors it at 70 % even from 0.
        assertEquals(70, FanSpeed.fuse(0, null, null, 45, FanSpeed.SEVERE, emptyList(), emptyList()).percent)

        // Board temps under 70 C (heavy 3D play reaches 69) do not override Quiet/Balanced.
        val normalSkin = FanSpeed.fuse(
            socDuty = 30,
            batteryC = 30.0,
            skinC = 69.0,
            rawSocC = 68,
            thermalStatus = 0,
            batteryGuard = FanProfiles.BATTERY_GUARD,
            skinGuard = FanProfiles.SKIN_GUARD,
        )
        assertEquals(30, normalSkin.percent)
        assertFalse(normalSkin.boostedBySkin)

        // Hot board/skin (72 C xo-therm -> 55%) overrides mild SoC (30%) and cool battery (30 C -> 0%)
        val skinBoost = FanSpeed.fuse(
            socDuty = 30,
            batteryC = 30.0,
            skinC = 72.0,
            rawSocC = 68,
            thermalStatus = 0,
            batteryGuard = FanProfiles.BATTERY_GUARD,
            skinGuard = FanProfiles.SKIN_GUARD,
        )
        assertEquals(55, skinBoost.percent)
        // 77 C is full speed, one degree under the board's 78 C kernel trip.
        assertEquals(100, FanSpeed.guardCurve(FanProfiles.SKIN_GUARD, 77.0))
        assertEquals(0, FanSpeed.guardCurve(FanProfiles.SKIN_GUARD, 69.9))
        assertTrue(skinBoost.boostedBySkin)
        assertFalse(skinBoost.boostedByBattery)
    }

    @Test fun offCurveIsZeroAtEveryTemperature() {
        val gate = ZeroRpmGate()
        for (t in 20..110 step 5) {
            assertEquals("$t C", 0, gate.apply(FanProfiles.OFF_CURVE, t.toDouble(), FanSpeed.curve(FanProfiles.OFF_CURVE, t.toDouble(), 0)))
        }
    }

    @Test fun guardHoldKeepsAGuardSpunFanOnUntilTwoDegreesUnderTheGuardStart() {
        val off = FanWant.Custom(FanProfiles.OFF_CURVE, 0, null, FanProfiles.BATTERY_GUARD, FanProfiles.SKIN_GUARD)
        val hold = GuardHold()
        fun step(skin: Double, socDuty: Int = 0) =
            hold.apply(FanSpeed.fuse(socDuty, 30.0, skin, 60, 0, off.batteryGuard, off.skinGuard), off, 60, 30.0, skin, 0)
        assertEquals(0, step(69.0))
        assertEquals(40, step(70.0))
        assertEquals(FanSpeed.MIN, step(69.5))
        assertEquals(FanSpeed.MIN, step(68.1))
        assertEquals(42, step(70.2))
        assertEquals(0, step(67.9))
        assertEquals(0, step(69.0))
        // A fan the curve spun is the curve's (and ZeroRpmGate's) to stop, not the hold's.
        assertEquals(20, step(69.0, socDuty = 20))
        assertEquals(0, step(69.0))
    }

    @Test fun asymmetricEmaRisesFasterThanItFallsAndHysteresisPreventsHunting() {
        val filter = ThermalFilter()
        val f0 = filter.update(Readings(cpuC = 50, batteryC = 30.0, skinC = 40.0))
        assertEquals(50.0, f0.socEmaC!!, 1e-6)
        assertEquals(50.0, f0.effectiveSocC!!, 1e-6)

        // Sudden +20 C spike: rises by 0.45 * 20 = +9.0 C in 1 s
        val f1 = filter.update(Readings(cpuC = 70, batteryC = 32.0, skinC = 44.0))
        assertEquals(59.0, f1.socEmaC!!, 1e-6)
        assertEquals(59.0, f1.effectiveSocC!!, 1e-6)
        assertEquals(30.5, f1.batteryEmaC!!, 1e-6)
        assertEquals(41.0, f1.skinEmaC!!, 1e-6)

        // Small dip below 59 C: falls slowly (alphaDown = 0.20) AND effectiveSoc holds due to 2.5 C deadband
        val f2 = filter.update(Readings(cpuC = 50))
        assertEquals(57.2, f2.socEmaC!!, 1e-6) // 59 + 0.20 * (50 - 59) = 57.2 (only 1.8 C below 59)
        assertEquals(59.0, f2.effectiveSocC!!, 1e-6) // still inside 2.5 C deadband -> zero hunting!

        // Sustained drop moves past 2.5 C deadband -> effectiveSoc descends smoothly
        val f3 = filter.update(Readings(cpuC = 50))
        assertEquals(55.76, f3.socEmaC!!, 1e-6) // 57.2 + 0.20 * (50 - 57.2) = 55.76 (> 2.5 C below 59)
        assertEquals(55.76 + 2.5, f3.effectiveSocC!!, 1e-6)
    }

    @Test fun holdRespectsDeadbandStartsFromCurrentAndIntegratesOutsideDeadband() {
        val hold = FanHold()
        // Inside ±1.5 C deadband: holds starting duty without jumping
        assertEquals(40, hold.step(78.0, 78, currentPercent = 40))
        assertEquals(40, hold.step(79.4, 78, currentPercent = 40))
        assertEquals(40, hold.step(76.6, 78, currentPercent = 40))

        // Above deadband (83 C vs 78 C target -> effError = 3.5 C): ramps up smoothly
        val up1 = hold.step(83.0, 78)
        val up2 = hold.step(83.0, 78)
        assertTrue("rises above 40%: $up1", up1 > 40)
        assertTrue("integral nudges up: $up2 >= $up1", up2 >= up1)

        // Sustained cold drives down to MIN (20%)
        val cold = FanHold()
        repeat(200) { cold.step(65.0, 78, currentPercent = 50) }
        assertEquals(FanSpeed.MIN, cold.step(65.0, 78))

        hold.reset()
        assertEquals(35, hold.step(78.0, 78))
    }

    @Test fun holdStoresNothingTheFanCannotDo() {
        val cool = FanHold()
        repeat(60) { cool.step(50.0, 78, currentPercent = 35) }
        assertTrue("speeds up in the first second", cool.step(83.0, 78) > FanSpeed.MIN)
        repeat(28) { cool.step(83.0, 78) }
        val after30s = cool.step(83.0, 78)
        assertTrue("$after30s", after30s >= 35)

        val hot = FanHold()
        repeat(60) { hot.step(95.0, 78, currentPercent = 80) }
        assertTrue("slows down in the first second", hot.step(73.0, 78) < FanSpeed.MAX)
    }

    @Test fun theDefaultCurveFollowsBalancedAndKeepsItsSteepEnd() {
        assertEquals(PowerSettings.DEFAULT_CURVE, PowerSettings.cleanCurve(PowerSettings.DEFAULT_CURVE))
        for (t in 52..94) {
            val balanced = FanSpeed.curve(FanProfiles.BALANCED_CURVE, t.toDouble(), 0)
            val own = FanSpeed.curve(PowerSettings.DEFAULT_CURVE, t.toDouble(), 0)
            assertTrue("$own against $balanced at $t C", kotlin.math.abs(own - balanced) <= 3)
        }
        assertEquals(70, FanSpeed.curve(PowerSettings.DEFAULT_CURVE, 95.0, 0))
    }

    @Test fun calibratedProfilesAreOrdered() {
        for (temp in listOf(48.0, 60.0, 70.0, 80.0, 90.0)) {
            val perf = FanSpeed.curve(FanProfiles.PERFORMANCE_CURVE, temp, 0)
            val bal = FanSpeed.curve(FanProfiles.BALANCED_CURVE, temp, 0)
            assertTrue("Performance ($perf) >= Balanced ($bal) at $temp C", perf >= bal)
        }
        for (temp in listOf(52.0, 60.0, 70.0, 80.0, 88.0, 96.0)) {
            val bal = FanSpeed.curve(FanProfiles.BALANCED_CURVE, temp, 0)
            val quiet = FanSpeed.curve(FanProfiles.QUIET_CURVE, temp, 0)
            assertTrue("Balanced ($bal) >= Quiet ($quiet) at $temp C", bal >= quiet)
        }
        // Quiet: off when cool (52 C), on at 58 C, capped at 36 % up to 92 C, then gentle safety ramp to 40 % at 96 C and 70 % at 100 C.
        assertEquals(0, FanSpeed.curve(FanProfiles.QUIET_CURVE, 40.0, 0))
        assertEquals(0, FanSpeed.curve(FanProfiles.QUIET_CURVE, 52.0, 0))
        assertEquals(20, FanSpeed.curve(FanProfiles.QUIET_CURVE, 58.0, 0))
        for (t in 58..92) assertTrue(FanSpeed.curve(FanProfiles.QUIET_CURVE, t.toDouble(), 0) <= 36)
        assertEquals(38, FanSpeed.curve(FanProfiles.QUIET_CURVE, 94.0, 0))
        assertEquals(40, FanSpeed.curve(FanProfiles.QUIET_CURVE, 96.0, 0))
        // The fan's loudest step is from 45 to 50 %: Balanced stays under it up to 96 C, and still ramps up hard past that.
        for (t in 52..96) assertTrue(FanSpeed.curve(FanProfiles.BALANCED_CURVE, t.toDouble(), 0) <= 45)
        assertEquals(72, FanSpeed.curve(FanProfiles.BALANCED_CURVE, 98.0, 0))
        // RACIT's 94 C hotspot: Performance 70 %, against Stock Smart's 66-67 %.
        assertEquals(70, FanSpeed.curve(FanProfiles.PERFORMANCE_CURVE, 94.0, 0))
        assertEquals(85, FanSpeed.curve(FanProfiles.PERFORMANCE_CURVE, 98.0, 0))
        assertEquals(70, FanSpeed.curve(FanProfiles.QUIET_CURVE, 100.0, 0))
        // Auto's tiers run exactly the presets.
        assertEquals(FanProfiles.QUIET_CURVE, FanProfiles.curveFor(AutoTier.QUIET))
        assertEquals(FanProfiles.BALANCED_CURVE, FanProfiles.curveFor(AutoTier.BALANCED))
        assertEquals(FanProfiles.PERFORMANCE_CURVE, FanProfiles.curveFor(AutoTier.PERFORMANCE))
        assertEquals(null, FanProfiles.curveFor(FanMode.AUTO))
        // The battery guard is on by default everywhere, and off for Custom only when switched off.
        FanMode.PROFILES.forEach { assertEquals(FanProfiles.BATTERY_GUARD, FanProfiles.batteryGuardFor(it)) }
        assertEquals(emptyList<FanPoint>(), FanProfiles.batteryGuardFor(FanMode.CUSTOM, customEnabled = false))
        assertEquals(emptyList<FanPoint>(), FanProfiles.batteryGuardFor(FanMode.STOCK))
    }

    @Test fun curveAndGuardCurveHandleNonFiniteAndDuplicateTemps() {
        val dup = listOf(FanPoint(50, 30), FanPoint(50, 50), FanPoint(80, 90))
        assertEquals(FanSpeed.MIN, FanSpeed.curve(dup, Double.NaN, 0))
        assertEquals(FanSpeed.MIN, FanSpeed.curve(dup, Double.POSITIVE_INFINITY, 0))
        assertEquals(30, FanSpeed.curve(dup, 50.0, 0))
        assertEquals(0, FanSpeed.guardCurve(FanProfiles.BATTERY_GUARD, Double.NaN))
        assertEquals(0, FanSpeed.guardCurve(FanProfiles.BATTERY_GUARD, Double.POSITIVE_INFINITY))

        val hold = FanHold()
        val before = hold.step(75.0, targetC = 70, currentPercent = 40)
        assertTrue(before > 40)
        assertEquals(40, hold.step(Double.NaN, targetC = 70, currentPercent = 40))
        assertEquals(40, hold.step(Double.POSITIVE_INFINITY, targetC = 70, currentPercent = 40))
        // Subsequent finite step must not be poisoned by NaN correction.
        val after = hold.step(75.0, targetC = 70, currentPercent = 40)
        assertTrue("FanHold must keep operating cleanly after non-finite input", after >= before && after <= FanSpeed.MAX)
    }
}
