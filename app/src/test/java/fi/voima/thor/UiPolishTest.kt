package fi.voima.thor

import androidx.compose.foundation.layout.width
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.ui.assistant.PanelSettings
import fi.voima.thor.ui.assistant.BottomScreenPage
import fi.voima.thor.ui.power.fanModeLine
import fi.voima.thor.ui.power.drawTile
import fi.voima.thor.ui.screens.SystemScreen
import fi.voima.thor.ui.screens.powerReason
import fi.voima.thor.core.settings.AppTheme
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.ui.theme.Voima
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
import org.junit.Assert.assertTrue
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

    @Test fun eachVoimaFanProfileHasOneLine() {
        (FanMode.PROFILES - FanMode.CUSTOM + FanMode.STOCK).forEach {
            assertNotNull(fanModeLine(it))
        }
    }

    @Test fun bottomScreenStartsWithThePanelAndHoldsItsSettings() {
        val panel = PanelSettings(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        panel.runtime.resetTileOrder()
        panel.runtime.setLayout(fi.voima.thor.panel.model.PanelLayout())
        rule.setContent { VoimaTheme { androidx.compose.foundation.layout.Column { BottomScreenPage() } } }
        // The panel card leads: its tile count, and the tile actions sit together.
        rule.onNodeWithText(" tiles on ", substring = true).assertExists()
        // The everyday settings are on the page itself; the Mode page's contents wait for Advanced settings.
        listOf("Appearance", "Show music controls", "Use this panel for the AYN button", "Temperature unit").forEach {
            rule.onNodeWithText(it).assertExists()
        }
        rule.onNodeWithText("Display modes").assertDoesNotExist()
        // Up from the first row under the card reaches the panel card's actions.
        rule.onNodeWithText("Appearance").requestFocus()
        rule.onNodeWithText("Appearance").performKeyInput { pressKey(Key.DirectionUp) }
        rule.waitForIdle()
        rule.onNodeWithText("Appearance").assertIsNotFocused()
        rule.onNodeWithText("Show panel").assertDoesNotExist()
        val card = listOf("Edit panel", "Reconnect")
        assertTrue(card.any { rule.onAllNodes(androidx.compose.ui.test.hasText(it) and androidx.compose.ui.test.isFocused()).fetchSemanticsNodes().isNotEmpty() })
    }

    @Test fun powerTabBarHasFourSubjectsAndIsWalkedByDpad() {
        rule.mainClock.autoAdvance = false
        rule.setContent { VoimaTheme { AppShell(VoimaCore.get(LocalContext.current), start = Dest.POWER) {} } }
        rule.mainClock.advanceTimeBy(500)
        // No catch-all tab, no Lights tab and no Device tab: device health and diagnostics live under System.
        assertEquals(0, rule.onAllNodesWithText("More").fetchSemanticsNodes().size)
        // The one "Lights" is the rail's own section.
        assertEquals(1, rule.onAllNodesWithText("Lights").fetchSemanticsNodes().size)
        rule.onNodeWithText("Performance").requestFocus()
        listOf("Fan", "Games", "Overlay").forEach { next ->
            rule.onNodeWithText("Performance").performKeyInput { pressKey(Key.DirectionRight) }
            rule.mainClock.advanceTimeBy(200)
            rule.onNodeWithText(next).assertIsFocused()
        }
        assertEquals(0, rule.onAllNodesWithText("Device").fetchSemanticsNodes().size)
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

    @Test fun appThemeChangesImmediatelyAndLeavesThePanelAlone() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val panel = PanelSettings(ctx)
        val original = panel.runtime.themeId
        var dark: Boolean? = null
        rule.setContent {
            VoimaTheme {
                val current = Voima.Dark
                androidx.compose.runtime.SideEffect { dark = current }
                androidx.compose.foundation.layout.Column { SystemScreen(rerunSetup = {}) }
            }
        }
        for (choice in listOf(AppTheme.DARK, AppTheme.LIGHT, AppTheme.SYSTEM)) {
            // The Language row below has a "Follow system" too.
            rule.onAllNodesWithText(choice.label).onFirst().performClick()
            rule.runOnIdle {
                assertEquals(choice == AppTheme.DARK, dark)
                assertEquals(choice, VoimaSettings.get(ctx).value.appTheme)
                assertEquals(original, panel.runtime.themeId)
            }
        }
    }

    /** At the Thor's own density a card width rarely falls on a whole pixel: the last card must still fit in its row. */
    @Config(sdk = [33], qualifiers = "w832dp-h420dp-land-369dpi")
    @Test fun fontCardsFillTheirRow() {
        var width by androidx.compose.runtime.mutableStateOf(570)
        rule.setContent {
            VoimaTheme {
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.width(width.dp)) {
                    fi.voima.thor.ui.assistant.PanelFontPicker(fi.voima.thor.panel.theme.PanelFont.ROBOTO, fi.voima.thor.panel.theme.PanelStyle.AYN) {}
                }
            }
        }
        for (w in 570..580) {
            width = w
            rule.waitForIdle()
            fun left(name: String) = rule.onNodeWithText(name).getUnclippedBoundsInRoot().left
            assertTrue("$w dp: Nunito at ${left("Nunito")} is not beside Roboto at ${left("Roboto")}", left("Nunito") > left("Roboto"))
        }
    }

    /** Blur needs a see-through background: until there is one, its stepper does nothing. */
    @Test fun blurWaitsForASeeThroughBackground() {
        val panel = PanelSettings(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        panel.write { overlayTransparencyPercent = 0 }
        rule.setContent {
            VoimaTheme {
                val snap = panel.snapshot()
                androidx.compose.foundation.layout.Column { fi.voima.thor.ui.assistant.AppearancePage(panel, snap) }
            }
        }
        val before = panel.runtime.overlayBlurPercent
        fun right() {
            rule.onNodeWithText("Background blur").requestFocus().performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionRight) }
            rule.waitForIdle()
        }
        right()
        assertEquals(before, panel.runtime.overlayBlurPercent)
        panel.write { overlayTransparencyPercent = 20 }
        rule.waitForIdle()
        right()
        assertEquals(before + 5, panel.runtime.overlayBlurPercent)
        panel.write { overlayBlurPercent = before }
        panel.write { overlayTransparencyPercent = 0 }
    }
}
