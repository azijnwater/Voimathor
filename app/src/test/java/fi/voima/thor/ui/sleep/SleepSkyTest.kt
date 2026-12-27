package fi.voima.thor.ui.sleep

import org.junit.Assert.assertEquals
import org.junit.Test

class SleepSkyTest {
    private val minute = 60_000L

    @Test fun aSleepGetsAStarForEachHour() {
        assertEquals(8, sleepStars(8 * 60 * minute))
        assertEquals(8, sleepStars(7 * 60 * minute + 40 * minute))
    }

    @Test fun aNapStillGetsOne() = assertEquals(1, sleepStars(5 * minute))

    @Test fun aWeekInADrawerStaysReadable() = assertEquals(16, sleepStars(7 * 24 * 60 * minute))
}
