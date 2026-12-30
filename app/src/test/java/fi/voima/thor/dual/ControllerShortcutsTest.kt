package fi.voima.thor.dual

import android.view.KeyEvent
import fi.voima.thor.core.ButtonPress
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.power.helper.HoldCombo
import fi.voima.thor.replay.ControllerShortcut
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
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

    /** An app with the other controller layout: the right button sends B's code there, and the shortcut stays on it. */
    @Test fun shortcutsStayOnTheirButtonsInAnAppWithTheOtherLayout() {
        val mine = listOf(
            ControllerShortcut(1, ShortcutPick(ShortcutAction.SCREENSHOT), setOf(304, 314)),
            ControllerShortcut(2, ShortcutPick(ShortcutAction.RECENT_APPS), setOf(308), ButtonPress.CLICK),
        )
        assertEquals(mine, onOwnButtons(mine, swapped = false))
        val there = onOwnButtons(mine, swapped = true)
        assertEquals(listOf(setOf(305, 314), setOf(307)), there.map { it.buttons })
        assertEquals(mine, onOwnButtons(there, swapped = true))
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

    /** The helper looks for gamepads it hasn't opened when it gets the combos. */
    @Test fun aNewInputDeviceSendsTheHoldsAgainOnce() {
        val sync = ShortcutSync()
        val combo = listOf(HoldCombo(1, setOf(312), 0L))
        val sent = mutableListOf<List<HoldCombo>>()
        var works = true
        fun tell(conn: Int?, combos: List<HoldCombo>, live: Boolean, devices: Int) = sync.sync(
            conn, InputWants(combos, live, devices = devices),
            sendHeard = { true }, sendHolds = { sent += it; works }, sendLive = { true },
        )
        tell(1, combo, live = false, devices = 2)
        assertEquals("a new helper reads the list anyway", listOf(combo), sent)
        tell(1, combo, live = false, devices = 3)
        tell(1, combo, live = false, devices = 3)
        assertEquals(listOf(combo, combo), sent)
        tell(1, emptyList(), live = true, devices = 3)
        tell(1, emptyList(), live = true, devices = 4)
        assertEquals("while a binding is recorded too", listOf(combo, combo, emptyList<HoldCombo>(), emptyList()), sent)
        works = false
        tell(1, emptyList(), live = true, devices = 5)
        works = true
        tell(1, emptyList(), live = true, devices = 5)
        assertEquals("a failed one is sent again", 6, sent.size)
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

    @Test fun aReleaseTheHelperMissedIsMadeUpForByTheNextOne() {
        var works = true
        val written = mutableListOf<Pair<Int, Boolean>>()
        var keys = 0
        val pad = PadPasses({ code, down -> if (works) written += code to down; works }) { keys++ }
        pad.pass(158, true)
        works = false
        pad.pass(158, false)
        pad.letGo()
        works = true
        pad.letGo()
        pad.letGo()
        assertEquals(listOf(158 to true, 158 to false), written)
        assertEquals(0, keys)
    }

    @Test fun backThatCannotBeWrittenGoesAsAnAndroidKeyOnce() {
        val keys = mutableListOf<Int>()
        val pad = PadPasses({ _, _ -> false }) { keys += it }
        pad.pass(158, true)
        pad.pass(158, false)
        assertEquals(listOf(KeyEvent.KEYCODE_BACK), keys)
        pad.pass(102, true)
        pad.pass(314, true)
        pad.pass(315, true)
        assertEquals(
            listOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START),
            keys,
        )
        pad.pass(304, true)
        assertEquals("only Back, Home, Select and Start have one", 4, keys.size)
    }

    @Test fun theOtherLayoutIsToldWithTheButtonsTheAppHears() {
        val sent = mutableListOf<Boolean>()
        val sync = ShortcutSync()
        for (swapped in listOf(false, true, true, false)) {
            sync.sync(1, InputWants(heard = setOf(304), swapped = swapped), sendHeard = { sent += it.swapped; true }, sendHolds = { true }, sendLive = { true })
        }
        assertEquals(listOf(false, true, false), sent)
    }
}
