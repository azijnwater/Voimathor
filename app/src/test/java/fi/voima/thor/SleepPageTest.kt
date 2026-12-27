package fi.voima.thor

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections

/** The Sleep page writes sleep's settings, works with the D-pad, and doesn't show settings that were dropped. */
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
        press("Turn off Wi-Fi")
        rule.runOnIdle { assertFalse("on by default, so a press turns it off", settings.wifiOff) }

        // The conditions sit on the page itself, under Sleep after.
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

        // The history pages open with a back pill naming the page it returns to; diagnostics need Advanced settings.
        press("Activity")
        absent("Copy diagnostics")
        press("Sleep")
        rule.onNodeWithText("Manage sleep").assertExists()
        VoimaSettings.get(ctx).update { it.copy(advancedSettings = true) }
        press("Activity")
        rule.onNodeWithText("Copy diagnostics").assertExists()
    }

    @Test fun sectionsRunFromWhenToSleepToHistory() {
        show()
        frames()
        // With no sync app installed, Apps and sync offers nothing and stays away.
        absent("Apps and sync")
        val tops = listOf("Wait after the screen goes off", "Only when not charging", "Turn off Wi-Fi", "Turn off Bluetooth", "Battery drain", "Activity").map {
            rule.onNodeWithText(it).fetchSemanticsNode().positionInRoot.y
        }
        assertEquals(tops.sorted(), tops)
    }

    @Test fun batteryAndActivitySubPagesSkipRootPollingWhileKeepingBatteryLive() {
        val rootCmds = Collections.synchronizedList(mutableListOf<String>())
        RootClient.shared.transport = RootTransport { cmd ->
            rootCmds += cmd
            when (cmd) {
                "echo 1" -> "1".toByteArray()
                "settings get global low_power" -> "0".toByteArray()
                else -> null
            }
        }
        @Suppress("DEPRECATION")
        ctx.sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED)
                .putExtra(BatteryManager.EXTRA_LEVEL, 82)
                .putExtra(BatteryManager.EXTRA_SCALE, 100),
        )

        show()
        waitUntil("initial top-level poll", between = ::frames) { rootCmds.size >= 2 }

        // Open Battery drain sub-page: 10 consecutive 3-second polls execute 0 root calls while battery stays live.
        press("Battery drain")
        waitFor("82%")
        rootCmds.clear()

        @Suppress("DEPRECATION")
        ctx.sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED)
                .putExtra(BatteryManager.EXTRA_LEVEL, 67)
                .putExtra(BatteryManager.EXTRA_SCALE, 100),
        )
        rule.mainClock.advanceTimeBy(3_000)
        waitFor("67%")
        repeat(9) {
            rule.mainClock.advanceTimeBy(3_000)
            frames()
        }
        assertTrue("expected 0 root calls on Battery sub-page, got $rootCmds", rootCmds.isEmpty())

        // Open Activity sub-page: 10 consecutive 3-second polls execute 0 root calls.
        press("Sleep")
        press("Activity")
        rootCmds.clear()
        repeat(10) {
            rule.mainClock.advanceTimeBy(3_000)
            frames()
        }
        assertTrue("expected 0 root calls on Activity sub-page, got $rootCmds", rootCmds.isEmpty())
    }

    private fun absent(text: String) =
        assertTrue("$text is still shown", rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isEmpty())

    private fun waitFor(text: String) = waitUntil(text, between = ::frames) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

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
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SleepPageCopyTest {
    @Test fun syncSaysWhatIsMissing() {
        val missing = fi.voima.thor.sleep.AppStatus(installed = false, version = null, state = null, usable = false)
        val old = fi.voima.thor.sleep.AppStatus(installed = true, version = "3.10", state = null, usable = true)
        assertEquals("Needs BasicSync 3.19 or newer, which is not installed.", fi.voima.thor.ui.sleep.syncNeeds(missing, on = false))
        assertEquals("Turn on BasicSync above first.", fi.voima.thor.ui.sleep.syncNeeds(old, on = false))
        assertEquals("Needs BasicSync 3.19 or newer; version 3.10 is installed.", fi.voima.thor.ui.sleep.syncNeeds(old, on = true))
    }

    @Test fun foldedActivityShowsItsFirstStepAndTheRestOnPress() {
        assertEquals("Screen off", fi.voima.thor.ui.sleep.activityPreview(listOf("Screen off")))
        assertEquals("Screen off\n2 more. Press to show all.", fi.voima.thor.ui.sleep.activityPreview(listOf("Screen off", "Wi-Fi off", "Asleep")))
    }

    @Test fun lastSleepSaysWhatItUsed() {
        fun use(end: Int, charged: Boolean = false, mah: Double? = null) =
            fi.voima.thor.ui.sleep.batteryUse(fi.voima.thor.sleep.SleepSession(0, 1, 82, end, 1, charged, 0, drainMah = mah))
        assertEquals("82% to 79%, used 3.0% (150 mAh)", use(79, mah = 150.4))
        assertEquals("82% to 79%, used 3.0%", use(79))
        assertEquals("82% to 82% (20 mAh)", use(82, mah = 20.0))
        assertEquals("82% to 95%", use(95, charged = true, mah = 20.0))
    }
}

class SleepScheduleStepTest {
    @Test fun scheduleStepsSnapToQuarterHoursAndWrap() {
        assertEquals(75, stepMinutes(61, +1))
        assertEquals(60, stepMinutes(61, -1))
        assertEquals(45, stepMinutes(60, -1))
        assertEquals(1425, stepMinutes(0, -1))
        assertEquals(0, stepMinutes(1425, +1))
    }
}
