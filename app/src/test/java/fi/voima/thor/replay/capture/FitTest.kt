package fi.voima.thor.replay.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class FitTest {
    @Test fun aScreenOfTheSameShapeFillsThePicture() {
        assertEquals(Fit(0, 0, 1920, 1080), Fit.of(1920, 1080, 1920, 1080))
        assertEquals(Fit(0, 0, 1280, 720), Fit.of(1920, 1080, 1280, 720))
        // The bottom half of "Record both screens" is 826 wide, rounded from 826.7.
        assertEquals(Fit(0, 0, 826, 720), Fit.of(1240, 1080, 826, 720))
    }

    @Test fun anUprightScreenGoesInTheMiddle() {
        assertEquals(Fit(656, 0, 1263, 1080), Fit.of(1080, 1920, 1920, 1080))
        assertEquals(Fit(0, 0, 826, 720), Fit.of(1240, 1080, 826, 720))
    }
}
