package fi.voima.thor.lights

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EffectsTest {
    @Test fun dynamicsPreviewBurnsOnTheRightAndIsCalmBetweenEvents() {
        val inputs = Inputs(100, false, Heat.steady(0.0))
        fun at(ms: Long) = Effects.frame(Look(Effect.SCREEN, screenArea = ScreenArea.DYNAMIC), inputs, ms)
        assertTrue("${at(0)}", at(0).right.r > 150 && at(0).left.b < 90)
        assertTrue("${at(4_800)}", at(4_800).left.b > 200 && at(4_800).right.b < 90)
        assertEquals(at(3_200).left, at(3_200).right)
    }

    private val blue = Rgb(0x3F, 0x6B, 0xFF)
    private val ice = Rgb(0, 0xE6, 0xFF)
    private val inputs = Inputs(batteryPercent = 80, charging = false, heat = Heat.steady(40.0))

    private fun frame(look: Look, ms: Long, i: Inputs = inputs, beat: Boolean = false) = Effects.frame(look, i, ms, beat)

    @Test fun staticShowsEachStickItsColour() {
        assertEquals(StickPair(ice, blue), frame(Look(same = false, left = ice, right = blue), 12_345))
        assertEquals(StickPair(ice, ice), frame(Look(same = true, left = ice, right = blue), 0))
        assertFalse(Effects.animated(Look(), inputs, 0))
    }

    @Test fun breatheHasItsFloorAtTheStartAndItsPeakAtHalfThePeriod() {
        val look = Look(effect = Effect.BREATHE, same = false, left = ice, right = blue, speed = Speed.MEDIUM)
        assertEquals(StickPair(ice.scaled(0.0025), blue.scaled(0.0025)), frame(look, 0))
        assertEquals(StickPair(ice, blue), frame(look, 2_000))
        assertEquals(frame(look, 0), frame(look, 4_000))
        assertEquals(StickPair(ice, blue), frame(look.copy(speed = Speed.SLOW), 3_000))
        assertEquals(StickPair(ice, blue), frame(look.copy(speed = Speed.FAST), 1_000))
        assertTrue(Effects.animated(look, inputs, 0))
    }

    @Test fun breatheIsEvenSquaredOnTheWay() {
        // f at P/4 is 0.525; f² is 0.275625.
        assertEquals(0.275625, Effects.breathe(1_000, 4_000), 1e-9)
    }

    @Test fun cycleTurnsOnceAroundTheWheelPerPeriod() {
        val look = Look(effect = Effect.CYCLE, speed = Speed.MEDIUM)
        assertEquals(StickPair.both(Rgb(255, 0, 0)), frame(look, 0))
        assertEquals("90° at P/4", StickPair.both(Rgb(128, 255, 0)), frame(look, 2_500))
        assertEquals(StickPair.both(Rgb(0, 255, 255)), frame(look, 5_000))
        assertEquals(frame(look, 2_500), frame(look, 12_500))
        assertEquals(StickPair.both(Rgb(128, 255, 0)), frame(look.copy(speed = Speed.SLOW), 5_000))
        assertEquals(StickPair.both(Rgb(128, 255, 0)), frame(look.copy(speed = Speed.FAST), 1_000))
    }

    @Test fun batteryFollowsTheLevel() {
        val look = Look(effect = Effect.BATTERY)
        assertEquals(StickPair.both(Rgb(255, 0, 0)), frame(look, 0, inputs.copy(batteryPercent = 0, charging = true)))
        assertEquals(StickPair.both(Rgb(255, 190, 0)), frame(look, 0, inputs.copy(batteryPercent = 50)))
        assertEquals(StickPair.both(Rgb(0, 255, 0)), frame(look, 0, inputs.copy(batteryPercent = 100)))
        assertEquals(StickPair.both(Rgb(255, 95, 0)), frame(look, 0, inputs.copy(batteryPercent = 25)))
        assertFalse(Effects.animated(look, inputs.copy(batteryPercent = 15), 0))
    }

    @Test fun lowBatteryBreathesUnlessCharging() {
        val look = Look(effect = Effect.BATTERY)
        val low = inputs.copy(batteryPercent = 10)
        val colour = Scales.battery(10)
        assertEquals(StickPair.both(colour.scaled(0.0025)), frame(look, 0, low))
        assertEquals(StickPair.both(colour), frame(look, 2_000, low))
        assertTrue(Effects.animated(look, low, 0))
        val charging = low.copy(charging = true)
        assertEquals(StickPair.both(colour), frame(look, 0, charging))
        assertFalse(Effects.animated(look, charging, 0))
    }

    @Test fun temperatureFollowsItsScale() {
        val look = Look(effect = Effect.TEMPERATURE)
        fun at(c: Double) = frame(look, 60_000, inputs.copy(heat = Heat.steady(c))).left
        assertEquals(Rgb(0, 80, 255), at(20.0))
        assertEquals(Rgb(0, 80, 255), at(35.0))
        assertEquals(Rgb(128, 110, 128), at(45.0))
        assertEquals(Rgb(255, 140, 0), at(55.0))
        assertEquals(Rgb(208, 70, 0), at(65.0))
        assertEquals(Rgb(160, 0, 0), at(75.0))
        assertEquals(Rgb(160, 0, 0), at(90.0))
    }

    @Test fun aNewTemperatureFadesInOverTwoSeconds() {
        val look = Look(effect = Effect.TEMPERATURE)
        val heat = Heat(fromC = 35.0, toC = 55.0, atMs = 10_000)
        val i = inputs.copy(heat = heat)
        assertEquals(StickPair.both(Scales.BLUE), frame(look, 10_000, i))
        assertEquals(StickPair.both(Rgb.blend(Scales.BLUE, Scales.ORANGE, 0.5)), frame(look, 11_000, i))
        assertEquals(StickPair.both(Scales.ORANGE), frame(look, 12_000, i))
        assertEquals(StickPair.both(Scales.ORANGE), frame(look, 30_000, i))
        assertTrue(Effects.animated(look, i, 11_999))
        assertFalse(Effects.animated(look, i, 12_000))
        assertFalse(Effects.animated(look, inputs, 0))
    }

    @Test fun aReadingDuringAFadeStartsFromWhatIsShown() {
        val heat = Heat(fromC = 35.0, toC = 55.0, atMs = 0).next(75.0, atMs = 1_000)
        assertEquals(Heat(45.0, 75.0, 1_000), heat)
    }

    @Test fun theChargingBeatBreathesTheBatteryColourOverAnyLook() {
        val look = Look(effect = Effect.CYCLE)
        val colour = Scales.battery(80)
        assertEquals(StickPair.both(colour.scaled(0.0025)), frame(look, 0, beat = true))
        assertEquals(StickPair.both(colour), frame(look, 2_000, beat = true))
        assertTrue(Effects.animated(Look(), inputs, 0, beat = true))
    }
}
