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
        sync.sync(conn = 1, combos = emptyList(), live = true, sendHolds = { holdsSent += it; true }, sendLive = { liveSent += it; true })
        assertEquals(listOf(true), liveSent)

        // 2. Close recorder with no shortcuts: INPUT releases (helper runs inputHandBack while staying on conn 1 for Power/Lights).
        sync.sync(conn = null, combos = emptyList(), live = false, sendHolds = { holdsSent += it; true }, sendLive = { liveSent += it; true })

        // 3. Re-open recorder on the SAME helper connection 1: must re-send live=true!
        sync.sync(conn = 1, combos = emptyList(), live = true, sendHolds = { holdsSent += it; true }, sendLive = { liveSent += it; true })
        assertEquals("re-opening recorder on same helper connection must re-send live=true", listOf(true, true), liveSent)

        // 4. Add a shortcut, release INPUT, and re-add the same shortcut on the same connection 1.
        sync.sync(conn = 1, combos = combo, live = false, sendHolds = { holdsSent += it; true }, sendLive = { liveSent += it; true })
        assertEquals(listOf(combo), holdsSent)
        sync.sync(conn = null, combos = emptyList(), live = false, sendHolds = { holdsSent += it; true }, sendLive = { liveSent += it; true })
        sync.sync(conn = 1, combos = combo, live = false, sendHolds = { holdsSent += it; true }, sendLive = { liveSent += it; true })
        assertEquals("re-adding shortcut on same helper connection must re-send holds", listOf(combo, combo), holdsSent)
    }

    @Test fun unchangedStateOnSameConnectionDoesNotResend() {
        val sync = ShortcutSync()
        var holdsCalls = 0
        var liveCalls = 0
        val combo = listOf(HoldCombo(1, setOf(304), 600L))

        sync.sync(conn = 2, combos = combo, live = false, sendHolds = { holdsCalls++; true }, sendLive = { liveCalls++; true })
        sync.sync(conn = 2, combos = combo, live = false, sendHolds = { holdsCalls++; true }, sendLive = { liveCalls++; true })
        assertEquals(1, holdsCalls)
        assertEquals(0, liveCalls)
    }
}
