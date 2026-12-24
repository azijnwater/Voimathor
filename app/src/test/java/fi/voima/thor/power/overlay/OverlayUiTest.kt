package fi.voima.thor.power.overlay

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.power.device.MemInfo
import fi.voima.thor.power.store.OverlayElement
import fi.voima.thor.power.store.OverlayLayout
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.store.Priority
import fi.voima.thor.power.store.QuickMenuScope
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The overlay and quick-menu composables. No native graphics here: it breaks focus, and the menu is driven by keys only. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
class OverlayUiTest {
    @get:Rule val rule = createComposeRule()

    private val everything = OverlayInput(
        sample = PowerSample(
            cpuMhz = mapOf(0 to 1800, 7 to 3187), gpuMhz = 680, gpuBusy = 60, cpuC = 70, gpuC = 66,
            watts = 7.4, fps = 60.0, coreBusy = mapOf(0 to 40), ram = MemInfo(16_000_000, 9_000_000),
            chargeUah = 4_000_000, voltageMv = 4000,
        ),
        auto = autoStatus(),
        tables = null,
        fps = List(40) { 58.0 + it % 3 },
        averageDrawW = 7.0,
        sinceMs = 754_000,
    )

    @Test fun everyElementShowsItsLabelInBothLayouts() {
        val cells = OverlayContent.cells(OverlayElement.entries.toSet(), everything)
        assertEquals(OverlayElement.entries.toList(), cells.map { it.element })
        var layout by mutableStateOf(OverlayLayout.ONE_LINE)
        rule.setContent { VoimaTheme { OverlayPanel(cells, OverlayStyle(layout)) } }
        for (l in OverlayLayout.entries) {
            layout = l
            rule.waitForIdle()
            cells.forEach { c ->
                rule.onNodeWithText(c.label).assertExists("${c.label} in $l")
                rule.onNodeWithText(c.value).assertExists("${c.label}'s value in $l")
            }
            rule.onNodeWithText("1% low").assertExists()
        }
    }

    private var settings by mutableStateOf(PowerSettings(quickMenuScope = QuickMenuScope.ALL_GAMES))
    private var closed = 0

    private fun apply(w: PowerWrite) {
        settings = when (w) {
            is PowerWrite.Scope -> settings.copy(quickMenuScope = w.scope)
            is PowerWrite.Mode -> settings.copy(mode = w.mode)
            is PowerWrite.Share -> settings.copy(frameShare = w.share)
            is PowerWrite.SetPriority -> settings.copy(priority = w.priority)
            is PowerWrite.Park -> settings.copy(park = w.on)
            is PowerWrite.Fan -> settings.copy(fanMode = w.mode)
            is PowerWrite.Overlay -> settings.copy(overlay = w.on)
            is PowerWrite.Game -> settings.copy(games = settings.games + (w.settings.pkg to w.settings))
            PowerWrite.PerGameOn -> settings.copy(perGame = true)
            is PowerWrite.Position -> settings
        }
    }

    private fun menu() {
        rule.setContent {
            VoimaTheme {
                QuickMenuPanel("Hades", QuickMenu.rows(settings, GAME, 120), { row, i -> row.choices[i].writes.forEach(::apply) }) { closed++ }
            }
        }
        rule.waitForIdle()
    }

    private fun row(label: String) = rule.onNodeWithText(label)
    private fun SemanticsNodeInteraction.press(keys: List<Key>) = performKeyInput { keys.forEach { pressKey(it) } }

    @Test fun dpadMovesBetweenRowsAndLeftRightChangeTheValue() {
        menu()
        row("Changes apply to").assertIsFocused()
        row("Changes apply to").press(listOf(Key.DirectionDown))
        row("Mode").assertIsFocused()

        row("Mode").press(listOf(Key.DirectionRight))
        rule.runOnIdle { assertEquals(PowerMode.BATTERY_SAVER, settings.mode) }
        row("Mode").press(listOf(Key.DirectionLeft))
        rule.runOnIdle { assertEquals(PowerMode.AUTO, settings.mode) }
        row("Mode").press(listOf(Key.DirectionLeft))
        rule.runOnIdle { assertEquals("stops at the first choice", PowerMode.AUTO, settings.mode) }

        row("Mode").press(listOf(Key.DirectionDown, Key.DirectionDown))
        row("Auto favours").assertIsFocused()
        row("Auto favours").press(listOf(Key.DirectionRight))
        rule.runOnIdle { assertEquals(Priority.BALANCED, settings.priority) }

        row("Auto favours").press(listOf(Key.DirectionDown, Key.DirectionDown))
        row("Fan").assertIsFocused()
        row("Fan").press(listOf(Key.DirectionRight))
        rule.runOnIdle { assertEquals("from the vendor's own fan, Right picks the first", FanMode.AUTO, settings.fanMode) }

        row("Fan").press(listOf(Key.DirectionUp))
        row("Rest the fastest core").assertIsFocused()
        assertEquals(0, closed)
    }

    @Test fun aCyclesTheValue() {
        menu()
        row("Changes apply to").press(listOf(Key.DirectionDown, Key.DirectionDown, Key.DirectionDown, Key.DirectionDown))
        row("Rest the fastest core").assertIsFocused()
        row("Rest the fastest core").press(listOf(Key.DirectionCenter))
        rule.runOnIdle { assertEquals(false, settings.park) }
        row("Rest the fastest core").press(listOf(Key.DirectionCenter))
        rule.runOnIdle { assertEquals(true, settings.park) }
    }

    @Test fun modeChangesTheRowsAndFocusStays() {
        menu()
        row("Changes apply to").press(listOf(Key.DirectionDown))
        row("Mode").press(listOf(Key.DirectionRight))
        rule.onNodeWithText("Target fps").assertDoesNotExist()
        row("Mode").assertIsFocused()
        row("Mode").press(listOf(Key.DirectionDown))
        row("Fan").assertIsFocused()
    }

    @Test fun scopeRowSwitchesWhereChangesGo() {
        menu()
        row("Changes apply to").press(listOf(Key.DirectionLeft))
        rule.runOnIdle { assertEquals(QuickMenuScope.THIS_GAME, settings.quickMenuScope) }
        row("Changes apply to").press(listOf(Key.DirectionDown, Key.DirectionRight))
        rule.runOnIdle {
            assertEquals(PowerMode.AUTO, settings.mode)
            assertEquals(true, settings.perGame)
            assertEquals(PowerMode.BATTERY_SAVER, (settings.games.getValue(GAME).mode as fi.voima.thor.power.store.GameMode.Of).mode)
        }
    }

    @Test fun bCloses() {
        menu()
        row("Changes apply to").press(listOf(Key.DirectionDown))
        row("Mode").press(listOf(Key.ButtonB))
        rule.runOnIdle { assertEquals(1, closed) }
        row("Mode").press(listOf(Key.Back))
        rule.runOnIdle { assertEquals(2, closed) }
    }
}
