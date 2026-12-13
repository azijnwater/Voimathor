package fi.voima.thor

import androidx.compose.runtime.collectAsState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import fi.voima.thor.ui.assistant.PanelSettings
import fi.voima.thor.ui.assistant.QuickTogglesEditorContent
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The toggle editor as a user drives it: switches in the list, tiles on the panel, D-pad moves. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-xxhdpi")
class ToggleEditorUiTest {
    @get:Rule val rule = createComposeRule()

    private fun show() {
        // The panel's settings live in process-wide singletons that outlive a test, so start each one from the defaults.
        val panel = PanelSettings(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        panel.runtime.resetTileOrder()
        rule.setContent {
            VoimaTheme {
                val snap = panel.snapshot.collectAsState().value
                QuickTogglesEditorContent(panel, snap) {}
            }
        }
    }

    /** Panel tiles are the first node with a title; list rows come after (the list is right of the panel). */
    private fun tile(title: String) = rule.onAllNodesWithText(title).onFirst()

    @Test fun switchAddsToPanelAndRemoves() {
        show()
        // The list is lazy; filter to the toggles not on the panel so Refresh Rate (Display) is on screen.
        rule.onAllNodesWithText("Not on the panel").onFirst().performClick()
        // Off by default: only the list row exists.
        assertEquals(1, rule.onAllNodesWithText("Refresh Rate").fetchSemanticsNodes().size)
        rule.onAllNodesWithText("Refresh Rate").onLast().performClick()
        // Added at the end; the panel turns to that page, so the tile shows (and leaves the filtered list).
        rule.waitUntil(2000) { rule.onAllNodesWithText("Refresh Rate").fetchSemanticsNodes().size == 1 && rule.onAllNodesWithContentDescription("Remove Refresh Rate").fetchSemanticsNodes().size == 1 }
        // Once on, it leaves the "not on the panel" list; remove it with the tile's minus badge instead.
        rule.onAllNodesWithContentDescription("Remove Refresh Rate").onFirst().performClick()
        rule.waitUntil(2000) { rule.onAllNodesWithContentDescription("Remove Refresh Rate").fetchSemanticsNodes().isEmpty() }
        assertEquals(1, rule.onAllNodesWithText("Refresh Rate").fetchSemanticsNodes().size)
    }

    @Test fun selectedTileMovesWithDpad() {
        show()
        // Performance sits left of Fan Control; once Fan Control moves left it is pushed one cell right.
        val before = tile("Performance").getBoundsInRoot()
        tile("Fan Control").requestFocus()
        tile("Fan Control").performKeyInput { pressKey(Key.DirectionCenter) }
        rule.onAllNodesWithText("Done").assertCountAtLeastOne()
        tile("Fan Control").performKeyInput { pressKey(Key.DirectionLeft) }
        rule.mainClock.advanceTimeBy(1000)
        val after = tile("Performance").getBoundsInRoot()
        assertTrue("pushed right: $before -> $after", after.left > before.left)
        // B drops it; the move stays.
        tile("Fan Control").performKeyInput { pressKey(Key.ButtonB) }
        rule.waitForIdle()
        assertEquals(0, rule.onAllNodesWithText("Done").fetchSemanticsNodes().size)
        assertEquals(after.left, tile("Performance").getBoundsInRoot().left)
    }

    @Test fun xRemovesFocusedTileAndFocusMovesOn() {
        show()
        tile("Fan Control").requestFocus()
        tile("Fan Control").performKeyInput { pressKey(Key.ButtonX) }
        rule.waitForIdle()
        // Gone from the panel, and Clean Memory slid into its place with focus.
        assertTrue("fan_control" !in savedOrder())
        tile("Clean Memory").assertIsFocused()
        tile("Clean Memory").performKeyInput { pressKey(Key.ButtonX) }
        rule.waitForIdle()
        assertTrue("clear_memory" !in savedOrder())
    }

    /** Saved order and the editor's title for each key (the default panel has a second page). */
    private fun savedOrder(): List<String> {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val panel = PanelSettings(ctx)
        return fi.voima.thor.ui.assistant.QuickToggleModel(panel.readSnapshot()).activeKeys
    }

    private fun title(key: String): String {
        return fi.voima.thor.panel.model.PanelTile.fromKey(key)!!.defaultLabel
    }

    /** The owner's case: page 1 is full and a tile from page 2 moves onto it with the D-pad, keeping focus. */
    @Test fun dpadMovesTileFromPageTwoOntoFullPageOne() {
        show()
        val before = savedOrder()
        assertTrue("default panel needs a second page: ${before.size}", before.size > 8)
        val key = before[8]
        val name = title(key)
        tile(name).requestFocus()
        tile(name).performKeyInput { pressKey(Key.DirectionCenter) }
        tile(name).performKeyInput { pressKey(Key.DirectionUp) }
        rule.mainClock.advanceTimeBy(1000)
        tile(name).assertIsFocused()
        tile(name).performKeyInput { pressKey(Key.ButtonB) }
        rule.waitUntil(3000) { savedOrder().indexOf(key) == 4 }
        // Page 1's last tile was pushed onto page 2; nothing was lost.
        assertEquals(before.toSet(), savedOrder().toSet())
        assertEquals(before[7], savedOrder()[8])
        tile(name).assertIsFocused()
    }

    /**
     * Touch: page 1 is scrolled out of view, as on the device. Hold a page-2 tile, drag it to the top edge of the
     * panel and hold there: the pages scroll under the finger and the tile lands on page 1.
     */
    @Test fun dragToTopEdgeScrollsAndMovesTileOntoPageOne() {
        show()
        val before = savedOrder()
        val key = before[9]
        val name = title(key)
        tile(name).performScrollTo()
        rule.waitForIdle()
        val from = tile(name).getBoundsInRoot()
        val top = rule.onAllNodesWithText("Panel").onFirst().getBoundsInRoot().bottom
        // A held drag asks for a frame every frame (the edge scroll), so drive the clock by hand.
        rule.mainClock.autoAdvance = false
        tile(name).performTouchInput {
            down(center)
            advanceEventTime(1000)
            val up = ((top - from.top).toPx() + 12.dp.toPx())
            for (step in 1..10) moveTo(center.copy(y = center.y + (up - center.y) * step / 10))
        }
        rule.mainClock.advanceTimeBy(3000)
        tile(name).performTouchInput { up() }
        rule.mainClock.advanceTimeBy(500)
        rule.mainClock.autoAdvance = true
        rule.waitUntil(3000) { savedOrder().indexOf(key) in 0..7 }
        assertEquals(before.toSet(), savedOrder().toSet())
    }

    /**
     * A tile moved with the D-pad onto a page out of view brings the pages along, so it stays on screen. Bounds in
     * root are clipped to what shows, so a tile's visible height says how much of it is in view.
     */
    @Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
    @Test fun dpadMoveScrollsThePagesToFollowTheTile() {
        show()
        val before = savedOrder()
        val name = title(before[4])
        val full = tile(name).getBoundsInRoot().let { it.bottom - it.top }
        // At the Thor's real height page 2 starts mostly out of view; otherwise this test proves nothing.
        val page2 = tile(title(before[8])).getBoundsInRoot()
        assertTrue("page 2 already in view: $page2", page2.bottom - page2.top < full * 0.5f)
        tile(name).requestFocus()
        tile(name).performKeyInput { pressKey(Key.DirectionCenter) }
        tile(name).performKeyInput { pressKey(Key.DirectionDown) }
        rule.mainClock.advanceTimeBy(1500)
        val moved = tile(name).getBoundsInRoot()
        assertTrue("moved tile not fully in view: $moved of $full", moved.bottom - moved.top >= full * 0.95f)
        tile(name).assertIsFocused()
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteractionCollection.assertCountAtLeastOne() =
        assertTrue(fetchSemanticsNodes().isNotEmpty())
}
