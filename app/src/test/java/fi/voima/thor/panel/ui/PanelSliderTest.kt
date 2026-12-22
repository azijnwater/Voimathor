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
}
