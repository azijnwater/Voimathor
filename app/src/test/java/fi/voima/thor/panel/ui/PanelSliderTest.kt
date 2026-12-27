package fi.voima.thor.panel.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w827dp-h720dp-land-hdpi")
class PanelSliderTest {
    @get:Rule val rule = createComposeRule()
    private var open by mutableStateOf(true)
    private val changes = mutableListOf<Pair<Int, Boolean>>()

    private fun slider() = rule.setContent {
        if (open) Box(Modifier.testTag("slider").width(400.dp).height(60.dp)) {
            PanelSlider(value = 20, onValueChange = { v, temporary -> changes += v to temporary })
        }
    }

    /** AYN, Home or the screen turning off closes the panel under the finger, and the gesture never reports an end. */
    @Test fun aSliderThatGoesAwayWhileHeldSavesItsLastValue() {
        slider()
        rule.onNodeWithTag("slider").performTouchInput {
            down(center)
            repeat(4) { moveBy(Offset(30f, 0f)) }
        }
        rule.waitForIdle()
        assertTrue(changes.isNotEmpty() && changes.all { it.second })
        val last = changes.last().first
        open = false
        rule.waitForIdle()
        assertEquals(last to false, changes.last())
    }

    @Test fun aSliderThatWasLetGoSavesOnce() {
        slider()
        rule.onNodeWithTag("slider").performTouchInput {
            down(center)
            repeat(4) { moveBy(Offset(30f, 0f)) }
            up()
        }
        rule.waitForIdle()
        open = false
        rule.waitForIdle()
        assertEquals(1, changes.count { !it.second })
    }

    @Test fun theIconIsAButtonAndADragFromItStillMovesTheSlider() {
        var taps = 0
        rule.setContent {
            Box(Modifier.testTag("slider").width(400.dp).height(60.dp)) {
                PanelSlider(
                    value = 50, onValueChange = { v, temporary -> changes += v to temporary },
                    icon = PanelIcons.forVolume(50), iconLabel = "Mute", onIconClick = { taps++ },
                )
            }
        }
        rule.onNodeWithTag("slider").performTouchInput { click(Offset(24.dp.toPx(), centerY)) }
        rule.waitForIdle()
        assertEquals(1, taps)
        assertTrue(changes.isEmpty())

        rule.onNodeWithTag("slider").performTouchInput {
            down(Offset(24.dp.toPx(), centerY))
            repeat(4) { moveBy(Offset(40f, 0f)) }
            up()
        }
        rule.waitForIdle()
        assertEquals(1, taps)
        assertTrue(changes.size > 1 && !changes.last().second)
    }

    /** The smallest card has no room for a button next to the rest of the slider. */
    @Test fun aTapOnAShortUprightSliderSetsTheVolume() {
        var height by mutableStateOf(32.dp)
        var taps = 0
        rule.setContent {
            Box(Modifier.testTag("slider").width(65.dp).height(height)) {
                PanelSlider(
                    value = 20, onValueChange = { v, temporary -> changes += v to temporary },
                    icon = PanelIcons.forVolume(20), iconLabel = "Mute", onIconClick = { taps++ }, upright = true,
                )
            }
        }
        rule.onNodeWithTag("slider").performTouchInput { click(Offset(centerX, 4.dp.toPx())) }
        rule.waitForIdle()
        assertEquals(0, taps)
        assertTrue(changes.single().let { (percent, temporary) -> percent > 80 && !temporary })

        changes.clear()
        height = 200.dp
        rule.waitForIdle()
        rule.onNodeWithTag("slider").performTouchInput { click(Offset(centerX, bottom - 24.dp.toPx())) }
        rule.waitForIdle()
        assertEquals(1, taps)
        assertTrue(changes.isEmpty())
    }
}
