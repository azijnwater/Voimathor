package fi.voima.thor.ui.search

import android.content.Context
import android.graphics.Insets
import android.text.InputType
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.AppLanguage
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.ui.AppNav
import fi.voima.thor.ui.AppRoute
import fi.voima.thor.ui.AppShell
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** The search with a controller: Y, the field, the results, and back. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
class SearchDialogTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val nav = AppNav(AppRoute(Dest.SLEEP))
    private var openLights by mutableIntStateOf(0)

    @After fun followSystem() = AppLanguage.pick(ctx, AppLanguage.SYSTEM)

    private fun later(ms: Long = 500) {
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(ms)
        rule.waitForIdle()
    }

    private fun shell() {
        rule.mainClock.autoAdvance = false
        rule.setContent { VoimaTheme { AppShell(VoimaCore.get(ctx), openLights = openLights, nav = nav) {} } }
        later()
    }

    private val field get() = rule.onNode(hasSetTextAction())
    private fun row(name: String) = rule.onNode(hasText(name) and hasClickAction())

    private fun SemanticsNodeInteraction.press(key: Key) {
        performKeyInput { pressKey(key) }
        later()
    }

    private fun type(text: String) {
        field.performTextReplacement(text)
        later()
    }

    @Test(timeout = 120_000) fun walksTheResultsAndChoosesOne() {
        shell()
        row("Manage sleep").requestFocus()
        later()
        row("Manage sleep").press(Key.ButtonY)
        field.assertIsFocused()
        type("rgb")
        field.press(Key.DirectionDown)
        val lights = rule.onNode(hasText("Lights") and hasClickAction() and isFocused())
        lights.assertIsFocused()
        lights.press(Key.DirectionDown)
        row("Manage lights").assertIsFocused().press(Key.DirectionUp)
        lights.press(Key.DirectionUp)
        field.assertIsFocused()
        type("color strength")
        field.press(Key.DirectionDown)
        row("Color strength").press(Key.DirectionCenter)
        field.assertDoesNotExist()
        assertEquals(AppRoute(Dest.SYSTEM), nav.route)
        row("Color strength").assertIsFocused()
    }

    @Test(timeout = 120_000) fun bClosesItAndTheFocusIsWhereItWas() {
        shell()
        row("Manage sleep").requestFocus()
        later()
        row("Manage sleep").press(Key.ButtonY)
        type("battery")
        field.press(Key.ButtonB)
        field.assertDoesNotExist()
        assertEquals(AppRoute(Dest.SLEEP), nav.route)
        row("Manage sleep").assertIsFocused()
        // Opened again it is empty.
        row("Manage sleep").press(Key.ButtonY)
        rule.onNodeWithText("battery").assertDoesNotExist()
    }

    /** Holding a tile on the bottom panel does that, also for the page the search is open on. */
    @Test(timeout = 120_000) fun aPageOpenedFromThePanelClosesIt() {
        shell()
        repeat(2) {
            rule.runOnUiThread { rule.activity.window.decorView.findFocus()!!.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_Y)) }
            later()
            field.assertExists()
            rule.runOnUiThread { openLights++ }
            later()
            field.assertDoesNotExist()
            assertEquals(AppRoute(Dest.LIGHTS), nav.route)
        }
    }

    @Test(timeout = 120_000) fun theKeyboardsSearchOpensTheFirstAndNothingFoundSaysSo() {
        shell()
        row("Manage sleep").requestFocus()
        row("Manage sleep").press(Key.ButtonY)
        type("qqqq")
        rule.onNodeWithText("No setting called \"qqqq\".").assertExists()
        field.performImeAction()
        later()
        field.assertExists()
        type("ultra blck")
        field.performImeAction()
        later()
        assertEquals(AppRoute(Dest.SYSTEM), nav.route)
    }

    @Test(timeout = 120_000) fun findsEnglishNamesWhileTheAppIsChineseAndShowsTheChineseOnes() {
        AppLanguage.pick(ctx, AppLanguage.CHINESE)
        shell()
        rule.runOnUiThread { rule.activity.window.decorView.findFocus()!!.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_Y)) }
        later()
        type("charge limit")
        row("充电限制").assertExists()
    }

    /** Android's keyboard takes the lower half of the top screen, or a bit more. */
    @Test(timeout = 120_000) fun theResultsEndAboveTheKeyboard() {
        shell()
        row("Manage sleep").requestFocus()
        row("Manage sleep").press(Key.ButtonY)
        type("battery")
        val results = SettingsSearch(advanced = false, power = PowerSettings()).find("battery").map { it.name }
        assertTrue("$results", results.size > 10)
        openKeyboard(220)
        field.assertIsFocused()
        for (name in results.take(2)) inView(name, 420 - 220)
        results.forEach { name ->
            rule.onNode(isFocused() and hasAnyAncestor(isDialog())).press(Key.DirectionDown)
            result(name).assertIsFocused()
            inView(name, 420 - 220)
        }
        openKeyboard(0)
        inView(results.last(), 420)
    }

    private fun openKeyboard(height: Int) {
        val px = (height * ctx.resources.displayMetrics.density).toInt()
        rule.runOnUiThread {
            ShadowDialog.getLatestDialog().window!!.decorView.dispatchApplyWindowInsets(
                WindowInsets.Builder().setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, px)).setVisible(WindowInsets.Type.ime(), px > 0).build(),
            )
        }
        later()
    }

    /** Not the row of that name on the page behind the search. */
    private fun result(name: String) = rule.onNode(hasText(name) and hasClickAction() and hasAnyAncestor(isDialog()))

    /** The whole row, above [bottom]. */
    private fun inView(name: String, bottom: Int) {
        val seen = result(name).getBoundsInRoot()
        assertTrue("$name $seen", seen.bottom.value <= bottom && (seen.bottom - seen.top).value >= 46)
    }

    /** Keyboards are asked to learn nothing, and ours to suggest nothing, which would ask a spell checker. */
    @Test(timeout = 120_000) fun noKeyboardKeepsWhatIsTyped() {
        shell()
        row("Manage sleep").requestFocus()
        row("Manage sleep").press(Key.ButtonY)
        val info = EditorInfo()
        val connection = rule.runOnUiThread {
            val view = ShadowDialog.getLatestDialog().window!!.decorView.findFocus()
            assertNotNull(view)
            view!!.onCreateInputConnection(info)
        }
        assertNotNull(connection)
        assertTrue(info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
        assertTrue(info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0)
        // A keyboard over the whole screen would hide the results.
        assertTrue(info.imeOptions and EditorInfo.IME_FLAG_NO_FULLSCREEN != 0)
        assertEquals(EditorInfo.IME_ACTION_SEARCH, info.imeOptions and EditorInfo.IME_MASK_ACTION)
    }
}
