package fi.voima.thor.panel.ui

import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import fi.voima.thor.lights.Rgb
import fi.voima.thor.lights.Sticks
import fi.voima.thor.panel.host.HostTileOption
import fi.voima.thor.panel.host.HostTileState
import fi.voima.thor.panel.host.LightChip
import fi.voima.thor.panel.host.LightDot
import fi.voima.thor.panel.host.LightsPanelState
import fi.voima.thor.panel.host.StickColours
import fi.voima.thor.panel.media.MediaOutput
import fi.voima.thor.panel.media.MediaOutputs
import fi.voima.thor.panel.media.MediaTrack
import fi.voima.thor.panel.model.PanelTile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The panel is touch only. After the D-pad was used in the app, Android gives a window that opens the focus, and whatever
 * takes it on the panel is marked until the first touch. No native graphics here, so a focus would hold.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w620dp-h540dp-land-xhdpi")
class PanelNoFocusTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val lights = LightsPanelState(
        title = "Ember", sticks = Sticks.BOTH, brightness = 60, preview = LightDot(0xFF5A00, 0xFF1E00),
        chips = listOf(LightChip("ember", "Ember", LightDot(0xFF5A00, 0xFF1E00))), selectedId = "ember",
        colours = StickColours(same = false, left = Rgb.of(0xFF5A00), right = Rgb.of(0xFF1E00)),
    )
    private val panel = ThorPanelUiState(
        quickTiles = PanelTile.entries.take(12).map { QuickToggleTileUi(it) },
        showSwapScreensButton = true,
        lightsState = lights,
        fpsTarget = HostTileState(active = true, label = "60 FPS", options = listOf(HostTileOption(1, "60 FPS")), selected = 1),
    )
    private var state by mutableStateOf(panel)
    private var media by mutableStateOf<MediaTrack?>(null)

    private fun open() = rule.setContent {
        ThorPanelScreen(
            state = state, media = media,
            callbacks = ThorPanelCallbacks(mediaOutputs = {
                MediaOutputs(listOf(MediaOutput(1, "Thor speakers", MediaOutput.Kind.SPEAKER, true)))
            }),
        )
    }

    /** How many places have the focus once Android gave it to the window and the D-pad was pressed. */
    private fun focused(): Int {
        settle()
        val root = rule.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        rule.runOnUiThread {
            assertFalse(root.isInTouchMode)
            root.clearFocus()
            root.requestFocus(View.FOCUS_DOWN)
        }
        settle()
        val opened = count()
        rule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        settle()
        return maxOf(opened, count())
    }

    private fun count() = rule.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().size

    private fun settle() {
        rule.mainClock.advanceTimeBy(500)
        rule.waitForIdle()
    }

    @Test fun noPageOrDialogTakesTheFocus() {
        rule.mainClock.autoAdvance = false
        open()
        val places = listOf<Pair<String, ThorPanelUiState>>(
            "Mode" to panel.copy(activeTab = 0),
            "Settings" to panel.copy(activeTab = 1),
        ) + listOf(
            PanelDialog.PerformanceMode, PanelDialog.FanControl, PanelDialog.FpsTarget, PanelDialog.FocusMode,
            PanelDialog.ControllerStyle, PanelDialog.ThemeMode, PanelDialog.TriggerMode, PanelDialog.Minimize, PanelDialog.Screenshot,
            PanelDialog.ScreenRecord, PanelDialog.InstantReplay, PanelDialog.Lights, PanelDialog.CloseBottomScreenTip,
            PanelDialog.ConfirmCleanMemory, PanelDialog.ConfirmDisableController,
        ).map { "$it" to panel.copy(activeTab = 1, activeDialog = it, fanMode = 6) }
        val marked = places.filter { (_, at) ->
            state = at
            focused() > 0
        }.map { it.first }
        assertEquals(emptyList<String>(), marked)
    }

    @Test fun theStickColoursTakeNoFocus() {
        rule.mainClock.autoAdvance = false
        state = panel.copy(activeTab = 1, activeDialog = PanelDialog.Lights)
        open()
        settle()
        rule.onNodeWithText("Colors").performClick()
        settle()
        rule.onNodeWithContentDescription("Color field").assertExists()
        assertEquals(0, focused())
    }

    @Test fun theMediaIslandTakesNoFocus() {
        rule.mainClock.autoAdvance = false
        state = panel.copy(activeTab = 1)
        media = MediaTrack("Afterglow", "Mira Vale", null, 216_000, 84_000, 1_000, 1f, true)
        open()
        assertEquals("closed", 0, focused())
        rule.onNodeWithTag("media_island").performClick()
        assertEquals("open", 0, focused())
        rule.onNodeWithContentDescription("Audio output").performClick()
        assertEquals("outputs", 0, focused())
    }
}
