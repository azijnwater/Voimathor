package fi.voima.thor.recents

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import fi.voima.thor.core.Thor
import fi.voima.thor.core.settings.ButtonLook
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.ui.components.FaceButtons
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a hint shows is printed on the button that does it, for every look and both layouts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-369dpi")
class RecentsButtonsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** What the buttons at the bottom, right, left and top send, as Android names it. */
    private val sends = mapOf(
        ControllerStyle.ODIN to listOf(KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_X),
        ControllerStyle.XBOX to listOf(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y),
    )

    @Test fun thePrintOnTheButtonIsTheHintOfWhatItDoes() {
        for (look in ButtonLook.entries) for ((style, keys) in sends) keys.forEachIndexed { place, key ->
            val does = padButton(KeyEvent(KeyEvent.ACTION_DOWN, key))!!
            assertEquals("$look $style place $place", look.print[place].toString(), FaceButtons(look, style).name(does.code!!))
        }
    }

    @Test fun theScreenShowsThePrint() {
        val row = RecentsRow(CoroutineScope(Dispatchers.Main), object : RowActions {
            override fun open(card: AppCard) = Unit
            override fun home() = Unit
            override fun move(card: AppCard, to: Int) = Unit
            override fun close(cards: List<AppCard>) = Unit
            override fun leaving() = Unit
            override fun gone() = Unit
        })
        row.fill(AppCard(-2, "home", "Home", Thor.TOP_DISPLAY, home = true), listOf(AppCard(1, "game", "Game", Thor.TOP_DISPLAY)), 1)
        // The owner's Thor: Nintendo's print, and the buttons work like Xbox. Open is on the bottom button, which has a B on it.
        rule.setContent { RecentsScreen(row, FaceButtons(ButtonLook.NINTENDO, ControllerStyle.XBOX)) { Backdrop.Plain } }
        rule.waitForIdle()
        val letters = listOf("B", "Y", "R1", "X").map { label -> rule.onAllNodesWithText(label).fetchSemanticsNodes().single().boundsInRoot.left to label }
        assertEquals("open, move, swap, close", listOf("B", "Y", "R1", "X"), letters.sortedBy { it.first }.map { it.second })
    }
}
