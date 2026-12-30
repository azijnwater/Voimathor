package fi.voima.thor.ui.screens

import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.ButtonPress
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.replay.CaptureShortcuts
import fi.voima.thor.replay.ControllerShortcut
import fi.voima.thor.ui.assistant.PanelSettings
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ShortcutBookTest {
    private var list = emptyList<ControllerShortcut>()
    private var panel: Pair<ButtonPress, ShortcutPick?>? = null
    private val leave = ShortcutPick(ShortcutAction.LEAVE)
    private val shot = ShortcutPick(ShortcutAction.SCREENSHOT)

    private fun book(two: Boolean = false) = ShortcutBook(
        PanelSettings(ApplicationProvider.getApplicationContext()).readSnapshot(), list, two,
        writePanel = { press, pick -> panel = press to pick }, writeShortcuts = { list = it },
    )

    private fun set(button: Int, press: ButtonPress, pick: ShortcutPick?) = book().let { it.set(it.slot(setOf(button), press), pick) }

    /** Leave is offered once for every way to press every button: as what it does unset, or next to that. */
    @Test fun everyButtonOffersItOnceUnlessTheThorsOwnIsTheSame() {
        for (two in listOf(false, true)) for (button in CaptureShortcuts.BUTTONS) for (press in ButtonPress.entries) {
            for (filled in listOf(emptyList(), listOf(ControllerShortcut(1, shot, setOf(button), ButtonPress.CLICK)))) {
                list = filled.filter { button != CaptureShortcuts.KEY_AYN }
                val book = book(two)
                val slot = book.slot(setOf(button), press)
                val times = listOf(book.unsetLeaves(slot), book.canLeave(slot)).count { it }
                val same = button == CaptureShortcuts.KEY_BACK && press == ButtonPress.CLICK
                assertEquals("$button $press two=$two ${filled.size}", if (same) 0 else 1, times)
            }
        }
    }

    @Test fun combinationsDontOfferIt() {
        val slot = book().slot(setOf(314, 315), ButtonPress.HOLD)
        assertEquals(false to false, book().unsetLeaves(slot) to book().canLeave(slot))
    }

    @Test fun theAynButtonStoresItAsNoAction() {
        set(CaptureShortcuts.KEY_AYN, ButtonPress.HOLD, leave)
        assertEquals(ButtonPress.HOLD to null, panel)
    }

    @Test fun aButtonWithNothingElseLeavesTheList() {
        set(304, ButtonPress.CLICK, shot)
        set(304, ButtonPress.HOLD, leave)
        assertEquals(2, list.size)
        set(304, ButtonPress.CLICK, null)
        assertEquals(emptyList<ControllerShortcut>(), list)
        set(CaptureShortcuts.KEY_HOME, ButtonPress.CLICK, leave)
        assertEquals("on Home it is a choice", 1, list.size)
    }
}
