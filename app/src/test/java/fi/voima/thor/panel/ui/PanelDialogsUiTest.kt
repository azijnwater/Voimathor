package fi.voima.thor.panel.ui

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import fi.voima.thor.panel.host.LightChip
import fi.voima.thor.panel.host.LightDot
import fi.voima.thor.panel.host.LightsPanelState
import fi.voima.thor.panel.host.PerformanceOption
import fi.voima.thor.panel.host.ReplaySaveOption
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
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
class PanelDialogsUiTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun lightsDialogShowsPreviewSticksBrightnessChipsAndMoreInVoimathor() {
        var sticksChanged: Boolean? = null
        var pickedChip: String? = null
        var openInAppCalled = false
        var dismissed = false

        val lights = LightsPanelState(
            title = "Valhalla Glow",
            sticksOn = true,
            brightness = 80,
            preview = LightDot(0xFF8800, 0x00CCFF),
            chips = listOf(
                LightChip("preset_1", "Amber", LightDot(0xFFA726, 0xFFA726)),
                LightChip("preset_2", "Cycle", LightDot(0, 0, rainbow = true)),
                LightChip("preset_3", "Frost", LightDot(0x80D8FF, 0x40C4FF)),
            ),
            selectedId = "preset_1",
        )

        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    lightsState = lights,
                    activeDialog = PanelDialog.Lights,
                ),
                callbacks = ThorPanelCallbacks(
                    onLightsSetSticks = { sticksChanged = it },
                    onLightsPickChip = { pickedChip = it },
                    onLightsOpenInApp = { openInAppCalled = true },
                    onDismissDialog = { dismissed = true },
                ),
            )
        }

        rule.onNodeWithText("Lights").assertIsDisplayed()
        rule.onNodeWithText("Valhalla Glow").assertIsDisplayed()
        rule.onNodeWithText("80 %").assertIsDisplayed()

        // Toggle Sticks switch
        rule.onNodeWithText("Sticks").assertIsDisplayed().performClick()
        assertEquals(false, sticksChanged)

        // Pick a preset chip — must NOT dismiss dialog
        rule.onNodeWithText("Cycle").assertIsDisplayed().performClick()
        assertEquals("preset_2", pickedChip)
        assertFalse(dismissed)

        // Tap "More in Voimathor" — dismisses and opens app
        rule.onNodeWithText("More in Voimathor").assertIsDisplayed().performClick()
        assertTrue(dismissed)
        assertTrue(openInAppCalled)
    }

    @Test
    fun instantReplayDialogSavesOptionAndTogglesKeepRecording() {
        var savedId = -1
        var keepRecording: Boolean? = null
        var dismissed = false

        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    replaySaveOptions = listOf(
                        ReplaySaveOption(30, "Save last 30 s"),
                        ReplaySaveOption(60, "Save last 1 min"),
                        ReplaySaveOption(300, "Save last 5 min"),
                    ),
                    replayDefaultOption = 60,
                    replayEnabled = true,
                    activeDialog = PanelDialog.InstantReplay,
                ),
                callbacks = ThorPanelCallbacks(
                    onSaveReplay = { savedId = it },
                    onReplayEnabledChange = { keepRecording = it },
                    onDismissDialog = { dismissed = true },
                ),
            )
        }

        rule.onNodeWithText("Instant replay").assertIsDisplayed()
        rule.onNodeWithText("Keep recording").assertIsDisplayed().performClick()
        assertEquals(false, keepRecording)

        rule.onNodeWithText("Save last 1 min").assertIsDisplayed().performClick()
        assertEquals(60, savedId)
        assertTrue(dismissed)
    }

    @Test
    fun screenRecordDialogHandlesAudioFpsAndTargetSelection() {
        var internalAudio: Boolean? = null
        var mic: Boolean? = null
        var fps = -1
        var startedTarget = -1
        var dismissed = false

        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    recordInternalAudio = true,
                    recordMicrophone = false,
                    recordFps = 60,
                    activeDialog = PanelDialog.ScreenRecord,
                ),
                callbacks = ThorPanelCallbacks(
                    onRecordInternalAudioChange = { internalAudio = it },
                    onRecordMicrophoneChange = { mic = it },
                    onRecordFpsChange = { fps = it },
                    onStartScreenRecord = { startedTarget = it },
                    onDismissDialog = { dismissed = true },
                ),
            )
        }

        rule.onNodeWithText("Record Screen").assertIsDisplayed()
        rule.onNodeWithText("Internal Game Audio").assertIsDisplayed().performClick()
        assertEquals(false, internalAudio)

        rule.onNodeWithText("Microphone").assertIsDisplayed().performClick()
        assertEquals(true, mic)

        rule.onNodeWithText("30 FPS").assertIsDisplayed().performClick()
        assertEquals(30, fps)

        rule.onNodeWithText("Both Screens").assertIsDisplayed().performClick()
        assertEquals(2, startedTarget)
        assertTrue(dismissed)
    }

    @Test
    fun performanceDialogShowsPowerModesAndSelectsMode() {
        var selectedPerf = -1
        val powerOptions = listOf(
            PerformanceOption(0, "Auto"),
            PerformanceOption(1, "Max"),
            PerformanceOption(2, "Balanced"),
            PerformanceOption(3, "Battery saver"),
            PerformanceOption(4, "Custom"),
        )

        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    performanceOptions = powerOptions,
                    performanceMode = 0,
                    activeDialog = PanelDialog.PerformanceMode,
                ),
                callbacks = ThorPanelCallbacks(
                    onSelectPerformanceMode = { selectedPerf = it },
                ),
            )
        }

        rule.onNodeWithText("Performance Mode").assertIsDisplayed()
        rule.onNodeWithText("Auto").assertIsDisplayed()
        rule.onNodeWithText("Max").assertIsDisplayed()
        rule.onNodeWithText("Balanced").assertIsDisplayed().performClick()
        rule.onNodeWithText("Battery saver").assertIsDisplayed()
        rule.onNodeWithText("Custom").assertIsDisplayed()
        assertEquals(2, selectedPerf)
    }

    @Test
    fun fanDialogHidesTurnedOffInHighPerformanceAndRevealsCustomSlider() {
        var selectedFan = -1
        var dismissed = false

        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    performanceMode = 2, // High Performance hides Turned Off
                    fanMode = 4,
                    customFanSpeed = 75,
                    activeDialog = PanelDialog.FanControl,
                ),
                callbacks = ThorPanelCallbacks(
                    onSelectFanMode = { selectedFan = it },
                    onDismissDialog = { dismissed = true },
                ),
            )
        }

        rule.onNodeWithText("Fan Control").assertIsDisplayed()
        rule.onAllNodesWithText("Turned Off").assertCountEquals(0)
        rule.onNodeWithText("Custom").assertIsDisplayed().performClick()
        assertEquals(6, selectedFan)
        assertFalse(dismissed)
        rule.onNodeWithText("75%").assertIsDisplayed()
    }

    @Test
    fun themeModeDialogShowsAccentSwatchesForDarkAndOledAndOmitsOsToggle() {
        var selectedTheme = -1
        var selectedAccent = 0

        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    palette = PanelThemes.resolve(PanelThemeId.DARK_OLED),
                    themeId = PanelThemeId.DARK_OLED,
                    customAccentArgb = PanelThemes.ACCENT_PRESETS.first().argb,
                    activeDialog = PanelDialog.ThemeMode,
                ),
                callbacks = ThorPanelCallbacks(
                    onSelectTheme = { selectedTheme = it },
                    onSelectCustomAccent = { selectedAccent = it },
                ),
            )
        }

        rule.onNodeWithText("Theme Mode").assertIsDisplayed()
        rule.onNodeWithText("Dark (Stock)").assertIsDisplayed()
        rule.onNodeWithText("Dark OLED").assertIsDisplayed()

        // There is no OS theme toggle
        rule.onAllNodesWithText("Inject Theme Colors into OS").assertCountEquals(0)

        // Accent swatch row is shown for Dark OLED (102)
        val amber = PanelThemes.ACCENT_PRESETS.first { it.name == "Amber" }
        rule.onNodeWithContentDescription("Amber").assertIsDisplayed().performClick()
        assertEquals(amber.argb, selectedAccent)

        rule.onNodeWithText("Dark (Stock)").performClick()
        assertEquals(PanelThemeId.STOCK_DARK, selectedTheme)
    }

    @Test
    fun closeBottomScreenTipDialogConfirmsWithDoNotShowAgain() {
        var confirmedFlag: Boolean? = null
        var dismissed = false

        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    activeDialog = PanelDialog.CloseBottomScreenTip,
                ),
                callbacks = ThorPanelCallbacks(
                    onConfirmCloseBottomScreen = { confirmedFlag = it },
                    onDismissDialog = { dismissed = true },
                ),
            )
        }

        rule.onNodeWithText("Tip").assertIsDisplayed()
        rule.onNodeWithText("Do not show again").assertIsDisplayed().performClick()
        rule.onNodeWithText("Confirm").assertIsDisplayed().performClick()

        assertEquals(true, confirmedFlag)
        assertTrue(dismissed)
    }
}
