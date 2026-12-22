package fi.voima.thor.ui.assistant

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.panel.service.PanelRuntime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/** Bottom screen shows tiles and switches, all of which an app can read by itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PageVisitWorkTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val before = RootClient.shared.transport
    private val starts = CopyOnWriteArrayList<String>()

    @After fun restore() { RootClient.shared.transport = before }

    @Test fun openingBottomScreenStartsNoRootProcess() = runBlocking {
        val runtime = PanelRuntime.get(ctx)
        RootClient.shared.transport = RootTransport { command ->
            if ("launch_panel_worker" in command) {
                starts += command
                throw IllegalStateException("no worker in this test")
            }
            null
        }
        val panel = PanelSettings(ctx)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        val brightness = runtime.controls.state.value.topBrightness
        panel.refreshOnResume()
        assertEquals(emptyList<String>(), starts.toList())
        assertEquals("the last known value stays", brightness, runtime.controls.state.value.topBrightness)

        // The panel itself does need it.
        runtime.controls.refreshAll(includePrivilegedCast = false)
        assertTrue(starts.isNotEmpty())
    }
}
