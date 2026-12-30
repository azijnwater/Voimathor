package fi.voima.thor.ui.screens

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import fi.voima.thor.sound.EqualizerPreset
import fi.voima.thor.sound.EqualizerState
import fi.voima.thor.sound.FLAT
import fi.voima.thor.ui.components.Chip
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
class SpeakerEqualizerTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var picked by mutableStateOf<EqualizerPreset?>(null)
    private var curve by mutableStateOf(FLAT)
    private var state by mutableStateOf(EqualizerState.ON)
    private var retried = 0

    private fun show(first: EqualizerPreset? = null) {
        picked = first
        rule.setContent {
            VoimaTheme {
                Column {
                    EqualizerTag(picked, curve, state, onPick = { picked = it }, onCustom = { curve = it }, onRetry = { retried++ })
                    Chip("below", false) {}
                }
            }
        }
        rule.waitForIdle()
    }

    private fun band(name: String) = rule.onNodeWithContentDescription("$name Hz")
    private fun press(name: String, keys: List<Key>) {
        keys.forEach { key -> band(name).performKeyInput { pressKey(key) } }
        rule.waitForIdle()
    }

    @Test fun theSlidersAreThereOnlyForCustom() {
        show()
        band("32").assertDoesNotExist()
        rule.onNodeWithText("Bass").performClick()
        assertEquals(EqualizerPreset.BASS, picked)
        band("32").assertDoesNotExist()
        rule.onNodeWithText("Custom").performClick()
        band("32").assertExists()
        band("16k").assertExists()
        rule.onNodeWithText("Off").performClick()
        assertNull(picked)
        band("32").assertDoesNotExist()
    }

    @Test fun theControllerWalksPastTheSlidersWithoutMovingThem() {
        show(EqualizerPreset.CUSTOM)
        band("250").requestFocus()
        press("250", listOf(Key.DirectionRight))
        band("500").assertIsFocused()
        press("500", listOf(Key.DirectionDown))
        rule.onNodeWithText("below").assertIsFocused()
        band("500").requestFocus()
        press("500", listOf(Key.DirectionUp))
        assertTrue("up leaves them too", runCatching { band("500").assertIsFocused() }.isFailure)
        assertEquals(FLAT, curve)
    }

    @Test fun aTakesHoldAndLetsGo() {
        show(EqualizerPreset.CUSTOM)
        band("250").requestFocus()
        press("250", listOf(Key.DirectionCenter, Key.DirectionUp, Key.DirectionUp))
        assertEquals(2, curve[3])
        press("250", listOf(Key.DirectionRight))
        band("500").assertIsFocused()
        press("500", listOf(Key.DirectionDown))
        assertEquals("still held on the next one", -1, curve[4])
        press("500", listOf(Key.DirectionCenter, Key.DirectionDown))
        rule.onNodeWithText("below").assertIsFocused()
        assertEquals(-1, curve[4])
    }

    @Test fun backLetsGoFirst() {
        show(EqualizerPreset.CUSTOM)
        band("32").requestFocus()
        press("32", listOf(Key.DirectionCenter, Key.DirectionLeft))
        band("32").assertIsFocused()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertTrue("the page is still there", !rule.activity.isFinishing)
        press("32", listOf(Key.DirectionDown))
        rule.onNodeWithText("below").assertIsFocused()
        assertEquals(FLAT, curve)
    }

    @Test fun staysWithinTen() {
        show(EqualizerPreset.CUSTOM)
        band("1k").requestFocus()
        press("1k", listOf(Key.DirectionCenter) + List(13) { Key.DirectionUp })
        assertEquals(10, curve[5])
    }

    @Test fun aFingerDragsTheThumb() {
        show(EqualizerPreset.CUSTOM)
        band("2k").performTouchInput { down(center); moveBy(Offset(0f, -height / 8f)); up() }
        rule.waitForIdle()
        assertTrue("$curve", curve[6] in 2..6 && curve.count { it != 0 } == 1)
    }

    @Test fun aTapElsewhereSetsItAndASwipeThereDoesNot() {
        show(EqualizerPreset.CUSTOM)
        band("4k").performTouchInput { down(Offset(centerX, height * 0.25f)); up() }
        rule.waitForIdle()
        assertTrue("$curve", curve[7] > 4)
        val before = curve
        band("8k").performTouchInput { down(Offset(centerX, height * 0.8f)); moveBy(Offset(0f, -height.toFloat())); up() }
        rule.waitForIdle()
        assertEquals("that scrolls the page", before, curve)
    }

    @Test fun wordsInsteadOfADeadControl() {
        show(EqualizerPreset.BASS)
        for ((why, words) in mapOf(
            EqualizerState.OTHER_APP to "Off because of another sound app",
            EqualizerState.MISSING to "Not on this Thor",
            EqualizerState.FAILED to "Not working. Try again.",
        )) {
            state = why
            rule.waitForIdle()
            rule.onNodeWithText(words, substring = true).assertExists()
            rule.onNodeWithText("Bass").assertDoesNotExist()
        }
        rule.onNodeWithText("Not working. Try again.", substring = true).performClick()
        assertEquals(1, retried)
    }
}
