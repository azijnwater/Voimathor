package fi.voima.thor

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.ui.QuickToggleTileUi
import fi.voima.thor.panel.ui.ThorPanelCallbacks
import fi.voima.thor.panel.ui.ThorPanelScreen
import fi.voima.thor.panel.ui.ThorPanelUiState
import fi.voima.thor.panel.ui.TileEditUiState
import fi.voima.thor.ui.assistant.PanelSettings
import fi.voima.thor.ui.assistant.QuickToggleModel
import fi.voima.thor.ui.assistant.QuickTogglesEditorContent
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-xxhdpi")
class DualScreenTileEditorUiTest {
    @get:Rule val rule = createComposeRule()

    private val panel = PanelSettings(ApplicationProvider.getApplicationContext())

    private fun saved(): List<String> = QuickToggleModel(panel.readSnapshot()).activeKeys

    @Test
    fun panelEditModeInterceptsTapsAndNeverFiresHardwareActions() {
        var hardwareClicks = 0
        val slotTaps = mutableListOf<Pair<Int, String?>>()
        val tiles = listOf(PanelTile.WIFI, PanelTile.BLUETOOTH, PanelTile.AIRPLANE_MODE).map {
            QuickToggleTileUi(tile = it, label = it.defaultLabel, active = it == PanelTile.WIFI)
        }

        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    activeTab = 0, // Edit mode must force Settings tab (1)
                    layout = PanelLayout(columns = 4, rows = 2),
                    quickTiles = tiles,
                    tileEdit = TileEditUiState(active = true),
                ),
                callbacks = ThorPanelCallbacks(
                    onQuickTileClick = { hardwareClicks++ },
                    onEditSlotClick = { idx, key -> slotTaps += idx to key },
                ),
            )
        }

        rule.onNodeWithText("Editing").assertExists()
        assertTrue(rule.onAllNodesWithText("EDITING LAYOUT", substring = true).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithText("Wi-Fi").performClick()
        rule.onAllNodesWithText("+").onFirst().performClick()

        assertEquals(0, hardwareClicks)
        assertEquals(listOf(0 to PanelTile.WIFI.key, 3 to null), slotTaps)
    }

    @Test
    fun panelPageNumbersOfferAnEmptyPageOnceAndTakeItBack() {
        val asks = mutableListOf<Boolean>()
        var extra by mutableStateOf(false)
        // Offer '+' only when the last page is full (8 tiles on a 4x2 grid).
        val tiles = PanelTile.entries.take(8).map { QuickToggleTileUi(tile = it, label = it.defaultLabel) }
        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    layout = PanelLayout(columns = 4, rows = 2),
                    quickTiles = tiles,
                    tileEdit = TileEditUiState(active = true, extraEmptyPage = extra),
                ),
                callbacks = ThorPanelCallbacks(onEditEmptyPage = { asks += it; extra = it }),
            )
        }
        rule.onNodeWithContentDescription("Add an empty page").performClick()
        rule.onNodeWithText("2").assertExists()
        rule.onNodeWithContentDescription("Add an empty page").assertDoesNotExist()
        rule.onNodeWithContentDescription("Remove the empty page").performClick()
        rule.onNodeWithText("2").assertDoesNotExist()
        assertEquals(listOf(true, false), asks)
    }

    @Test
    fun panelEditModeShowsStatusBarEditingPillAndCircularAddSlots() {
        val tiles = listOf(QuickToggleTileUi(tile = PanelTile.WIFI, label = "Wi-Fi"))
        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    layout = PanelLayout(columns = 4, rows = 2, toggleNames = true),
                    quickTiles = tiles,
                    tileEdit = TileEditUiState(
                        active = true,
                        selectedKey = PanelTile.REFRESH_RATE.key,
                        isPickingNewTile = true,
                        selectedLabel = "Refresh Rate",
                    ),
                ),
            )
        }
        rule.onNodeWithText("Editing").assertExists()
        assertTrue(rule.onAllNodesWithText("Add").fetchSemanticsNodes().isNotEmpty())
        assertTrue(rule.onAllNodesWithText("Tap any slot", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun runtimeSetTileEditModeTracksOverlayOwnershipAndBlocksHardwareClicks() {
        val runtime = panel.runtime
        var showCalls = 0
        var hideCalls = 0
        var wasAlreadyOpen = false
        runtime.onRequestShowForTileEdit = {
            showCalls++
            !wasAlreadyOpen
        }
        runtime.onRequestHideAfterTileEdit = { hideCalls++ }
        try {
            // Case 1: Editor opens a previously hidden panel -> exiting hides it.
            wasAlreadyOpen = false
            runtime.setTileEditMode(true, initialPage = 1)
            assertTrue(runtime.tileEditState.value.active)
            assertEquals(1, runtime.activeTab.value)
            assertEquals(1, runtime.activeEditPage.value)
            assertEquals(1, showCalls)

            runtime.setTileEditMode(false)
            assertFalse(runtime.tileEditState.value.active)
            assertEquals(1, hideCalls)

            // Case 2: Panel was already open -> exiting leaves it open.
            wasAlreadyOpen = true
            runtime.setTileEditMode(true, initialPage = 0)
            assertTrue(runtime.tileEditState.value.active)
            runtime.setTileEditMode(false)
            assertFalse(runtime.tileEditState.value.active)
            assertEquals(1, hideCalls)
        } finally {
            runtime.onRequestShowForTileEdit = null
            runtime.onRequestHideAfterTileEdit = null
            runtime.setTileEditMode(false)
        }
    }

    @Test
    fun dualScreenTopEditorPicksPlacesFromDisplay4AndUndoes() {
        panel.runtime.resetTileOrder()
        panel.runtime.resetLayout()
        val before = saved()
        val refresh = PanelTile.REFRESH_RATE.key
        assertFalse(refresh in before)
        var closed = false

        rule.setContent {
            VoimaTheme {
                val snap = panel.snapshot.collectAsState().value
                QuickTogglesEditorContent(
                    panel = panel,
                    s = snap,
                    dualScreenOverride = true,
                    onClose = { closed = true },
                )
            }
        }

        rule.onNodeWithText("Tiles").assertExists()
        rule.onNodeWithText("Grid").assertExists()
        assertTrue(panel.runtime.tileEditState.value.active)

        // Grid tab houses Pages, Cols/Rows and Reset cleanly out of the way. Names can only be hidden from 5 columns,
        // so at the default 4 the Names chip is not offered.
        rule.onNodeWithText("Grid").performClick()
        rule.onNodeWithText("Cols").assertExists()
        rule.onNodeWithText("Rows").assertExists()
        rule.onNodeWithText("Names").assertDoesNotExist()
        rule.onNodeWithText("Reset").assertExists()
        rule.onNodeWithText("Tiles").performClick()

        // Search and pick Refresh Rate from Available tray
        rule.onNode(hasSetTextAction()).performTextInput("refresh")
        rule.onNodeWithText("Refresh Rate").performClick()
        rule.onNodeWithText("Tap any slot on the bottom screen to place").assertExists()
        rule.onNodeWithText("Add to Page 1").assertExists()
        assertEquals(refresh, panel.runtime.tileEditState.value.selectedKey)
        assertTrue(panel.runtime.tileEditState.value.isPickingNewTile)

        // Simulate tapping slot 2 on Display 4 -> places Refresh Rate at index 2
        rule.runOnIdle { panel.runtime.callbacks.onEditSlotClick(2, before[2]) }
        rule.waitUntil(2000) { saved().getOrNull(2) == refresh && panel.runtime.tileEditState.value.selectedKey == null }
        assertNull(panel.runtime.tileEditState.value.selectedKey)

        // Simulate tapping slot 0 on Display 4 -> selects before[0] on Display 0
        rule.runOnIdle { panel.runtime.callbacks.onEditSlotClick(0, before[0]) }
        rule.waitForIdle()
        assertEquals(before[0], panel.runtime.tileEditState.value.selectedKey)
        assertFalse(panel.runtime.tileEditState.value.isPickingNewTile)
        rule.onNodeWithText("Remove").assertExists()

        // Tap slot 1 on Display 4 -> moves before[0] to index 1
        rule.runOnIdle { panel.runtime.callbacks.onEditSlotClick(1, before[1]) }
        rule.waitUntil(2000) { saved().getOrNull(1) == before[0] }

        // Undo restores the previous order
        rule.onNodeWithText("Undo").performClick()
        rule.waitUntil(2000) { saved().getOrNull(0) == before[0] }

        // The panel's "+" beside the page numbers adds an empty page and turns to it; "−" drops it.
        val pages = TileOrder.pageCount(saved().size, panel.runtime.layout.value.perPage)
        rule.runOnIdle { panel.runtime.callbacks.onEditEmptyPage(true) }
        rule.waitUntil(2000) { panel.runtime.tileEditState.value.extraEmptyPage }
        assertEquals(pages, panel.runtime.activeEditPage.value)
        rule.runOnIdle { panel.runtime.callbacks.onEditEmptyPage(false) }
        rule.waitUntil(2000) { !panel.runtime.tileEditState.value.extraEmptyPage }

        // Done exits cleanly
        rule.onNodeWithText("Done").performClick()
        assertTrue(closed)
    }
}
