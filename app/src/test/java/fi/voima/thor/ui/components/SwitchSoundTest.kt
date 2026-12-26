package fi.voima.thor.ui.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SwitchSoundTest {
    @get:Rule val compose = createComposeRule()
    private val heard = mutableListOf<String>()
    private var checked by mutableStateOf(false)
    private var enabled by mutableStateOf(true)
    private var allowed = true

    private fun show() = compose.setContent {
        CompositionLocalProvider(LocalPressSound provides PressSounds({ heard += "press" }) { heard += if (it) "on" else "off" }) {
            ToggleRow("Wi-Fi", checked, enabled = enabled) { if (allowed) checked = it }
        }
    }

    private fun press() {
        compose.onNodeWithText("Wi-Fi").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    @Test fun aSwitchSoundsOnceForWhatItDid() {
        show()
        press()
        press()
        assertEquals(listOf("on", "off"), heard)
    }

    @Test fun aSwitchThatDoesNotTurnSoundsLikeAnyPress() {
        show()
        allowed = false
        press()
        assertEquals(listOf("press"), heard)
        // The permission came through later.
        checked = true
        compose.waitForIdle()
        assertEquals(listOf("press"), heard)
    }

    @Test fun aChangeByTheAppIsSilent() {
        show()
        checked = true
        compose.waitForIdle()
        checked = false
        compose.waitForIdle()
        assertEquals(emptyList<String>(), heard)
    }

    @Test fun aSwitchThatIsOffLimitsOnlyClicks() {
        show()
        enabled = false
        press()
        assertEquals(listOf("press"), heard)
    }
}
