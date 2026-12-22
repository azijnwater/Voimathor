package fi.voima.thor.ui.lights

import android.os.SystemClock
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import fi.voima.thor.lights.Effect
import fi.voima.thor.lights.InEffect
import fi.voima.thor.lights.Look
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class StickRingsTest {
    @get:Rule val rule = createComposeRule()

    private fun show(effect: Effect) {
        val playing = InEffect.Playing(Look(effect = effect), beat = false)
        val inputs = previewInputs(60, false)
        rule.setContent { VoimaTheme { StickRings(playing, null, 80, inputs, startMs = null) } }
    }

    /** Recompositions that changed something, over 60 frames. */
    private fun changesInASecond(): Long {
        fun count() = Recomposer.runningRecomposers.value.sumOf { it.changeCount }
        repeat(5) { rule.mainClock.advanceTimeByFrame() }
        val before = count()
        repeat(60) { rule.mainClock.advanceTimeByFrame() }
        return count() - before
    }

    @Test fun aMovingLookOnlyRedraws() {
        rule.mainClock.autoAdvance = false
        show(Effect.CYCLE)
        val changes = changesInASecond()
        assertTrue("$changes recompositions in 60 frames", changes <= 1)
        rule.onNodeWithContentDescription("L stick Cycle").assertExists()
    }

    @Test fun aStillLookSaysItsColour() {
        show(Effect.STATIC)
        rule.onNodeWithContentDescription("L stick ${Look().left.hex}").assertIsDisplayed()
    }
}
