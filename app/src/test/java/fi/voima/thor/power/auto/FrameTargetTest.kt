package fi.voima.thor.power.auto

import fi.voima.thor.power.device.RefreshRates
import fi.voima.thor.power.store.FrameShare
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FrameTargetTest {
    private val thorModes = listOf(60f, 120f)

    @Test fun offersEveryTargetAt120() {
        assertEquals(listOf("120 fps", "60 fps", "40 fps", "30 fps"), FrameTarget.offered(120).map { it.label })
    }

    @Test fun offers60And30At60() {
        assertEquals(listOf("60 fps", "30 fps"), FrameTarget.offered(60).map { it.label })
    }

    @Test fun offersOnlyCapsThatDivideTheRate() {
        assertEquals(listOf(30), FrameTarget.offered(90).map { it.fps })
    }

    @Test fun savedTargetRunsAsItselfWhenOffered() {
        assertEquals(ResolvedTarget(FrameShare.THIRD, 40, 120), FrameTarget.resolve(FrameShare.THIRD, 120))
        assertEquals(ResolvedTarget(FrameShare.HALF, 60, 60), FrameTarget.resolve(FrameShare.HALF, 60))
        assertEquals(ResolvedTarget(FrameShare.QUARTER, 30, 60), FrameTarget.resolve(FrameShare.QUARTER, 60))
    }

    @Test fun switchingTheRefreshRateLeavesTheTargetAlone() {
        for (share in listOf(FrameShare.HALF, FrameShare.QUARTER)) {
            assertEquals(FrameTarget.resolve(share, 120).fps, FrameTarget.resolve(share, 60).fps)
        }
    }

    @Test fun targetNotOfferedRunsAsNearestFaster() {
        assertEquals(ResolvedTarget(FrameShare.HALF, 60, 60), FrameTarget.resolve(FrameShare.THIRD, 60))
        assertEquals(ResolvedTarget(FrameShare.HALF, 60, 60), FrameTarget.resolve(FrameShare.MATCH, 60))
        assertEquals("60 fps", FrameTarget.resolve(FrameShare.MATCH, 60).label)
    }

    @Test fun anOlderBuildsShareKeepsTheFpsItRanAt() {
        for (share in FrameShare.entries) assertEquals(share, FrameTarget.fromScreenShare(share, 120))
        assertEquals(FrameShare.HALF, FrameTarget.fromScreenShare(FrameShare.MATCH, 60))
        assertEquals(FrameShare.QUARTER, FrameTarget.fromScreenShare(FrameShare.HALF, 60))
        assertEquals(FrameShare.QUARTER, FrameTarget.fromScreenShare(FrameShare.THIRD, 60))
        assertEquals(FrameShare.QUARTER, FrameTarget.fromScreenShare(FrameShare.QUARTER, 60))
    }

    @Test fun aShareForAnOlderBuildRunsAtTheSameFps() {
        for (hz in listOf(60, 120)) for (target in FrameShare.entries) {
            val share = FrameTarget.toScreenShare(target, hz)
            assertEquals("$target at $hz Hz", FrameTarget.resolve(target, hz).fps, hz / share.divisor)
            assertEquals("$target at $hz Hz, back", FrameTarget.resolve(target, hz).running, FrameTarget.fromScreenShare(share, hz))
        }
        for (target in FrameShare.entries) assertEquals(target, FrameTarget.toScreenShare(target, 120))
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
        assertNull(FrameTarget.screenHz(RefreshRates("NaN", "Infinity"), listOf(Float.NaN), Float.POSITIVE_INFINITY))
    }
}
