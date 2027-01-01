package fi.voima.thor.panel.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import fi.voima.thor.panel.controls.TelemetrySnapshot
import fi.voima.thor.panel.host.LightDot
import fi.voima.thor.panel.host.LightsPanelState
import fi.voima.thor.panel.model.DisplayMode
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.Readouts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w827dp-h720dp-land-hdpi")
class ThorPanelScreenUiTest {
    @get:Rule
    val rule = createComposeRule()

    private fun sampleTiles(count: Int): List<QuickToggleTileUi> =
        PanelTile.entries.take(count).map { tile ->
            QuickToggleTileUi(
                tile = tile,
                label = tile.defaultLabel,
                active = tile == PanelTile.WIFI,
            )
        }

    @Test
    fun modePageDefaultShowsDisplayModesSlidersAndNavBar() {
        var selectedMode = -1
        var swapClicked = false
        var swapHeld = false

        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    activeTab = 0,
                    showSwapScreensButton = true,
                    displayMode = DisplayMode.DUAL,
                ),
                callbacks = ThorPanelCallbacks(
                    onSelectDisplayMode = { selectedMode = it },
                    onSwapScreensClick = { swapClicked = true },
                    onSwapScreensLongClick = { swapHeld = true },
                ),
            )
        }

        // Display mode buttons
        rule.onNodeWithText("Top Only").assertIsDisplayed().performClick()
        assertEquals(DisplayMode.TOP_ONLY, selectedMode)
        rule.onNodeWithText("Bottom Only").assertIsDisplayed()
        rule.onNodeWithText("Swap Screens").assertIsDisplayed().performClick()
        assertTrue(swapClicked)
        rule.onNodeWithText("Swap Screens").performTouchInput { longClick() }
        assertTrue(swapHeld)

        // Brightness + Volume sliders share Dual/Top/Bottom Screen labels
        rule.onAllNodesWithText("Top Screen").assertCountEquals(2)
        rule.onAllNodesWithText("Bottom Screen").assertCountEquals(2)

        // Nav bar shows all 4 items
        rule.onNodeWithText("Mode").assertIsDisplayed()
        rule.onNodeWithText("Tasks").assertIsDisplayed()
        rule.onNodeWithText("Settings").assertIsDisplayed()
        rule.onNodeWithText("Edit").assertIsDisplayed()
    }

    @Test
    fun modePageHiddenWhenAllModeSectionsOffHidesModeNavButton() {
        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    activeTab = 0,
                    layout = PanelLayout(
                        displayModes = false,
                        brightness = false,
                        volume = false,
                    ),
                    quickTiles = sampleTiles(4),
                ),
            )
        }

        // Mode nav button disappears and panel renders Settings page
        rule.onAllNodesWithText("Mode").assertCountEquals(0)
        rule.onNodeWithText("Settings").assertIsDisplayed()
        rule.onNodeWithText("CURRENT FPS").assertIsDisplayed()
    }

    @Test
    fun modePageStickLightsSliderUsesLightsPanelContractState() {
        val lights = LightsPanelState(
            title = "Aurora",
            sticks = fi.voima.thor.lights.Sticks.BOTH,
            brightness = 72,
            preview = LightDot(0x00FFAA, 0x0088FF),
            chips = emptyList(),
            selectedId = null,
        )

        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    activeTab = 0,
                    showStickLightsSlider = true,
                    lightsState = lights,
                ),
            )
        }

        rule.onNodeWithText("Stick Lights").assertIsDisplayed()
    }

    @Test
    fun settingsPageFullReadoutsAndFpsCard() {
        var refreshToggled = false
        var tempToggled = false
        var clickedTile: PanelTile? = null

        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    activeTab = 1,
                    layout = PanelLayout.STANDARD,
                    refreshRateHz = 120,
                    telemetry = TelemetrySnapshot(
                        fps = 118,
                        cpuTempC = 64f,
                        fanPercent = 45,
                        cpuCurFreqMhz = 2450f,
                        cpuMaxFreqMhz = 3200f,
                        gpuCurFreqMhz = 520f,
                        gpuMaxFreqMhz = 680f,
                        powerWatts = 11.4f,
                        ramUsedGb = 7.2f,
                        ramTotalGb = 12f,
                    ),
                    quickTiles = sampleTiles(8),
                ),
                callbacks = ThorPanelCallbacks(
                    onToggleRefreshRate = { refreshToggled = true },
                    onToggleTempUnit = { tempToggled = true },
                    onQuickTileClick = { clickedTile = it },
                ),
            )
        }

        rule.onNodeWithText("120 HZ MODE").assertIsDisplayed().performClick()
        assertTrue(refreshToggled)
        rule.onNodeWithText("CURRENT FPS").assertIsDisplayed()

        // Full readouts: TEMP, FAN, and 4 ring gauges
        rule.onNodeWithText("TEMP").assertIsDisplayed()
        rule.onNodeWithText("64°C").assertIsDisplayed().performClick()
        assertTrue(tempToggled)
        rule.onNodeWithText("FAN").assertIsDisplayed()
        rule.onNodeWithText("45%").assertIsDisplayed()
        rule.onNodeWithText("CPU").assertIsDisplayed()
        rule.onNodeWithText("GPU").assertIsDisplayed()
        rule.onNodeWithText("PWR").assertIsDisplayed()
        rule.onNodeWithText("RAM").assertIsDisplayed()

        // Clicking a quick tile triggers callback
        rule.onNodeWithText(PanelTile.CLEAR_MEMORY.defaultLabel).assertIsDisplayed().performClick()
        assertEquals(PanelTile.CLEAR_MEMORY, clickedTile)
    }

    @Test
    fun settingsPageOneLineReadoutsAndFpsCardOff() {
        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    activeTab = 1,
                    layout = PanelLayout.MORE, // 6x3, names on, FPS card off, ONE-LINE readouts
                    telemetry = TelemetrySnapshot(
                        cpuTempC = 52f,
                        fanPercent = 30,
                        cpuCurFreqMhz = 1800f,
                        gpuCurFreqMhz = 340f,
                        powerWatts = 8.5f,
                        ramUsedGb = 5.4f,
                    ),
                    quickTiles = sampleTiles(6),
                ),
            )
        }

        rule.onAllNodesWithText("CURRENT FPS").assertCountEquals(0)
        rule.onNodeWithText("TEMP").assertIsDisplayed()
        rule.onNodeWithText("52°C").assertIsDisplayed()
        rule.onNodeWithText("FAN").assertIsDisplayed()
        rule.onNodeWithText("30%").assertIsDisplayed()
        rule.onNodeWithText("CPU").assertIsDisplayed()
        rule.onNodeWithText("GPU").assertIsDisplayed()
        rule.onNodeWithText("PWR").assertIsDisplayed()
        rule.onNodeWithText("RAM").assertIsDisplayed()
        rule.onNodeWithText("1800 MHz").assertIsDisplayed()
        rule.onNodeWithText("340 MHz").assertIsDisplayed()
        rule.onNodeWithText("8.5 W").assertIsDisplayed()
        rule.onNodeWithText("5.4 GB").assertIsDisplayed()
    }

    @Test
    fun chargingPowerReadsAsChargingAndTilesHaveNoSecondLine() {
        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    activeTab = 1,
                    layout = PanelLayout.STANDARD,
                    telemetry = TelemetrySnapshot(cpuCurFreqMhz = 2960f, gpuCurFreqMhz = 680f, powerWatts = -2.57f),
                    quickTiles = listOf(
                        QuickToggleTileUi(PanelTile.FAN_CONTROL, label = "Smart Mode", active = true),
                        QuickToggleTileUi(PanelTile.CLEAR_MEMORY),
                    ),
                ),
            )
        }

        assertTrue(rule.onAllNodesWithText("Charging", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(rule.onAllNodesWithText("2.57", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        rule.onAllNodesWithText("-2.57", useUnmergedTree = true).assertCountEquals(0)
        assertTrue(rule.onAllNodesWithText("2960", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(rule.onAllNodesWithText("Smart Mode", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun settingsPageOffReadoutsAndToggleNamesOffUsesContentDescriptions() {
        var clickedTile: PanelTile? = null
        val tiles = sampleTiles(4)

        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    activeTab = 1,
                    layout = PanelLayout.MOST, // 7x4, names off, FPS card off, OFF readouts
                    quickTiles = tiles,
                ),
                callbacks = ThorPanelCallbacks(
                    onQuickTileClick = { clickedTile = it },
                ),
            )
        }

        rule.onAllNodesWithText("TEMP").assertCountEquals(0)
        rule.onAllNodesWithText("CURRENT FPS").assertCountEquals(0)
        // Labels are hidden as visible text, preserved as accessibility contentDescription
        rule.onAllNodesWithText(tiles.first().label).assertCountEquals(0)
        rule.onNodeWithContentDescription(tiles.first().label).assertIsDisplayed().performClick()
        assertEquals(tiles.first().tile, clickedTile)
    }

    @Test
    fun settingsPagePaginationShowsSecondPageTilesWhenStartedOnPage1() {
        // 4x2 = 8 tiles per page; 12 tiles -> 2 pages
        val tiles = sampleTiles(12)

        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    activeTab = 1,
                    layout = PanelLayout.STANDARD,
                    initialQuickTogglePage = 1,
                    quickTiles = tiles,
                ),
            )
        }

        // Tile #9 (index 8) is on page 2
        rule.onNodeWithText(tiles[8].label).assertIsDisplayed()
    }

    @Test
    fun statusBarClockRecordingBadgeAndNetworkSpeedSuppression() {
        var stopRecordingClicked = false

        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    activeTab = 0,
                    statusBar = PanelStatusBarState(
                        clockText = "16:45",
                        isRecording = true,
                        recordingElapsedText = "01:23",
                        bluetoothConnected = true,
                        networkConnected = true,
                        networkRxBytesPerSec = 256.0, // suppressed to 0 KB/s
                        wifiConnected = true,
                        wifiLevel = 3,
                        batteryPercent = 78,
                        batteryCharging = true,
                    ),
                ),
                callbacks = ThorPanelCallbacks(
                    onStopRecordingClick = { stopRecordingClicked = true },
                ),
            )
        }

        rule.onNodeWithText("16:45").assertIsDisplayed().assertHasNoClickAction()

        rule.onNodeWithText("01:23").assertIsDisplayed().performClick()
        assertTrue(stopRecordingClicked)

        rule.onNodeWithText("0 KB/s").assertIsDisplayed()
        rule.onNodeWithText("78%").assertIsDisplayed()
        rule.onNodeWithContentDescription("Bluetooth connected").assertIsDisplayed()
        rule.onNodeWithContentDescription("Wi-Fi signal").assertIsDisplayed()
    }

    @Test
    fun oledIdleAutoDimConsumesOnlyTheWakeTap() {
        rule.mainClock.autoAdvance = false
        var selectedMode = -1

        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    activeTab = 0,
                    oledIdleAutoDim = true,
                    displayMode = DisplayMode.DUAL,
                ),
                callbacks = ThorPanelCallbacks(
                    onSelectDisplayMode = { selectedMode = it },
                ),
            )
        }
        rule.mainClock.advanceTimeBy(100)
        rule.waitForIdle()

        // Not dimmed before 60 s.
        rule.mainClock.advanceTimeBy(59_000)
        rule.waitForIdle()
        rule.onAllNodesWithTag(OLED_DIM_SCRIM_TAG).assertCountEquals(0)

        // Dim scrim engages after 60 s of inactivity.
        rule.mainClock.advanceTimeBy(2_000)
        rule.waitForIdle()
        rule.onNodeWithTag(OLED_DIM_SCRIM_TAG).assertIsDisplayed()

        // First tap wakes the panel only and does NOT activate the underlying button.
        rule.onNodeWithText("Top Only").performTouchInput { click() }
        rule.mainClock.advanceTimeBy(300)
        rule.waitForIdle()
        assertEquals(-1, selectedMode)
        rule.onAllNodesWithTag(OLED_DIM_SCRIM_TAG).assertCountEquals(0)

        // Second tap acts normally.
        rule.onNodeWithText("Top Only").performTouchInput { click() }
        rule.waitForIdle()
        assertEquals(DisplayMode.TOP_ONLY, selectedMode)

        // Another 60 s of inactivity re-engages dim scrim.
        rule.mainClock.advanceTimeBy(61_000)
        rule.waitForIdle()
        rule.onNodeWithTag(OLED_DIM_SCRIM_TAG).assertIsDisplayed()
    }

    @Test
    fun oledIdleAutoDimSuppressedDuringTileEditAndSetupPreview() {
        rule.mainClock.autoAdvance = false

        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    activeTab = 1,
                    oledIdleAutoDim = true,
                    setupPreviewActive = true,
                    quickTiles = sampleTiles(4),
                ),
            )
        }
        rule.mainClock.advanceTimeBy(70_000)
        rule.waitForIdle()
        rule.onAllNodesWithTag(OLED_DIM_SCRIM_TAG).assertCountEquals(0)
    }

    private fun unusedCalls(state: ThorPanelUiState): List<Boolean> {
        rule.mainClock.autoAdvance = false
        val calls = mutableListOf<Boolean>()
        rule.setContent { ThorPanelScreen(state = state, callbacks = ThorPanelCallbacks(onUnusedChanged = { calls += it })) }
        rule.mainClock.advanceTimeBy(100)
        return calls
    }

    @Test
    fun twoMinutesWithoutATouchLeaveThePanelUnused() {
        val calls = unusedCalls(ThorPanelUiState(activeTab = 0, bottomOffWhenIdle = true))
        rule.mainClock.advanceTimeBy(90_000)
        rule.onNodeWithText("Top Only").performTouchInput { click() }
        rule.mainClock.advanceTimeBy(119_000)
        rule.onAllNodesWithTag(OLED_DIM_SCRIM_TAG).assertCountEquals(0)
        assertEquals("the touch starts the time again", emptyList<Boolean>(), calls)
        rule.mainClock.advanceTimeBy(2_000)
        assertEquals(listOf(true), calls)

        rule.onNodeWithText("Top Only").performTouchInput { click() }
        rule.mainClock.advanceTimeBy(100)
        assertEquals(listOf(true, false), calls)
    }

    @Test
    fun theDimmingComesAMinuteBeforeTheScreenGoesOff() {
        val calls = unusedCalls(ThorPanelUiState(activeTab = 0, oledIdleAutoDim = true, bottomOffWhenIdle = true))
        rule.mainClock.advanceTimeBy(61_000)
        rule.waitForIdle()
        rule.onNodeWithTag(OLED_DIM_SCRIM_TAG).assertIsDisplayed()
        assertEquals(emptyList<Boolean>(), calls)
        rule.mainClock.advanceTimeBy(60_000)
        assertEquals(listOf(true), calls)
    }

    @Test
    fun anUntouchedPanelIsLeftAloneByDefaultAndInSetup() {
        var state by mutableStateOf(ThorPanelUiState(activeTab = 1, oledIdleAutoDim = true, quickTiles = sampleTiles(4)))
        rule.mainClock.autoAdvance = false
        val calls = mutableListOf<Boolean>()
        rule.setContent { ThorPanelScreen(state = state, callbacks = ThorPanelCallbacks(onUnusedChanged = { calls += it })) }
        rule.mainClock.advanceTimeBy(300_000)
        state = state.copy(bottomOffWhenIdle = true, setupPreviewActive = true)
        rule.mainClock.advanceTimeBy(300_000)
        assertEquals(emptyList<Boolean>(), calls)
    }

    /** Setup's part stays below the player's panel, so it is there at once when that closes. */
    @Test
    fun thePlayersPanelOpensOverSetupsPart() {
        rule.mainClock.autoAdvance = false
        val setup = SetupCompanionState(active = true, kind = SetupCompanionKind.SLEEP)
        var state by mutableStateOf(ThorPanelUiState(activeTab = 1, quickTiles = sampleTiles(4), setupCompanion = setup))
        rule.setContent { ThorPanelScreen(state = state) }
        rule.mainClock.advanceTimeBy(500)
        rule.onAllNodesWithTag(OLED_SHIFT_CONTENT_TAG).assertCountEquals(0)

        state = state.copy(panelOverSetup = true)
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithTag(OLED_SHIFT_CONTENT_TAG).assertIsDisplayed()

        state = state.copy(panelOverSetup = false)
        rule.mainClock.advanceTimeBy(500)
        rule.onAllNodesWithTag(OLED_SHIFT_CONTENT_TAG).assertCountEquals(0)
    }
}
