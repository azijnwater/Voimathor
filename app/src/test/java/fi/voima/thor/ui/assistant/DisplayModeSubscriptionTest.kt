package fi.voima.thor.ui.assistant

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.root.ScreenRecordState
import fi.voima.thor.panel.service.PanelRuntime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Setup and the tile editor stand beside the open panel, which has new readings several times a second. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DisplayModeSubscriptionTest {
    @get:Rule val rule = createComposeRule()
    private val runtime = PanelRuntime.get(ApplicationProvider.getApplicationContext<Context>())
    private var byMode = 0
    private var byState = 0

    @After fun reset() = runtime.updateRecordingState(ScreenRecordState(recording = false))

    @Composable private fun ModeReader() {
        runtime.displayMode()
        SideEffect { byMode++ }
    }

    @Composable private fun StateReader() {
        runtime.uiState.collectAsState().value.displayMode
        SideEffect { byState++ }
    }

    @Test fun readingsLeaveAScreenThatOnlyNeedsTheDisplayModeAlone() {
        rule.setContent {
            ModeReader()
            StateReader()
        }
        rule.waitForIdle()
        byMode = 0
        byState = 0

        for (second in 1..5L) {
            rule.runOnIdle { runtime.updateRecordingState(ScreenRecordState(recording = true, elapsedMs = second * 1_000)) }
            rule.waitForIdle()
        }

        assertTrue("the panel's state did change: $byState", byState >= 5)
        assertEquals(0, byMode)
    }
}
