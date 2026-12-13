package fi.voima.thor

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.root.BinderTransport
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.core.root.RootExec
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.ui.sleep.SleepPage
import fi.voima.thor.ui.sleep.stepMinutes
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Sleep page writes sleep's settings, works with the D-pad, and no longer shows what sleep.md section 2 dropped. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SleepPageTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var ctx: Context

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        ctx.getSharedPreferences(VoimaSettings.FILE, Context.MODE_PRIVATE).edit().clear().commit()
        VoimaSettings.resetForTest()
        // Root answers, as on the Thor; without it the radio rows are disabled.
        RootClient.shared.transport = RootTransport { cmd -> if (cmd == "echo 1") "1".toByteArray() else null }
    }

    @After fun tearDown() {
        RootClient.shared.transport = BinderTransport
    }

    private fun show() {
        // The page polls the device every few seconds and never idles; step the clock by hand.
        rule.mainClock.autoAdvance = false
        // Hosted as AppShell hosts it: in a scrolling column, so a focused row scrolls into view.
        rule.setContent { VoimaTheme { Column(Modifier.verticalScroll(rememberScrollState())) { SleepPage(VoimaCore.get(ctx)) } } }
    }

    private val settings get() = VoimaSleep.settings(ctx).value

    @Test fun switchesAndSubPagesWorkWithTheDpad() {
        show()

        press("Manage sleep")
        rule.runOnIdle { assertTrue(settings.enabled) }
        press("Wi-Fi")
        rule.runOnIdle { assertTrue(settings.wifiOff) }

        press("Conditions")
        press("Only below a battery level")
        rule.onNodeWithText("Battery below").requestFocus()
        rule.onNodeWithText("Battery below").performKeyInput { pressKey(Key.DirectionRight) }
        rule.runOnIdle {
            assertTrue(settings.batteryCondition)
            assertEquals(35, settings.batteryBelow)
        }
        press("Only at certain times")
        rule.onNodeWithText("From").requestFocus()
        rule.onNodeWithText("From").performKeyInput { pressKey(Key.DirectionRight) }
        rule.runOnIdle {
            assertTrue(settings.timeCondition)
            assertEquals(23 * 60 + 15, settings.fromMinute)
        }

        // The back pill names the page it returns to.
        press("Sleep")
        rule.onNodeWithText("Manage sleep").assertExists()
        rule.onNodeWithText("2 on").assertExists()
        press("Activity")
        rule.onNodeWithText("Copy diagnostics").assertExists()
    }

    /** Section 2: the Battery Saver condition, daily sync, detailed diagnostics and the dropped integrations are gone. */
    @Test fun droppedRowsAreGone() {
        show()
        frames()
        listOf("Sleep when a closed Thor is undocked", "Power button sleeps with the lid closed").forEach(::absent)

        press("Conditions")
        rule.onNodeWithText("Only when not charging").assertExists()
        absent("Battery Saver")
        press("Sleep")

        press("Apps and sync")
        // The apps line appears once the first status poll is back.
        waitFor("Works with Syncthing-Fork, BasicSync.")
        rule.onNodeWithText("Sync before sleep and after wake").assertExists()
        listOf("Sync once a day while asleep", "Tailscale", "JamesDSP", "Key Mapper", "RAOfflineProxy").forEach(::absent)
        press("Sleep")

        press("Activity")
        absent("Detailed diagnostics")
    }

    private fun absent(text: String) =
        assertTrue("$text is still shown", rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isEmpty())

    private fun waitFor(text: String) {
        repeat(100) {
            if (rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()) return
            Thread.sleep(50)
            frames()
        }
        rule.onNodeWithText(text).assertExists()
    }

    /**
     * Focuses a row and presses A (D-pad centre), then steps two frames, letting the main looper run after each: the
     * first delivers the state write, the second recomposes.
     */
    private fun press(text: String) {
        rule.onNodeWithText(text).requestFocus()
        rule.onNodeWithText(text).performKeyInput { pressKey(Key.DirectionCenter) }
        frames()
    }

    private fun frames() = repeat(2) {
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
    }

    @Test fun scheduleStepsSnapToQuarterHoursAndWrap() {
        assertEquals(75, stepMinutes(61, +1))
        assertEquals(60, stepMinutes(61, -1))
        assertEquals(45, stepMinutes(60, -1))
        assertEquals(1425, stepMinutes(0, -1))
        assertEquals(0, stepMinutes(1425, +1))
    }
}
