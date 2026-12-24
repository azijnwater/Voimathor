package fi.voima.thor.dual

import fi.voima.thor.power.helper.HoldCombo
import org.junit.Assert.assertEquals
import org.junit.Test

class ControllerShortcutsTest {
    @Test fun reAcquiringSameHelperConnectionResendsLiveAndHolds() {
        val sync = ShortcutSync()
        val holdsSent = mutableListOf<List<HoldCombo>>()
        val liveSent = mutableListOf<Boolean>()
        val combo = listOf(HoldCombo(1, setOf(304, 305), 600L))

        // 1. Open shortcut recorder on helper connection 1.
        sync.sync(conn = 1, wants = InputWants(emptyList(), true), sendHeard = { true }, sendHolds = { holdsSent += it; true }, sendLive = { liveSent += it; true })
        assertEquals(listOf(true), liveSent)

        // 2. Close recorder with no shortcuts: INPUT releases (helper runs inputHandBack while staying on conn 1 for Power/Lights).
        sync.sync(conn = null, wants = InputWants(emptyList(), false), sendHeard = { true }, sendHolds = { holdsSent += it; true }, sendLive = { liveSent += it; true })

        // 3. Re-open recorder on the SAME helper connection 1: must re-send live=true!
        sync.sync(conn = 1, wants = InputWants(emptyList(), true), sendHeard = { true }, sendHolds = { holdsSent += it; true }, sendLive = { liveSent += it; true })
        assertEquals("re-opening recorder on same helper connection must re-send live=true", listOf(true, true), liveSent)

        // 4. Add a shortcut, release INPUT, and re-add the same shortcut on the same connection 1.
        sync.sync(conn = 1, wants = InputWants(combo, false), sendHeard = { true }, sendHolds = { holdsSent += it; true }, sendLive = { liveSent += it; true })
        assertEquals(listOf(combo), holdsSent)
        sync.sync(conn = null, wants = InputWants(emptyList(), false), sendHeard = { true }, sendHolds = { holdsSent += it; true }, sendLive = { liveSent += it; true })
        sync.sync(conn = 1, wants = InputWants(combo, false), sendHeard = { true }, sendHolds = { holdsSent += it; true }, sendLive = { liveSent += it; true })
        assertEquals("re-adding shortcut on same helper connection must re-send holds", listOf(combo, combo), holdsSent)
    }

    @Test fun unchangedStateOnSameConnectionDoesNotResend() {
        val sync = ShortcutSync()
        var holdsCalls = 0
        var liveCalls = 0
        val combo = listOf(HoldCombo(1, setOf(304), 600L))

        sync.sync(conn = 2, wants = InputWants(combo, false), sendHeard = { true }, sendHolds = { holdsCalls++; true }, sendLive = { liveCalls++; true })
        sync.sync(conn = 2, wants = InputWants(combo, false), sendHeard = { true }, sendHolds = { holdsCalls++; true }, sendLive = { liveCalls++; true })
        assertEquals(1, holdsCalls)
        assertEquals(0, liveCalls)
    }

    /** With AYN's lock off, a helper that died can't have switched it on again, so the next one is told either way. */
    @Test fun theHomeLockIsSentOnChangeAndAgainToANewHelper() {
        val sync = ShortcutSync()
        val sent = mutableListOf<Boolean>()
        fun tell(conn: Int?, keep: Boolean?, kept: Boolean) =
            sync.sync(conn, InputWants(keepLock = keep), sendHeard = { true }, sendHolds = { true }, sendLive = { true }, sendKeepLock = { sent += it; true }, keptLock = kept)
        tell(1, keep = false, kept = false)
        assertEquals("nothing to give back", emptyList<Boolean>(), sent)
        tell(1, keep = true, kept = false)
        tell(1, keep = true, kept = true)
        assertEquals(listOf(true), sent)
        tell(null, keep = true, kept = true)
        tell(2, keep = false, kept = true)
        assertEquals("given back by the next helper", listOf(true, false), sent)
    }
}
