package fi.voima.thor.power.engine

import fi.voima.thor.power.store.FanPoint
import fi.voima.thor.power.store.PowerSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class FanSpeedTest {
    private val curve = PowerSettings.DEFAULT_CURVE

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

    @Test fun floorsAlwaysWin() {
        assertEquals(100, FanSpeed.floors(30, 90, 0))
        assertEquals(30, FanSpeed.floors(30, 89, 0))
        assertEquals(45, FanSpeed.floors(30, 60, 3))
        assertEquals(70, FanSpeed.floors(70, 60, 3))
        assertEquals(100, FanSpeed.floors(30, 60, 4))
        assertEquals(100, FanSpeed.floors(30, 60, 6))
        assertEquals(20, FanSpeed.floors(5, null, 0))
    }

    @Test fun holdAddsFourPercentPerDegreeAndASlowBoundedCorrection() {
        val hold = FanHold()
        assertEquals(50, hold.step(78, 78))
        assertEquals(71, hold.step(83, 78))
        assertEquals(72, hold.step(83, 78))

        val hot = FanHold()
        repeat(200) { hot.step(80, 78) }
        assertEquals(98, hot.step(80, 78))

        val cold = FanHold()
        repeat(200) { cold.step(70, 78) }
        assertEquals(20, cold.step(70, 78))
        assertEquals(20, cold.step(78, 78))
        hot.reset()
        assertEquals(50, hot.step(78, 78))
    }
}
