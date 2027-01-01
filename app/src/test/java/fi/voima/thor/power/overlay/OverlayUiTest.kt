package fi.voima.thor.power.overlay

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.power.device.MemInfo
import fi.voima.thor.power.store.OverlayElement
import fi.voima.thor.power.store.OverlayLayout
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.store.Priority
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    /** The window follows the outer size, and the background is as wide as the text. */
    @Test fun digitsThatComeAndGoLeaveTheWindowItsSize() {
        fun cells(busy: Int, vararg elements: OverlayElement) =
            OverlayContent.cells(elements.toSet(), everything.copy(sample = PowerSample(gpuBusy = busy, coreBusy = mapOf(0 to 5))))
        val both = arrayOf(OverlayElement.GPU_LOAD, OverlayElement.CPU_LOAD)
        var cells by mutableStateOf(cells(100, *both))
        var layout by mutableStateOf(OverlayLayout.ONE_LINE)
        val windows = mutableListOf<IntSize>()
        val texts = mutableListOf<IntSize>()
        rule.setContent {
            VoimaTheme { Box(Modifier.onSizeChanged { windows += it }) { OverlayPanel(cells, OverlayStyle(layout), onSize = { texts += it }) } }
        }
        for (l in OverlayLayout.entries) {
            layout = l
            cells = cells(100, *both)
            rule.waitForIdle()
            windows.clear()
            texts.clear()
            repeat(20) {
                cells = cells(if (it % 2 == 0) 9 else 100, *both)
                rule.waitForIdle()
            }
            assertEquals("new window sizes in $l", 0, windows.size)
            assertEquals("new text sizes in $l", 20, texts.size)
            cells = cells(100, OverlayElement.GPU_LOAD)
            rule.waitForIdle()
            assertEquals("the window with one element less in $l", texts.last(), windows.last())
        }
    }

    /** The system measures the window a second time at exactly the size it got. */
    @Test fun theBackgroundStaysAsWideAsTheTextInAWiderWindow() {
        var text = IntSize.Zero
        rule.setContent {
            VoimaTheme {
                Box(Modifier.requiredSize(600.dp, 200.dp), propagateMinConstraints = true) {
                    OverlayPanel(OverlayContent.cells(setOf(OverlayElement.GPU_LOAD), everything), OverlayStyle(), onSize = { text = it })
                }
            }
        }
        rule.waitForIdle()
        assertTrue("$text", text.width in 1 until with(rule.density) { 600.dp.roundToPx() })
        assertTrue("$text", text.height in 1 until with(rule.density) { 200.dp.roundToPx() })
    }

    private var settings by mutableStateOf(PowerSettings(perGame = true))
    private var closed = 0

    private fun apply(w: PowerWrite) {
        settings = when (w) {
            is PowerWrite.Mode -> settings.copy(mode = w.mode)
            is PowerWrite.Share -> settings.copy(frameShare = w.share)
            is PowerWrite.SetPriority -> settings.copy(priority = w.priority)
            is PowerWrite.Park -> settings.copy(park = w.on)
            is PowerWrite.FanSpeed -> settings
            is PowerWrite.Fan -> settings.copy(fanMode = w.mode)
            is PowerWrite.Overlay -> settings.copy(overlay = w.on)
            is PowerWrite.Game -> settings.copy(games = settings.games + (w.settings.pkg to w.settings))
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

    private val own get() = settings.games[GAME]

    @Test fun dpadMovesBetweenRowsAndLeftRightChangeTheValue() {
        menu()
        row("Mode").assertIsFocused()
        rule.onNodeWithText("Use global (Auto)").assertExists()
        repeat(2) { row("Mode").press(listOf(Key.DirectionRight)) }
        rule.runOnIdle { assertEquals(GameMode.Of(PowerMode.BATTERY_SAVER), own?.mode) }
        row("Mode").press(listOf(Key.DirectionLeft))
        rule.runOnIdle { assertEquals(GameMode.Of(PowerMode.AUTO), own?.mode) }
        repeat(2) { row("Mode").press(listOf(Key.DirectionLeft)) }
        rule.runOnIdle { assertEquals("stops at the general setting", null, own?.mode) }

        row("Mode").press(listOf(Key.DirectionDown, Key.DirectionDown))
        row("Auto favours").assertIsFocused()
        row("Auto favours").press(listOf(Key.DirectionRight))
        rule.runOnIdle { assertEquals(Priority.EFFICIENT, own?.priority) }

        row("Auto favours").press(listOf(Key.DirectionDown, Key.DirectionDown))
        row("Fan").assertIsFocused()
        row("Fan").press(listOf(Key.DirectionRight))
        rule.runOnIdle { assertEquals(FanMode.AUTO to null, own?.fan to settings.fanMode) }

        row("Fan").press(listOf(Key.DirectionUp))
        row("Rest the fastest core").assertIsFocused()
        assertEquals(0, closed)
    }

    @Test fun aCyclesTheValue() {
        menu()
        row("Mode").press(listOf(Key.DirectionDown, Key.DirectionDown, Key.DirectionDown))
        row("Rest the fastest core").assertIsFocused()
        for (want in listOf(true, false, null)) {
            row("Rest the fastest core").press(listOf(Key.DirectionCenter))
            rule.runOnIdle { assertEquals(want, own?.park) }
        }
    }

    @Test fun modeChangesTheRowsAndFocusStays() {
        menu()
        repeat(2) { row("Mode").press(listOf(Key.DirectionRight)) }
        rule.onNodeWithText("Target fps").assertDoesNotExist()
        row("Mode").assertIsFocused()
        row("Mode").press(listOf(Key.DirectionDown))
        row("Fan").assertIsFocused()
    }

    @Test fun perGameOffChangesGeneralSettingsInQuickMenu() {
        settings = PowerSettings(perGame = false)
        menu()
        rule.onNodeWithText("Auto").assertExists()
        row("Mode").press(listOf(Key.DirectionRight))
        rule.runOnIdle {
            assertEquals(PowerMode.BATTERY_SAVER, settings.mode)
            assertEquals(false, settings.perGame)
            assertEquals(null, own)
        }
    }

    @Test fun bCloses() {
        menu()
        row("Mode").press(listOf(Key.ButtonB))
        rule.runOnIdle { assertEquals(1, closed) }
        row("Mode").press(listOf(Key.Back))
        rule.runOnIdle { assertEquals(2, closed) }
    }
}
