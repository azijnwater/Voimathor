package fi.voima.thor.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FormatTest {
    @Test fun percentAndCelsiusTakeNoSpace() {
        assertEquals("38%", percent(38))
        assertEquals("96.2%", percent(96.24))
        assertEquals("0.35%", percent(0.351, 2))
        assertEquals("54°C", celsius(54))
        assertEquals("31.5°C", celsius(31.5, 1))
    }

    @Test fun temperatureRoundsAndUsesTwoCharacterUnits() {
        assertEquals("64°C", temperature(63.6f, fahrenheit = false))
        assertEquals("146°F", temperature(63.6f, fahrenheit = true))
        assertEquals("0°C", temperature(Float.NaN, fahrenheit = false))
    }

    @Test fun clocksAreInMhzWithASpace() {
        assertEquals("2960 MHz", mhz(2960))
        assertEquals("3187 MHz", khzAsMhz(3_187_200))
        assertEquals("680 MHz", khzAsMhz(680_000))
    }

    @Test fun otherUnitsTakeASpace() {
        assertEquals("2.6 W", watts(2.57))
        assertEquals("6.8 GB", gigabytes(6.84))
    }

    @Test fun dataRateIsKbPerSecondAndIdlesAtZero() {
        assertEquals("0 KB/s", dataRate(0.0))
        assertEquals("0 KB/s", dataRate(400.0))
        assertEquals("0 KB/s", dataRate(Double.NaN))
        assertEquals("12.5 KB/s", dataRate(12.5 * 1024))
        assertEquals("2.0 MB/s", dataRate(2.0 * 1024 * 1024))
    }

    @Test fun durationsUseMinutesFromOneMinuteUp() {
        assertEquals("30 s", seconds(30))
        assertEquals("1 min", seconds(60))
        assertEquals("5 min", seconds(300))
        assertEquals("1 min 30 s", seconds(90))
        assertEquals("1 h 0 min", seconds(3600))
        assertEquals("45 min", duration(45 * 60_000L))
        assertEquals("2 h 5 min", duration((2 * 60 + 5) * 60_000L))
        assertEquals("3 d 4 h", duration(((3 * 24 + 4) * 60) * 60_000L))
    }
}
