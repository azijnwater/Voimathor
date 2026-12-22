package fi.voima.thor.panel.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.ui.assistant.PanelSettings
import fi.voima.thor.ui.assistant.PanelStatus
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Setup runs the panel service for its preview, long before the player has chosen which panel the AYN button opens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class StockTakeoverTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val runtime = PanelRuntime.get(app)

    @After fun reset() {
        DirectBootOnboarding.clear(app)
        runtime.replaceStockPreferred = true
    }

    @Test fun openingSettingsDoesNotLeaveJobsInTheLongLivedPanelService() {
        val service = runtime.scope.coroutineContext[Job]!!
        val before = service.children.toSet()
        repeat(20) { PanelSettings(app).readSnapshot() }
        assertEquals(0, service.children.count { it !in before && it.isActive })
    }

    @Test fun theStockPanelIsLeftAloneUntilSetupIsFinished() {
        DirectBootOnboarding.setDone(app, false)
        runtime.replaceStockPreferred = true
        assertFalse(runtime.takesOverStock)

        DirectBootOnboarding.setDone(app, true)
        assertTrue(runtime.takesOverStock)

        runtime.replaceStockPreferred = false
        assertFalse(runtime.takesOverStock)
    }

    /** Setup's tile editor shows this state too, next to its Reconnect button. */
    @Test fun panelConnectionDoesNotCallTheStockPanelReplacedDuringSetup() {
        DirectBootOnboarding.setDone(app, false)
        runtime.replaceStockPreferred = true
        assertFalse(PanelSettings(app).stockDisabled)
        assertFalse(PanelStatus.read(runtime).stockDisabled)

        DirectBootOnboarding.setDone(app, true)
        assertTrue(PanelSettings(app).stockDisabled)
    }
}
