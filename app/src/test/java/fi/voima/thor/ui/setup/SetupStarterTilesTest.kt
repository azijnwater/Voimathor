package fi.voima.thor.ui.setup

import android.content.Context
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.priv.Grant
import fi.voima.thor.dual.Assistant
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.model.TileOrderState
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.ui.theme.VoimaTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Showing the panel in setup starts its service, whose background work saves a tile order of its own. */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
class SetupStarterTilesTest {
    /** Queues launched effects as the device does; the rule's own dispatcher runs them at once. */
    @get:Rule val rule = createComposeRule(StandardTestDispatcher())
    private val app = ApplicationProvider.getApplicationContext<Context>()

    @Test fun theStarterTilesAreInPlaceBeforeThePanelStarts() {
        val core = VoimaCore.get(app)
        core.settings.update { it.copy(onboardingDone = false) }
        val runtime = PanelRuntime.get(app)
        listOf(TileOrder.KEY_ORDER, TileOrder.KEY_DISABLED, TileOrder.KEY_KNOWN).forEach(runtime.prefs::remove)
        Assistant.clearMigrationFlags(app)
        // What the service does as soon as setup shows the panel.
        runtime.onRequestShowForApp = { Assistant.placeReplayTile(app) }

        rule.mainClock.autoAdvance = false
        rule.setContent {
            VoimaTheme {
                SetupWizard(core, readAccess = { Grant.entries.associateWith { true } }, start = {}, dualScreenOverride = true) {}
            }
        }
        repeat(5) { rule.mainClock.advanceTimeByFrame() }

        try {
            assertTrue("the panel was asked to show", runtime.setupPreviewActive.value)
            assertEquals("the order too", STARTER_TILE_KEYS, runtime.getTileOrderState().enabledKeys())
            assertFalse(runtime.showNetworkSpeed || runtime.showLedBrightnessSlider)
            assertTrue(runtime.showFrameTimeGraph)
            assertTrue("new players can find Edit", runtime.showEditButton)
        } finally {
            runtime.onRequestShowForApp = null
            runtime.resetTileOrder()
            runtime.showNetworkSpeed = true
            runtime.showLedBrightnessSlider = true
        }
    }

    @Test fun theStarterTilesFillPagesOfEightAndCloseUpWithoutATileTheThorLacks() {
        val order = TileOrderState(STARTER_TILE_KEYS, emptySet(), PanelTile.allKeys)
        fun pages(lacks: String?) = TileOrder.pages(order, STARTER_TILE_KEYS.filter { it != lacks }, PanelLayout().perPage)
        assertEquals(listOf(STARTER_TILE_KEYS.take(8), STARTER_TILE_KEYS.drop(8)), pages(null))
        val less = STARTER_TILE_KEYS - "instant_replay"
        assertEquals(listOf(less.take(8), less.drop(8)), pages("instant_replay"))
    }

    @Test fun anUpdateOrARerunKeepsItsTilesAndReadouts() {
        val core = VoimaCore.get(app)
        val runtime = PanelRuntime.get(app)
        runtime.resetTileOrder()
        val tiles = runtime.getTileOrderState()
        for (done in listOf(false, true)) {
            core.settings.update { it.copy(onboardingDone = done) }
            assertFalse(seedStarterPanelIfFresh(app, core, runtime))
        }
        listOf(TileOrder.KEY_ORDER, TileOrder.KEY_DISABLED, TileOrder.KEY_KNOWN).forEach(runtime.prefs::remove)
        assertFalse("a rerun without a saved order", seedStarterPanelIfFresh(app, core, runtime))
        core.settings.update { it.copy(onboardingDone = false) }
        assertEquals(tiles, runtime.getTileOrderState())
        assertTrue(runtime.showNetworkSpeed && runtime.showLedBrightnessSlider)
    }
}
