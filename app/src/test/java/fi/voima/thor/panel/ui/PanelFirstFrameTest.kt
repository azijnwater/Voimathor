package fi.voima.thor.panel.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the player sees in the first frame after a touch, before Android has answered. The clock stands still unless a test moves it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelFirstFrameTest {
    @get:Rule val rule = createComposeRule()

    @Before fun stop() { rule.mainClock.autoAdvance = false }

    @Test fun aTouchShowsAtOnceInAListThatScrolls() {
        val source = MutableInteractionSource()
        rule.setContent {
            Column(Modifier.size(200.dp).verticalScroll(rememberScrollState())) {
                Box(Modifier.size(80.dp).testTag("tile").pointerInput(source) { showPresses(source) })
                Box(Modifier.height(900.dp))
            }
        }
        val seen = mutableListOf<Interaction>()
        rule.mainClock.advanceTimeByFrame()
        val watching = CoroutineScope(Dispatchers.Unconfined).launch { source.interactions.collect { seen += it } }
        rule.onNodeWithTag("tile").performTouchInput { down(center) }
        assertTrue("$seen", seen.singleOrNull() is PressInteraction.Press)
        // A finger that turns out to scroll takes the press back.
        rule.onNodeWithTag("tile").performTouchInput { moveBy(Offset(0f, -120f)); moveBy(Offset(0f, -20f)) }
        assertTrue("$seen", seen.last() is PressInteraction.Cancel)
        watching.cancel()
    }

    @Test fun aSliderShowsTheTapBeforeItsValueFollows() {
        val asked = mutableListOf<Int>()
        rule.setContent { PanelSlider(50, { p, _ -> asked += p }, Modifier.size(300.dp, 50.dp)) }
        rule.mainClock.advanceTimeByFrame()
        rule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo(50f, 0f..100f))).performTouchInput { click(centerRight.copy(x = width - 1f)) }
        rule.mainClock.advanceTimeByFrame()
        rule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo(100f, 0f..100f))).assertRangeInfoEquals(ProgressBarRangeInfo(100f, 0f..100f))
        assertEquals(listOf(100), asked)
        // Android never took it: back to what is true.
        rule.mainClock.advanceTimeBy(1_000)
        rule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo(50f, 0f..100f))).assertExists()
    }

    @Test fun quickTapsOnASliderAllCount() {
        val asked = mutableListOf<Int>()
        rule.setContent { PanelSlider(50, { p, _ -> asked += p }, Modifier.size(300.dp, 50.dp)) }
        rule.mainClock.advanceTimeByFrame()
        val track = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
        repeat(2) {
            track.performTouchInput { click(centerRight.copy(x = width - 1f)) }
            rule.mainClock.advanceTimeByFrame()
            track.performTouchInput { click(centerLeft.copy(x = 0f)) }
            rule.mainClock.advanceTimeByFrame()
        }
        assertEquals(listOf(100, 0, 100, 0), asked)
    }

    @Test fun aSecondTapOnASwitchTurnsItBack() {
        val asked = mutableListOf<Boolean>()
        rule.setContent { PanelToggleRow("Join", checked = false, onCheckedChange = { asked += it }) }
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithText("Join").performClick()
        rule.onNodeWithText("Join").performClick()
        assertEquals(listOf(true, false), asked)
    }

    @Test fun aDialogOnItsWayOutTakesNoTouches() {
        var dialog by mutableStateOf<String?>("Fan")
        var under = 0
        rule.setContent {
            Box(Modifier.fillMaxSize().testTag("under").clickable { under++ })
            PanelDialogStage(dialog) { Box(Modifier.fillMaxSize().testTag(it).clickable { dialog = null }) }
        }
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithTag("Fan").performClick()
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithTag("Fan").assertDoesNotExist()
        rule.onNodeWithTag("under").performTouchInput { click() }
        assertEquals(1, under)
    }
}
