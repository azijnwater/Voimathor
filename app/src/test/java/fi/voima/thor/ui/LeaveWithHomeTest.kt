package fi.voima.thor.ui

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.dual.ControllerShortcuts
import fi.voima.thor.dual.ShortcutsStatus
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.replay.ReplayPrefs
import fi.voima.thor.replay.ShortcutsSection
import fi.voima.thor.ui.power.OverlayPage
import fi.voima.thor.ui.theme.VoimaTheme
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The Home button stops the window but keeps its pages, so what a page holds on the Thor has to follow the stop. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h1400dp-land-xxhdpi")
class LeaveWithHomeTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    private fun home() = rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
    private fun comeBack() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
    }

    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000L
        while (!done()) {
            assertTrue("timed out waiting for $what", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.sleep(10)
        }
    }

    @Test fun recordingAShortcutStopsWithTheWindow() {
        ControllerShortcuts.installForTest(ctx)
        val shortcuts = ControllerShortcuts.get(ctx)
        rule.setContent { VoimaTheme { ShortcutsSection(ReplayPrefs()) {} } }
        assertEquals(ShortcutsStatus.Idle, shortcuts.status.value)

        rule.onNodeWithText("Add a shortcut").performClick()
        rule.waitForIdle()
        until("the recording") { shortcuts.status.value != ShortcutsStatus.Idle }

        home()
        until("the button reader to stop") { shortcuts.status.value == ShortcutsStatus.Idle }
        comeBack()
        rule.onNodeWithText("New shortcut").assertExists()
    }

    @Test fun theOverlaysPositionPreviewLeavesWithTheWindow() {
        val core = VoimaPower.of(ctx)
        val overlays = VoimaPower.overlays(ctx)
        rule.setContent {
            val st by core.state.collectAsState()
            VoimaTheme { OverlayPage(core, st) }
        }
        rule.onNodeWithText("Position preview").performClick()
        rule.waitForIdle()
        assertTrue(overlays.previewing.value)

        home()
        assertFalse("it can be dragged over the game", overlays.previewing.value)
        comeBack()
        assertTrue("the page still says Done", overlays.previewing.value)

        rule.onNodeWithText("Done").performClick()
        rule.waitForIdle()
        assertFalse(overlays.previewing.value)
    }
}
