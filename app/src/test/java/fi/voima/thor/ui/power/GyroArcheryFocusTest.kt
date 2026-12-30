package fi.voima.thor.ui.power

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyPress
import fi.voima.thor.power.gyro.GyroConfig
import fi.voima.thor.power.gyro.GyroMode
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-369dpi")
class GyroArcheryFocusTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** Play again has the focus when it leaves the screen, and the focus must not go looking for it. */
    @Test fun playAgainWithTheGamepadStartsANewRound() = afterARound { game ->
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            rule.onNodeWithText("Play again").performKeyPress(androidx.compose.ui.input.key.KeyEvent(KeyEvent(action, KeyEvent.KEYCODE_DPAD_CENTER)))
        }
        assertStartedAgain(game)
    }

    /** As a pull on R2 does: the button leaves without having been pressed. */
    @Test fun aNewRoundWithoutTheButtonKeepsAControlInFocus() = afterARound { game ->
        rule.runOnUiThread { game.restart() }
        assertStartedAgain(game)
    }

    private fun afterARound(then: (GyroArchery) -> Unit) {
        lateinit var game: GyroArchery
        rule.setContent {
            VoimaTheme {
                GyroPreviewDialog(GyroConfig(mode = GyroMode.ALWAYS), onChange = {}, onClose = {}, freezeForShot = true, prepare = { Archer(it).playRound(); game = it })
            }
        }
        rule.onNodeWithText("Play again").assertIsFocused()
        then(game)
    }

    private fun assertStartedAgain(game: GyroArchery) {
        rule.waitForIdle()
        assertEquals(0, game.shot)
        assertTrue(rule.onAllNodesWithText("Play again").fetchSemanticsNodes().isEmpty())
        rule.onNodeWithText("Done").assertIsFocused()
    }
}
