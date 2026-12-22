package fi.voima.thor.panel.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Nobody may end up without a working keyboard. */
class KeyboardSelectionTest {
    private val ours = "fi.voima.thor/.panel.keyboard.KeyboardIme"
    private val gboard = InputMethodEntry("com.google/.Latin", system = true, enabled = true)
    private val own = InputMethodEntry("com.player/.Keys", system = false, enabled = false)
    private val us = InputMethodEntry(ours, system = false, enabled = true)

    @Test fun thePlayersOwnComesBackEvenWhenItIsGone() {
        assertEquals(own.id, KeyboardSelection.playersOwn(own.id, listOf(us, gboard, own), ours))
        assertEquals(gboard.id, KeyboardSelection.playersOwn("gone/.X", listOf(us, own, gboard), ours))
        assertEquals(gboard.id, KeyboardSelection.playersOwn(null, listOf(us, own, gboard.copy(enabled = false)), ours))
        assertEquals(own.id, KeyboardSelection.playersOwn(ours, listOf(us, own), ours))
        assertNull(KeyboardSelection.playersOwn(ours, listOf(us), ours))
    }

    @Test fun switchingOursOnAndOffLeavesTheOthersAsTheyWere() {
        val before = "com.google/.Latin;12;-34:com.player/.Keys"
        val with = KeyboardSelection.withEnabled(before, ours)
        assertEquals(listOf("com.google/.Latin", "com.player/.Keys", ours), KeyboardSelection.ids(with))
        assertEquals(with, KeyboardSelection.withEnabled(with, ours))
        assertEquals(before, KeyboardSelection.withoutEnabled(with, ours))
        assertEquals(before, KeyboardSelection.withoutEnabled(before, ours))
        assertEquals(ours, KeyboardSelection.withEnabled(null, ours))
        assertEquals(ours, KeyboardSelection.withEnabled("null", ours))
    }

    private val ready = KeyboardSelection.Conditions(
        setupDone = true, panelInUse = true, helperConnected = true, unlocked = true, screenOn = true, bothScreens = true, displaysOff = false,
    )

    @Test fun oursIsSelectedOnlyWhileItCanType() {
        assertTrue(KeyboardSelection.wantsOurs(open = false, forTextFields = true, ready, handedOver = false))
        assertFalse(KeyboardSelection.wantsOurs(open = false, forTextFields = false, ready, handedOver = false))
        assertTrue(KeyboardSelection.wantsOurs(open = true, forTextFields = false, ready, handedOver = false))
        assertFalse(KeyboardSelection.wantsOurs(open = false, forTextFields = true, ready, handedOver = true))
        listOf(
            ready.copy(setupDone = false), ready.copy(panelInUse = false), ready.copy(helperConnected = false),
            ready.copy(unlocked = false), ready.copy(screenOn = false), ready.copy(bothScreens = false), ready.copy(displaysOff = true),
        ).forEach { assertFalse("$it", KeyboardSelection.wantsOurs(open = false, forTextFields = true, it, handedOver = false)) }
    }
}
