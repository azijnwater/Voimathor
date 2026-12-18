package fi.voima.thor.panel.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BatteryMinutesTest {
    private var now = 1_000L
    private val history = DischargeHistory { now }

    private fun sample(chargeUah: Int, currentUa: Int, afterMs: Long = 2_000): Int? {
        now += afterMs
        return history.sample(chargeUah, currentUa)
    }

    @Test fun firstReadingGivesAnEstimateAtOnce() {
        assertEquals(220, sample(3_300_000, -900_000))
    }

    @Test fun aChangedDrawSettlesOverAboutAMinute() {
        sample(3_300_000, -900_000)
        // Doubling the draw does not halve the estimate on the next reading.
        assertEquals(215, sample(3_300_000, -1_800_000))
        repeat(150) { sample(3_300_000, -1_800_000) }
        assertEquals(110, sample(3_300_000, -1_800_000))
    }

    @Test fun reopeningThePanelKeepsTheLastEstimate() {
        repeat(60) { sample(3_300_000, -900_000) }
        // Closed for ten minutes, then a reading with a game's spike: the estimate moves one step, not all the way.
        assertEquals(205, sample(3_290_000, -1_800_000, afterMs = 600_000))
    }

    @Test fun chargingStartsOver() {
        repeat(30) { sample(3_300_000, -900_000) }
        assertNull(sample(3_300_000, 500_000))
        assertEquals(110, sample(3_300_000, -1_800_000))
    }

    @Test fun chargedWhileClosedStartsOver() {
        repeat(30) { sample(3_000_000, -900_000) }
        assertEquals(110, sample(3_300_000, -1_800_000, afterMs = 3_600_000))
    }

    @Test fun estimateOnlyForValidDischarge() {
        assertEquals(220, batteryMinutesLeft(3_300_000, -900_000))
        assertNull(batteryMinutesLeft(Int.MIN_VALUE, -900_000))
        assertNull(batteryMinutesLeft(3_300_000, Int.MIN_VALUE))
        assertNull(batteryMinutesLeft(3_300_000, 0))
        assertNull(batteryMinutesLeft(3_300_000, 500_000))
    }
}
