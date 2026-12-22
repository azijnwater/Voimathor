package fi.voima.thor.ui

import android.content.Context
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.panel.ui.ThorPanelCallbacks
import fi.voima.thor.panel.ui.ThorPanelScreen
import fi.voima.thor.panel.ui.ThorPanelUiState
import fi.voima.thor.ui.assistant.AssistantTab
import fi.voima.thor.ui.power.PowerTab
import fi.voima.thor.ui.screens.SystemPage
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A page nobody touches composes only when a reading changes, never on every frame. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-xxhdpi")
class PagesAtRestTest {
    @get:Rule val rule = createComposeRule()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    /** Without it the Lights page only says that lights are not supported. */
    @org.junit.Before fun lights() { fi.voima.thor.lights.LightsUiFakes.install(ctx) }

    @org.junit.After fun noLights() = fi.voima.thor.lights.LightsUiFakes.uninstall()

    @Test fun pagesComeToRest() {
        rule.mainClock.autoAdvance = false
        lateinit var nav: AppNav
        rule.setContent {
            VoimaTheme {
                nav = rememberAppNav(Dest.HOME)
                AppShell(VoimaCore.get(ctx), nav = nav, rerunSetup = {})
            }
        }
        val routes = Dest.entries.map { AppRoute(it) } +
            PowerTab.entries.map { AppRoute(Dest.POWER, it.name) } +
            AssistantTab.entries.map { AppRoute(Dest.BOTTOM_SCREEN, it.name) } +
            SystemPage.entries.map { AppRoute(Dest.SYSTEM, it.name) } + AppRoute(Dest.LIGHTS, "presets")
        val counts = routes.associate { route ->
            // Delivered now: with a stopped clock it would otherwise wait for waitForIdle, and the page would open inside
            // the frames that are counted.
            rule.runOnUiThread {
                nav.go(route)
                Snapshot.sendApplyNotifications()
            }
            rule.mainClock.advanceTimeBy(1_500)
            rule.waitForIdle()
            val before = changes()
            repeat(60) { rule.mainClock.advanceTimeByFrame() }
            "${route.dest} ${route.child.orEmpty()}" to changes() - before
        }
        assertEquals("changes in 60 frames", emptyMap<String, Long>(), counts.filterValues { it > LIMIT })
    }

    /** One new reading is one pass over the panel, on either page and with both pages kept. */
    @Test fun aReadingComposesThePanelOnce() {
        rule.mainClock.autoAdvance = false
        var state by mutableStateOf(ThorPanelUiState(activeTab = 0))
        // One instance, as in the app: new callbacks would rebuild every card.
        val callbacks = ThorPanelCallbacks()
        rule.setContent { ThorPanelScreen(state, callbacks) }
        rule.mainClock.advanceTimeBy(1_500)
        state = state.copy(activeTab = 1)
        rule.mainClock.advanceTimeBy(1_500)
        rule.waitForIdle()
        val rest = changes()
        repeat(60) { rule.mainClock.advanceTimeByFrame() }
        val idle = changes() - rest
        val before = changes()
        repeat(20) { i ->
            state = state.copy(telemetry = state.telemetry.copy(fps = 30 + i, cpuTempC = 40f + i))
            rule.waitForIdle()
            repeat(3) { rule.mainClock.advanceTimeByFrame() }
        }
        assertTrue("$idle changes in 60 frames at rest", idle <= LIMIT)
        assertEquals("passes for 20 readings", 20L, changes() - before)
    }

    private fun changes() = Recomposer.runningRecomposers.value.sumOf { it.changeCount }

    private companion object {
        const val LIMIT = 5L
    }
}
