package fi.voima.thor.panel.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import fi.voima.thor.lights.Sticks
import fi.voima.thor.panel.host.HostTileOption
import fi.voima.thor.panel.host.HostTileState
import fi.voima.thor.panel.host.LightChip
import fi.voima.thor.panel.host.LightDot
import fi.voima.thor.panel.host.LightsPanelState
import fi.voima.thor.panel.host.PanelGameScope
import fi.voima.thor.panel.host.PerformanceOption
import fi.voima.thor.panel.host.ReplaySaveOption
import fi.voima.thor.panel.theme.PanelStyle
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
        var sticksChanged: Sticks? = null
        var pickedChip: String? = null
        var openInAppCalled = false
        var dismissed = false

        val lights = LightsPanelState(
            title = "Aurora Glow",
            sticks = Sticks.BOTH,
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
        rule.onNodeWithText("Aurora Glow").assertIsDisplayed()
        rule.onNodeWithText("80%").assertIsDisplayed()

        // Without Voimathor's own lights there are no colours to pick, and one switch for both sticks
        rule.onNodeWithText("Colors").assertDoesNotExist()
        rule.onNodeWithText("Sticks").assertIsDisplayed().performClick()
        assertEquals(Sticks.OFF, sticksChanged)

        // Pick a preset chip — must NOT dismiss dialog
        rule.onNodeWithText("Cycle").assertIsDisplayed().performClick()
        assertEquals("preset_2", pickedChip)
        assertFalse(dismissed)

        // Tap "Open Lights on top screen" — dismisses and opens app
        rule.onNodeWithText("Open Lights on top screen").assertIsDisplayed().performClick()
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

        rule.onNodeWithText("Instant Replay").assertIsDisplayed()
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
    fun fanDialogHidesOffInHighPerformanceAndRevealsCustomSlider() {
        var selectedFan = -1
        var dismissed = false

        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    performanceMode = 2, // High Performance hides Off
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
        rule.onAllNodesWithText("Off").assertCountEquals(0)
        rule.onAllNodesWithText("Thor's own modes").assertCountEquals(1)
        rule.onNodeWithText("Custom").assertIsDisplayed().performClick()
        assertEquals(6, selectedFan)
        assertFalse(dismissed)
        rule.onNodeWithText("75%").assertIsDisplayed()
        // The handle's position matches the label: 75 on a 0..100 track.
        rule.onAllNodes(hasProgressBarRangeInfo(ProgressBarRangeInfo(75f, 0f..100f))).assertCountEquals(1)
    }

    private var fan by mutableStateOf(
        ThorPanelUiState(
            fanMode = 6,
            customFanSpeed = 73,
            fanOptions = listOf(PerformanceOption(1, "Quiet"), PerformanceOption(6, "Custom")),
            activeDialog = PanelDialog.FanControl,
        ),
    )
    private val fanCalls = mutableListOf<String>()

    /** The fan dialog with a finger on its slider that has moved and stays down. */
    private fun holdTheFanSlider() {
        rule.setContent {
            ThorPanelScreen(
                state = fan,
                callbacks = ThorPanelCallbacks(
                    onSelectFanMode = { fanCalls += "mode $it" },
                    onCustomFanSpeedChange = { _, temporary -> fanCalls += if (temporary) "drag" else "save" },
                ),
            )
        }
        rule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo(73f, 0f..100f))).performTouchInput {
            down(center)
            repeat(4) { moveBy(Offset(20f, 0f)) }
        }
        rule.waitForIdle()
        assertEquals("drag", fanCalls.last())
    }

    @Test
    fun aFanModePickedWithAFingerOnTheSliderStays() {
        holdTheFanSlider()
        rule.onNodeWithText("Quiet").performTouchInput {
            down(1, center)
            up(1)
        }
        rule.waitForIdle()
        assertEquals("mode 1", fanCalls.last())
    }

    @Test
    fun aFanModeFromAShortcutStaysWithAFingerOnTheSlider() {
        holdTheFanSlider()
        fan = fan.copy(fanMode = 1)
        rule.waitForIdle()
        assertEquals("drag", fanCalls.last())
    }

    @Test
    fun aFanDialogThatClosesUnderTheFingerSavesTheSpeed() {
        holdTheFanSlider()
        fan = fan.copy(activeDialog = null)
        rule.waitForIdle()
        assertEquals("save", fanCalls.last())
    }

    @Test
    fun fanDialogOmitsThorsOwnCaptionForVoimathorModes() {
        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    fanMode = 1,
                    fanOptions = listOf(PerformanceOption(1, "Auto"), PerformanceOption(0, "Off")),
                    activeDialog = PanelDialog.FanControl,
                ),
                callbacks = ThorPanelCallbacks(),
            )
        }

        assertTrue(rule.onAllNodesWithText("Auto", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        rule.onAllNodesWithText("Thor's own modes").assertCountEquals(0)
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
        rule.onNodeWithText("Voimathor").assertIsDisplayed()
        rule.onNodeWithText("Dark OLED").assertIsDisplayed()
        // Every theme is offered, the same list in both styles; the stock ones come last.
        rule.onNodeWithText("Stock Dark").assertExists()
        rule.onNodeWithText("Sakura").assertExists()

        // Accent swatch row is shown for Dark OLED (102)
        val amber = PanelThemes.ACCENT_PRESETS.first { it.name == "Amber" }
        rule.onNodeWithContentDescription("Amber").assertIsDisplayed().performClick()
        assertEquals(amber.argb, selectedAccent)

        rule.onNodeWithText("Voimathor").performClick()
        assertEquals(PanelThemeId.VOIMATHOR, selectedTheme)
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

        rule.onNodeWithText("Turn Off Bottom Screen").assertIsDisplayed()
        rule.onNodeWithText("Do not show again").assertIsDisplayed().performClick()
        rule.onNodeWithText("Turn Off").assertIsDisplayed().performClick()

        assertEquals(true, confirmedFlag)
        assertTrue(dismissed)
    }

    @Test
    fun screenshotChoicesCaptureAtOnceWithNoDefaultToggle() {
        var captured: Pair<Int, Boolean>? = null
        var dismissed = false
        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(activeDialog = PanelDialog.Screenshot, screenshotCombineBoth = true),
                callbacks = ThorPanelCallbacks(
                    onCaptureScreenshot = { target, join -> captured = target to join },
                    onDismissDialog = { dismissed = true },
                ),
            )
        }
        rule.onNodeWithText("Capture Screenshot").assertIsDisplayed()
        rule.onNodeWithText("Join Both Screens").assertIsDisplayed()
        rule.onNodeWithContentDescription("Capture Bottom Screen").assertIsDisplayed().performClick()
        rule.mainClock.advanceTimeBy(500)
        assertEquals(1 to true, captured)
        assertTrue(dismissed)
    }

    @Test
    fun voimaStyleWritesTheSameDialogInSentenceCase() {
        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(activeDialog = PanelDialog.Screenshot, style = PanelStyle.VOIMA),
                callbacks = ThorPanelCallbacks(),
            )
        }
        rule.onNodeWithText("Screenshot").assertIsDisplayed()
        rule.onNodeWithText("Bottom screen").assertIsDisplayed()
        rule.onNodeWithText("Join both screens").assertIsDisplayed()
        rule.onAllNodesWithText("Bottom Screen").assertCountEquals(0)
    }

    @Test
    fun performanceDialogSelectsUseGlobalUntilAGameChoiceIsMade() {
        val options = listOf(
            PerformanceOption(1, "Auto"),
            PerformanceOption(0, "Balanced"),
            PerformanceOption(2, "Max"),
        )
        val global = PerformanceOption(PanelGameScope.GENERAL, "Use global (Balanced)")
        var uiState by mutableStateOf(
            ThorPanelUiState(
                performanceOptions = options,
                performanceMode = 0,
                gameScope = PanelGameScope(generalMode = global, modeUsesGlobal = true),
                activeDialog = PanelDialog.PerformanceMode,
            ),
        )
        rule.setContent { ThorPanelScreen(state = uiState, callbacks = ThorPanelCallbacks()) }
        rule.onNodeWithText("This game").assertIsDisplayed()
        rule.onNodeWithText("Use global (Balanced)").assertIsDisplayed().assertIsSelected()
        rule.onNodeWithText("Balanced").assertIsNotSelected()

        // Picking Max keeps Use global in place and moves only the selection.
        uiState = uiState.copy(performanceMode = 2, gameScope = PanelGameScope(generalMode = global, modeUsesGlobal = false))
        rule.waitForIdle()
        rule.onNodeWithText("Use global (Balanced)").assertIsDisplayed().assertIsNotSelected()
        rule.onNodeWithText("Max").assertIsSelected()
    }

    @Test
    fun fanDialogSelectsUseGlobalUntilAGameChoiceIsMade() {
        val options = listOf(
            PerformanceOption(1, "Quiet"),
            PerformanceOption(5, "Performance"),
            PerformanceOption(6, "Custom"),
        )
        val global = PerformanceOption(PanelGameScope.GENERAL, "Use global (Quiet)")
        var uiState by mutableStateOf(
            ThorPanelUiState(
                fanOptions = options,
                fanMode = 1,
                gameScope = PanelGameScope(generalFan = global, fanUsesGlobal = true),
                activeDialog = PanelDialog.FanControl,
            ),
        )
        rule.setContent { ThorPanelScreen(state = uiState, callbacks = ThorPanelCallbacks()) }
        rule.onNodeWithText("This game").assertIsDisplayed()
        rule.onNodeWithText("Use global (Quiet)").assertIsDisplayed().assertIsSelected()
        rule.onNodeWithText("Quiet").assertIsNotSelected()

        uiState = uiState.copy(fanMode = 5, gameScope = PanelGameScope(generalFan = global, fanUsesGlobal = false))
        rule.waitForIdle()
        rule.onNodeWithText("Use global (Quiet)").assertIsDisplayed().assertIsNotSelected()
        rule.onNodeWithText("Performance").assertIsSelected()
    }

    @Test
    fun fpsDialogSelectsUseGlobalUntilAGameChoiceIsMade() {
        val options = listOf(
            HostTileOption(PanelGameScope.GENERAL, "Use global (60 FPS)"),
            HostTileOption(1, "120 FPS"),
            HostTileOption(2, "60 FPS"),
            HostTileOption(3, "40 FPS"),
        )
        var uiState by mutableStateOf(
            ThorPanelUiState(
                fpsTarget = HostTileState(active = true, label = "60 FPS", options = options, selected = PanelGameScope.GENERAL, note = "This game"),
                activeDialog = PanelDialog.FpsTarget,
            ),
        )
        rule.setContent { ThorPanelScreen(state = uiState, callbacks = ThorPanelCallbacks()) }
        rule.onNodeWithText("This game").assertIsDisplayed()
        rule.onNodeWithText("Use global (60 FPS)").assertIsDisplayed().assertIsSelected()
        rule.onNodeWithText("60 FPS").assertIsNotSelected()

        uiState = uiState.copy(fpsTarget = uiState.fpsTarget!!.copy(label = "40 FPS", selected = 3))
        rule.waitForIdle()
        rule.onNodeWithText("Use global (60 FPS)").assertIsDisplayed().assertIsNotSelected()
        rule.onNodeWithText("40 FPS").assertIsSelected()
    }

    @Test
    fun fanSliderSnapsBetweenZeroAndTwentyAndShowsZeroPercentForOff() {
        assertEquals(0, snapFanSliderPercent(0))
        assertEquals(0, snapFanSliderPercent(9))
        assertEquals(20, snapFanSliderPercent(10))
        assertEquals(20, snapFanSliderPercent(19))
        assertEquals(20, snapFanSliderPercent(20))
        assertEquals(65, snapFanSliderPercent(65))

        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    fanMode = 0, // Off
                    customFanSpeed = 50,
                    fanOptions = listOf(PerformanceOption(4, "Auto"), PerformanceOption(1, "Quiet")),
                    activeDialog = PanelDialog.FanControl,
                ),
                callbacks = ThorPanelCallbacks(),
            )
        }
        rule.onNodeWithText("0%").assertIsDisplayed()
        rule.onAllNodesWithText("Off").assertCountEquals(0)
    }

    @Test
    fun fanSliderAlwaysShowsAtBottomEvenWhenPresetIsSelected() {
        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    fanMode = 1, // Quiet
                    customFanSpeed = 50,
                    fanOptions = listOf(PerformanceOption(4, "Auto"), PerformanceOption(1, "Quiet")),
                    activeDialog = PanelDialog.FanControl,
                ),
                callbacks = ThorPanelCallbacks(),
            )
        }
        rule.onNodeWithText("50%").assertIsDisplayed()
    }

    @Test
    fun theThemeListOpensAtTheThemeInUse() {
        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(activeDialog = PanelDialog.ThemeMode, themeId = PanelThemeId.STOCK_DARK),
                callbacks = ThorPanelCallbacks(),
            )
        }
        rule.onNodeWithText("Stock Dark").assertIsDisplayed()
    }
}
