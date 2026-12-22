package fi.voima.thor.ui.assistant

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-xxhdpi")
class PanelPreviewTest {
    @get:Rule val rule = createComposeRule()

    /** The panel in the picture comes a frame after the page, so the page must already have left it its room. */
    @Test fun thePictureKeepsItsRoomBeforeItIsThere() {
        rule.mainClock.autoAdvance = false
        rule.setContent { VoimaTheme { Box(Modifier.testTag("preview")) { PanelPreview(width = 200.dp) } } }
        fun size() = rule.onNodeWithTag("preview").fetchSemanticsNode().size
        fun changes() = Recomposer.runningRecomposers.value.sumOf { it.changeCount }
        val first = size()
        val before = changes()
        repeat(3) { rule.mainClock.advanceTimeByFrame(); rule.waitForIdle() }
        assertTrue("the panel came later", changes() > before)
        assertTrue(first.width > 0 && first.height > 0)
        assertEquals(first, size())
    }
}
