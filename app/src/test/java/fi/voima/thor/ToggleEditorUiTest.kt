package fi.voima.thor

import androidx.compose.runtime.collectAsState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.ui.assistant.PanelSettings
import fi.voima.thor.ui.assistant.QuickToggleModel
import fi.voima.thor.ui.assistant.QuickTogglesEditorContent
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The tile editor as an owner drives it: one board page, the Available tray, taps, drags and the controller. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-xxhdpi")
class ToggleEditorUiTest {
    @get:Rule val rule = createComposeRule()

    private val panel = PanelSettings(ApplicationProvider.getApplicationContext())

    private fun show() {
        // The panel's settings live in process-wide singletons that outlive a test, so start each one from the defaults.
        panel.runtime.resetTileOrder()
        panel.runtime.resetLayout()
        rule.setContent {
            VoimaTheme {
                val snap = panel.snapshot.collectAsState().value
                QuickTogglesEditorContent(panel, snap) {}
            }
        }
    }

    private fun saved(): List<String> = QuickToggleModel(panel.readSnapshot()).activeKeys
    private fun title(key: String) = PanelTile.fromKey(key)!!.defaultLabel
    private fun node(text: String) = rule.onNodeWithText(text)
    /** A board cell (cells carry their page and position; tray chips and rows do not). */
    private fun tile(text: String) = rule.onNode(androidx.compose.ui.test.hasText(text) and
        androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.StateDescription))
    private fun gone(text: String) = rule.onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes().isEmpty()
    private fun center(n: SemanticsNodeInteraction): Offset = with(rule.density) {
        val b = n.getBoundsInRoot()
        Offset(((b.left + b.right) / 2).toPx(), ((b.top + b.bottom) / 2).toPx())
    }
    private fun key(k: Key) = rule.onRoot().performKeyInput { pressKey(k) }

    /** The owner's case: Refresh Rate from Available goes in before the fourth tile; page 1's last tile spills over. */
    @Test fun trayFiltersAndPlacesBeforeTheTappedTile() {
        show()
        val before = saved()
        val refresh = PanelTile.REFRESH_RATE.key
        assertFalse(refresh in before)
        rule.onNode(hasSetTextAction()).performTextInput("refresh")
        node("1 result").assertExists()
        node("Refresh Rate").performClick()
        node("Add at end").assertExists()
        tile(title(before[3])).performClick()
        rule.waitUntil(2000) { saved().getOrNull(3) == refresh }
        assertEquals(before.take(3) + refresh + before.drop(3), saved())
        // The footer names the tile pushed onto page 2.
        rule.onNode(androidx.compose.ui.test.hasText("${title(before[7])} moved to page 2", substring = true)).assertExists()
        node("Undo").performClick()
        rule.waitUntil(2000) { saved() == before }
    }

    @Test fun tapMovesToTheChosenCellAndCancelKeepsOrder() {
        show()
        val before = saved()
        tile(title(before[1])).performClick()
        node("Cancel").performClick()
        rule.waitForIdle()
        assertEquals(before, saved())
        tile(title(before[1])).performClick()
        tile(title(before[0])).performClick()
        rule.waitUntil(2000) { saved().take(2) == listOf(before[1], before[0]) }
        assertEquals(before.drop(2), saved().drop(2))
    }

    /** A held tile dragged onto page 2's chip turns the board, then lands on the cell it is dropped on. */
    @Test fun dragCarriesATileAcrossPages() {
        show()
        val before = saved()
        assertTrue("default panel needs a second page: ${before.size}", before.size > 10)
        val start = center(tile(title(before[1])))
        val chip = center(node("2 · ${(before.size - 8).coerceAtMost(8)}"))
        rule.mainClock.autoAdvance = false
        rule.onRoot().performTouchInput { down(start) }
        rule.mainClock.advanceTimeBy(1000)
        rule.onRoot().performTouchInput { moveTo(start + Offset(4f, 4f)); moveTo(chip) }
        // Let the hover reach composition before the dwell clock starts.
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1500)
        // Still held over the chip, which is already the current page, so letting the clock run turns nothing further.
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        // Page 2 shows with the held tile on its first cell; before[10] now sits at index 10.
        val drop = center(tile(title(before[10])))
        rule.onRoot().performTouchInput { moveTo(drop); up() }
        rule.waitUntil(3000) { saved().indexOf(before[1]) == 10 }
        assertEquals(before - before[1], saved() - before[1])
    }

    @Test fun controllerMovesAcrossPagesAndXRemovesWithFocusRecovery() {
        show()
        val before = saved()
        tile(title(before[4])).requestFocus()
        key(Key.DirectionCenter)
        key(Key.DirectionDown)
        rule.waitForIdle()
        node("2 · ${(before.size - 8).coerceAtMost(8)}").assertExists()
        tile(title(before[4])).assertIsFocused()
        key(Key.DirectionCenter)
        rule.waitUntil(2000) { saved().indexOf(before[4]) == 8 }
        assertEquals(before[8], saved()[7])
        assertEquals(before[9], saved()[9])

        // X removes the focused tile; its successor slides in and takes focus.
        val now = saved()
        key(Key.ButtonL1)
        tile(title(now[1])).requestFocus()
        key(Key.ButtonX)
        rule.waitUntil(2000) { now[1] !in saved() }
        tile(title(now[2])).assertIsFocused()
    }

    @Test fun resetCanBeUndone() {
        show()
        val before = saved()
        tile(title(before[1])).performClick()
        tile(title(before[0])).performClick()
        rule.waitUntil(2000) { saved().first() == before[1] }
        val edited = saved()
        node("More").performClick()
        node("Reset tiles").performClick()
        node("Restore default tiles? Grid and appearance stay the same.").assertExists()
        node("Reset").performClick()
        rule.waitUntil(2000) { saved() == before }
        node("Undo").performClick()
        rule.waitUntil(2000) { saved() == edited }
    }

    @Test fun lastTileCannotBeRemoved() {
        val supported = panel.runtime.uiState.value.availableTileKeys
        show()
        val only = saved().first()
        panel.runtime.prefs.updateTiles(supported) { s -> s.copy(disabled = s.order.toSet() - only) }
        rule.waitUntil(2000) { !gone("1 tile · 1 page") }
        tile(title(only)).performClick()
        node("Keep at least one tile").assertExists()
        assertTrue(gone("Remove"))
        node("Cancel").performClick()
        tile(title(only)).requestFocus()
        key(Key.ButtonX)
        node("Keep at least one tile").assertExists()
        assertEquals(listOf(only), saved())
    }

    @Test fun tilesOfferAccessibleMoveAndRemove() {
        show()
        val before = saved()
        val actions = tile(title(before[0])).fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val labels = actions.map { it.label }
        assertTrue(labels.toString(), labels.containsAll(listOf("Move after", "Move to page 2", "Remove")))
        assertFalse("first tile has nothing before it", "Move before" in labels)
        rule.runOnIdle { actions.first { it.label == "Move after" }.action() }
        rule.waitUntil(2000) { saved().take(2) == listOf(before[1], before[0]) }
    }

    /** Grid & labels reflows the board at once, previews the edited page and undoes on its own. */
    @Test fun gridChangesReflowTheBoardAndUndo() {
        show()
        val tiles = saved().size
        node("Grid & labels").performClick()
        node("Columns").requestFocus()
        key(Key.DirectionLeft)
        rule.waitUntil(2000) { panel.runtime.layout.value.shownColumns == 3 }
        node("Page 1 of ${(tiles + 5) / 6}").assertExists()
        node("Preview panel").performClick()
        node("Show board").assertExists()
        node("Undo").performClick()
        rule.waitUntil(2000) { panel.runtime.layout.value.shownColumns == 4 }
        assertEquals(tiles, saved().size)
    }

    @Test fun capturedOrderPacksOnlySupportedTiles() {
        val keys = PanelTile.defaultOrder
        val supported = keys.take(24).toSet()
        val active = QuickToggleModel.activeKeys(keys, setOf(keys[3]), supported)
        assertEquals(listOf(8, 8, 7), active.chunked(8).map { it.size })
        assertEquals(keys[23], active.last())
        assertEquals(3, TileOrder.pageCount(active.size, 8))
    }
}
