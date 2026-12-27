package fi.voima.thor

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.AppLanguage
import fi.voima.thor.core.str
import fi.voima.thor.ui.screens.SystemScreen
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** System > Appearance > Language: a list under the row, each language under its own name. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
class LanguagePickerUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @After fun followSystem() = AppLanguage.pick(ctx, AppLanguage.SYSTEM)

    private fun show() {
        rule.setContent { VoimaTheme { Column(Modifier.verticalScroll(rememberScrollState())) { SystemScreen({}) } } }
        rule.waitForIdle()
        rule.onNodeWithText("English").assertDoesNotExist()
        rule.onNodeWithText("Language").performScrollTo().performClick()
        rule.waitForIdle()
    }

    @Test fun theListHasTwoColumnsOnTheTopScreen() {
        show()
        val english = rule.onNodeWithText("English").getBoundsInRoot()
        val chinese = rule.onNodeWithText("简体中文").getBoundsInRoot()
        assertTrue("$english $chinese", chinese.top >= english.bottom && english.left >= chinese.right)
    }

    @Test @Config(sdk = [33], qualifiers = "w468dp-h500dp-port-369dpi")
    fun theListHasOneColumnOnTheBottomScreen() {
        show()
        val english = rule.onNodeWithText("English").getBoundsInRoot()
        val chinese = rule.onNodeWithText("简体中文").getBoundsInRoot()
        assertTrue("$english $chinese", chinese.top >= english.bottom && english.left == chinese.left)
    }

    @Test fun aPickClosesTheListAndOffersToReportTheTranslation() {
        show()
        rule.onNodeWithText("Translation").assertDoesNotExist()
        rule.onNodeWithText("简体中文").performClick()
        rule.waitForIdle()
        assertEquals(AppLanguage.CHINESE, AppLanguage.picked(ctx))
        rule.onNodeWithText("English").assertDoesNotExist()
        rule.onAllNodesWithText("简体中文").assertCountEquals(1)
        rule.onNodeWithText(str(R.string.translation)).assertExists()
    }

    @Test fun theDpadReachesEveryLanguage() {
        show()
        fun press(key: Key) = rule.onNode(isFocused()).performKeyInput { pressKey(key) }
        rule.onNodeWithText("Language").requestFocus()
        press(Key.DirectionDown)
        rule.onNode(isFocused() and hasText("Follow system")).assertExists()
        press(Key.DirectionRight)
        rule.onNodeWithText("English").assertIsFocused()
        press(Key.DirectionLeft)
        press(Key.DirectionDown)
        rule.onNodeWithText("简体中文").assertIsFocused()
        press(Key.DirectionCenter)
        assertEquals(AppLanguage.CHINESE, AppLanguage.picked(ctx))
    }
}
