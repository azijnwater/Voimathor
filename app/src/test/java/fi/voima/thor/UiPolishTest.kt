package fi.voima.thor

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.ui.assistant.PanelSettings
import fi.voima.thor.ui.assistant.BottomScreenPage
import fi.voima.thor.ui.power.fanModeLine
import fi.voima.thor.ui.power.drawTile
import fi.voima.thor.ui.screens.powerReason
import fi.voima.thor.ui.theme.VoimaTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.priv.Grant
import fi.voima.thor.ui.AppShell
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.components.Card
import fi.voima.thor.ui.setup.AccessRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What Home, Fan and the Bottom screen menu tell a person, and how the menu is reached by keys. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
class UiPolishTest {
    @get:Rule val rule = createComposeRule()

    @Test fun chargingReadsAsChargingNotNegativeDraw() {
        assertEquals("Charging" to "4.2 W", drawTile(PowerSample(watts = 4.2, charging = true)))
        assertEquals("Power draw" to "6.8 W", drawTile(PowerSample(watts = 6.8)))
        assertEquals("Power draw" to "-", drawTile(PowerSample()))
    }

    @Test fun homeSaysWhyTheModeInEffectDiffersFromThePick() {
        assertNull(powerReason(manage = true, gameHeld = false, gamesWithOwnSettings = 0))
        assertEquals("Manage power is off, so the Thor's own settings apply.", powerReason(false, gameHeld = true, gamesWithOwnSettings = 3))
        assertEquals("A game's own settings apply until it closes.", powerReason(true, gameHeld = true, gamesWithOwnSettings = 3))
        assertEquals("2 games have their own settings.", powerReason(true, gameHeld = false, gamesWithOwnSettings = 2))
        assertEquals("1 game has its own settings.", powerReason(true, gameHeld = false, gamesWithOwnSettings = 1))
    }

    @Test fun eachThorFanModeHasOneLineAndCustomNone() {
        listOf(FanMode.SILENT, FanMode.SMART, FanMode.SPORT).forEach { assertNotNull(fanModeLine(it)) }
        assertNull(fanModeLine(FanMode.CUSTOM))
    }

    @Test fun bottomScreenMenuStartsWithThePanelAndShowsValues() {
        val panel = PanelSettings(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        panel.runtime.resetTileOrder()
        rule.setContent { VoimaTheme { androidx.compose.foundation.layout.Column { BottomScreenPage() } } }
        // Instant replay is off by default, and its row says so.
        rule.onNode(androidx.compose.ui.test.hasText("Instant replay") and androidx.compose.ui.test.hasText("Off")).assertExists()
        // The panel's Show button sits above the menu: Up from the first menu row reaches it, Down comes back.
        rule.onNodeWithText("Toggles").requestFocus()
        rule.onNodeWithText("Toggles").performKeyInput { pressKey(Key.DirectionUp) }
        rule.onNodeWithText("Show").assertIsFocused()
        rule.onNodeWithText("Show").performKeyInput { pressKey(Key.DirectionDown) }
        rule.onNodeWithText("Toggles").assertIsFocused()
    }

    @Test fun powerTabBarHasFiveSubjectsAndIsWalkedByDpad() {
        rule.mainClock.autoAdvance = false
        rule.setContent { VoimaTheme { AppShell(VoimaCore.get(LocalContext.current), start = Dest.POWER) {} } }
        rule.mainClock.advanceTimeBy(500)
        // No catch-all tab and no Lights tab: lights, backup and diagnostics live on Device.
        assertEquals(0, rule.onAllNodesWithText("More").fetchSemanticsNodes().size)
        // The one "Lights" is the rail's own section.
        assertEquals(1, rule.onAllNodesWithText("Lights").fetchSemanticsNodes().size)
        rule.onNodeWithText("Performance").requestFocus()
        listOf("Fan", "Games", "Overlay", "Device").forEach { next ->
            rule.onNodeWithText("Performance").performKeyInput { pressKey(Key.DirectionRight) }
            rule.mainClock.advanceTimeBy(200)
            rule.onNodeWithText(next).assertIsFocused()
        }
        rule.onNodeWithText("Device").performKeyInput { pressKey(Key.DirectionCenter) }
        // The live readings keep the page busy, so step the clock and let the main looper run in between.
        rule.mainClock.advanceTimeBy(500)
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Back up or restore").assertExists()
        rule.onNodeWithText("Copy diagnostics").assertExists()
    }

    @Test fun accessRowKeepsFocusWhenItsGrantArrives() {
        var status by mutableStateOf(Grant.entries.associateWith { it == Grant.PSERVER })
        rule.setContent { VoimaTheme { Card { AccessRows(status) { status = it } } } }
        val row = rule.onNodeWithText("Notifications")
        row.requestFocus()
        row.assertIsFocused()
        rule.onAllNodesWithText("Allow").fetchSemanticsNodes().size.let { assertEquals(Grant.entries.size - 1 - noManualPage(), it) }
        status = status + (Grant.NOTIFICATIONS to true)
        rule.waitForIdle()
        // Same row, same place, still focused; it now says Allowed and Grant all counts one fewer.
        rule.onNodeWithText("Notifications").assertIsFocused()
        rule.onNodeWithText("${Grant.entries.size - 2} still to allow").assertExists()
    }

    /** Grants with no system page of their own (they need root), so they show "Needs root", not Allow. */
    private fun noManualPage(): Int {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        return Grant.entries.count { it != Grant.PSERVER && fi.voima.thor.core.priv.Privileges.manualIntent(ctx, it) == null }
    }
}
