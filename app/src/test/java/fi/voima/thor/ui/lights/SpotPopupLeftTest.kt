package fi.voima.thor.ui.lights

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import fi.voima.thor.lights.ScreenSpot
import fi.voima.thor.lights.StickPair
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The popup for the custom spots drives the sticks only while the app is in front. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-369dpi")
class SpotPopupLeftTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val sent = mutableListOf<StickPair?>()

    @Test fun leavingTheAppGivesTheSticksBack() {
        popup()
        rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        rule.mainClock.advanceTimeBy(1_000)
        assertEquals("sent after the pause: ${sent.drop(sent.indexOf(null))}", null, sent.last())
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.waitForIdle()
        assertEquals("sent last", null, sent.last())
    }

    /** That picture stands still, so nothing but the return itself sends its colours. */
    @Test fun comingBackWithLastGamePreviewsAgain() {
        popup(Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888).apply { eraseColor(0xffff0000.toInt()) })
        rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        rule.mainClock.advanceTimeBy(1_000)
        assertEquals("away", null, sent.last())
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.mainClock.advanceTimeBy(1_000)
        assertTrue("previews again: $sent", sent.last() != null)
    }

    private fun popup(lastGame: Bitmap? = null) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            VoimaTheme {
                ScreenSpotDialog(
                    ScreenSpot(18, 12), ScreenSpot(80, 50), lastGame, onChange = { _, _ -> }, onPreview = { sent += it }, onClose = {},
                    startOnLastGame = lastGame != null,
                )
            }
        }
        rule.mainClock.advanceTimeBy(1_000)
        assertTrue("it previews", sent.any { it != null })
    }
}
