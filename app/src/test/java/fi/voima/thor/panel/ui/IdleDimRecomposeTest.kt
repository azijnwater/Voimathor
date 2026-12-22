package fi.voima.thor.panel.ui

import androidx.compose.runtime.Recomposer
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The idle dim fades over the open panel; the panel under it stands still. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w827dp-h720dp-land-hdpi")
class IdleDimRecomposeTest {
    @get:Rule val rule = createComposeRule()

    @Test fun theFadeDoesNotRecomposeThePanel() {
        rule.mainClock.autoAdvance = false
        rule.setContent { ThorPanelScreen(state = ThorPanelUiState(activeTab = 0, oledIdleAutoDim = true)) }
        rule.mainClock.advanceTimeBy(OledIdleAutoDim.IDLE_TIMEOUT_MS + 100)
        rule.onNodeWithTag(OLED_DIM_SCRIM_TAG).assertIsDisplayed()

        fun count() = Recomposer.runningRecomposers.value.sumOf { it.changeCount }
        val before = count()
        repeat(30) { rule.mainClock.advanceTimeByFrame() }
        val changes = count() - before
        assertTrue("$changes recompositions in 30 frames", changes <= 1)
    }
}
