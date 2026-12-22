package fi.voima.thor.power.store

import fi.voima.thor.power.device.FanPlans
import fi.voima.thor.power.device.HandBackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerTest {
    private val full = Ledger()
        .governor(0, "walt").governor(7, "walt")
        .frameCap("com.game.one")
        .fan(4)
        .offline(7)

    @Test fun firstValueWins() {
        val later = full
            .governor(0, "performance")
            .fan(6)
        assertEquals(full, later)
        assertEquals("walt", later.governors[0])
        assertEquals(4, later.fanBefore)
    }

    @Test fun emptyUntilSomethingIsRecorded() {
        assertTrue(Ledger().isEmpty)
        assertFalse(Ledger().frameCap("a.b").isEmpty)
        assertFalse(Ledger().fan(null).isEmpty)
        assertTrue(Ledger().frameCap("a.b").frameCapCleared("a.b").isEmpty)
        assertTrue(Ledger().offline(7).online(7).isEmpty)
        assertTrue(Ledger().fan(4).fanRestored().isEmpty)
    }

    @Test fun recordingAgainAfterARestoreTakesTheNewBefore() {
        assertEquals(6, Ledger().fan(4).fanRestored().fan(6).fanBefore)
    }

    @Test fun mapsToTheHelpersHandBackState() {
        assertEquals(
            HandBackState(
                governors = mapOf(0 to "walt", 7 to "walt"),
                framePackages = setOf("com.game.one"),
                fanDriven = true,
                fanBefore = 4,
            ),
            full.handBackState(),
        )
        assertEquals(HandBackState(), Ledger().handBackState())
    }

    @Test fun aFanThatWasOffIsHandedBackAsUnknownSoItGoesToSmart() {
        val state = Ledger().fan(0).handBackState()
        assertTrue(state.fanDriven)
        assertEquals(null, state.fanBefore)
        assertEquals(FanPlans.vendorRaw(FanPlans.VENDOR_SMART), FanPlans.handBack(state.fanBefore))
        assertEquals(5, Ledger().fan(5).handBackState().fanBefore)
    }

    @Test fun handBackClearsWhatItRestored() {
        assertTrue(full.handedBack(full.handBackState()).isEmpty)
        val partial = full.frameCap("com.game.two").handedBack(HandBackState(framePackages = setOf("com.game.one"), fanDriven = true))
        assertEquals(setOf("com.game.two"), partial.framePackages)
        assertFalse(partial.fanDriven)
        assertEquals(full.governors, partial.governors)
        assertTrue(partial.offlineCores.isEmpty())
    }
}
