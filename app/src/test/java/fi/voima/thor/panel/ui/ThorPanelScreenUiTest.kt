package fi.voima.thor.panel.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import fi.voima.thor.panel.controls.TelemetrySnapshot
import fi.voima.thor.panel.host.LightDot
import fi.voima.thor.panel.host.LightsPanelState
import fi.voima.thor.panel.model.DisplayMode
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.Readouts
import org.junit.Assert.assertEquals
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
                ),
            )
        }

        // Display mode buttons
        rule.onNodeWithText("Top only").assertIsDisplayed().performClick()
        assertEquals(DisplayMode.TOP_ONLY, selectedMode)
        rule.onNodeWithText("Bottom only").assertIsDisplayed()
        rule.onNodeWithText("Swap Screens").assertIsDisplayed().performClick()
        assertTrue(swapClicked)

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
            sticksOn = true,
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

        rule.onNodeWithText("Stick lights").assertIsDisplayed()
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
                        cpuCurFreqGhz = 2.45f,
                        cpuMaxFreqGhz = 3.2f,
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
        rule.onNodeWithText("64℃").assertIsDisplayed().performClick()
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
                        cpuCurFreqGhz = 1.8f,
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
        rule.onNodeWithText("52℃").assertIsDisplayed()
        rule.onNodeWithText("FAN").assertIsDisplayed()
        rule.onNodeWithText("30%").assertIsDisplayed()
        rule.onNodeWithText("CPU").assertIsDisplayed()
        rule.onNodeWithText("GPU").assertIsDisplayed()
        rule.onNodeWithText("PWR").assertIsDisplayed()
        rule.onNodeWithText("RAM").assertIsDisplayed()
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
        var clockClicked = false
        var stopRecordingClicked = false

        assertEquals("0.0KB/S", formatStatusNetworkSpeed(400.0))
        assertEquals("12.5KB/S", formatStatusNetworkSpeed(12.5 * 1024.0))
        assertEquals("2.0MB/S", formatStatusNetworkSpeed(2.0 * 1024.0 * 1024.0))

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
                        networkRxBytesPerSec = 256.0, // suppressed to 0.0KB/S
                        wifiConnected = true,
                        wifiLevel = 3,
                        batteryPercent = 78,
                        batteryCharging = true,
                    ),
                ),
                callbacks = ThorPanelCallbacks(
                    onClockClick = { clockClicked = true },
                    onStopRecordingClick = { stopRecordingClicked = true },
                ),
            )
        }

        rule.onNodeWithText("16:45").assertIsDisplayed().performClick()
        assertTrue(clockClicked)

        rule.onNodeWithText("01:23").assertIsDisplayed().performClick()
        assertTrue(stopRecordingClicked)

        rule.onNodeWithText("0.0KB/S").assertIsDisplayed()
        rule.onNodeWithText("78%").assertIsDisplayed()
        rule.onNodeWithContentDescription("Bluetooth connected").assertIsDisplayed()
        rule.onNodeWithContentDescription("Wi-Fi signal").assertIsDisplayed()
    }
}
