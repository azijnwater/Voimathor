package fi.voima.thor.power.auto

import fi.voima.thor.power.device.RefreshRates
import fi.voima.thor.power.store.FrameShare
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FrameTargetTest {
    private val thorModes = listOf(60f, 120f)

    @Test fun offersEveryShareAt120() {
        assertEquals(
            listOf("Match screen (120)", "Half (60)", "Third (40)", "Quarter (30)"),
            FrameTarget.offered(120).map { it.label },
        )
    }

    @Test fun offersMatchAndHalfAt60() {
        assertEquals(listOf("Match screen (60)", "Half (30)"), FrameTarget.offered(60).map { it.label })
    }

    @Test fun offersOnlyAcceptedCapsAt90() {
        assertEquals(listOf(90, 45, 30), FrameTarget.offered(90).map { it.fps })
    }

    @Test fun savedShareRunsAsItselfWhenOffered() {
        assertEquals(ResolvedTarget(FrameShare.THIRD, 40, 120), FrameTarget.resolve(FrameShare.THIRD, 120))
        assertEquals(ResolvedTarget(FrameShare.HALF, 30, 60), FrameTarget.resolve(FrameShare.HALF, 60))
    }

    @Test fun shareNotOfferedRunsAsNearestFaster() {
        assertEquals(ResolvedTarget(FrameShare.HALF, 30, 60), FrameTarget.resolve(FrameShare.THIRD, 60))
        assertEquals(ResolvedTarget(FrameShare.HALF, 30, 60), FrameTarget.resolve(FrameShare.QUARTER, 60))
        assertEquals("Half (30)", FrameTarget.resolve(FrameShare.QUARTER, 60).label)
    }

    @Test fun unreadableRateHolds60() {
        for (share in FrameShare.entries) assertEquals(60, FrameTarget.resolve(share, null).fps)
    }

    @Test fun screenRateFromTheRefreshSettings() {
        assertEquals(120, FrameTarget.screenHz(RefreshRates("120.0", "120.0"), thorModes, 60f))
        assertEquals(120, FrameTarget.screenHz(RefreshRates("120.0", "60.0"), thorModes, 60f))
        assertEquals(60, FrameTarget.screenHz(RefreshRates("60.0", "60.0"), thorModes, 120f))
    }

    @Test fun screenRateFallsBackToTheCurrentMode() {
        assertEquals(60, FrameTarget.screenHz(RefreshRates("120.0", null), thorModes, 60f))
        assertEquals(60, FrameTarget.screenHz(RefreshRates("90.0", "90.0"), thorModes, 60.000004f))
        assertEquals(120, FrameTarget.screenHz(null, thorModes, 119.99f))
        assertNull(FrameTarget.screenHz(RefreshRates("x", null), emptyList(), null))
    }
}
