package fi.voima.thor

import android.content.Context
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.AppLanguage
import fi.voima.thor.core.ButtonPress
import fi.voima.thor.core.FollowsLanguage
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.priv.Grant
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.dual.ControllerShortcuts
import fi.voima.thor.dual.ShortcutsStatus
import fi.voima.thor.lights.LightsUiFakes
import fi.voima.thor.lights.Rgb
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.replay.CaptureShortcuts
import fi.voima.thor.replay.ReplayPrefs
import fi.voima.thor.ui.AppNav
import fi.voima.thor.ui.AppRoute
import fi.voima.thor.ui.AppShell
import fi.voima.thor.ui.CloseLabel
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.DraftGate
import fi.voima.thor.ui.GuardDraft
import fi.voima.thor.ui.LocalNav
import fi.voima.thor.ui.assistant.AssistantTab
import fi.voima.thor.ui.assistant.PanelEditorPage
import fi.voima.thor.ui.assistant.PanelSettings
import fi.voima.thor.ui.components.WithFocusNavigation
import fi.voima.thor.ui.power.SavedProfilesPage
import fi.voima.thor.ui.screens.BackupAndResetSection
import fi.voima.thor.ui.screens.EqualizerTag
import fi.voima.thor.ui.screens.Picking
import fi.voima.thor.ui.screens.PickerCard
import fi.voima.thor.ui.screens.ShortcutBook
import fi.voima.thor.ui.screens.UpdateDialog
import fi.voima.thor.ui.screens.WhatsNewCard
import fi.voima.thor.ui.lights.ColourPicker
import fi.voima.thor.sound.EqualizerPreset
import fi.voima.thor.sound.EqualizerState
import fi.voima.thor.sound.FLAT
import fi.voima.thor.ui.setup.SetupWizard
import fi.voima.thor.ui.setup.Step
import fi.voima.thor.ui.theme.VoimaTheme
import fi.voima.thor.update.Change
import fi.voima.thor.update.ChangeKind
import fi.voima.thor.update.Release
import fi.voima.thor.update.ReleaseApk
import fi.voima.thor.update.Version
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * End-to-end controller and stick navigation tests across every screen, sub-page, editor, dialog, setup step,
 * scrolling list, disabled/hidden row, compact width and both English and Simplified Chinese.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-369dpi")
class StickNavigationTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Before fun setup() {
        AppLanguage.pick(ctx, AppLanguage.ENGLISH)
        VoimaSettings.get(ctx).update { it.copy(advancedSettings = false) }
        LightsUiFakes.install(ctx)
        ControllerShortcuts.installForTest(ctx)
    }

    @After fun tearDown() {
        AppLanguage.pick(ctx, AppLanguage.SYSTEM)
        VoimaSettings.get(ctx).update { it.copy(advancedSettings = false) }
        VoimaPower.of(ctx).apply {
            setMode(PowerMode.AUTO)
            setWattLimit(0)
            deleteAllSetups()
        }
        LightsUiFakes.uninstall()
    }

    private fun focusedNode(): SemanticsNode? =
        rule.onAllNodes(isFocused()).fetchSemanticsNodes().firstOrNull()

    private fun focusedLabel(): String {
        val node = focusedNode() ?: return "<NONE>"
        val texts = mutableListOf<String>()
        fun collect(n: SemanticsNode) {
            n.config.getOrNull(SemanticsProperties.Text)?.forEach { texts += it.text }
            n.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { texts += it }
            if (texts.isEmpty()) n.children.forEach(::collect)
        }
        collect(node)
        return texts.firstOrNull().orEmpty()
    }

    private fun sendDown(keyCode: Int, repeat: Int = 0) {
        val ev = KeyEvent(100L, 100L + repeat * 50L, KeyEvent.ACTION_DOWN, keyCode, repeat)
        rule.onNode(isFocused()).performKeyPress(androidx.compose.ui.input.key.KeyEvent(ev))
        rule.waitForIdle()
    }

    private fun sendUp(keyCode: Int) {
        val ev = KeyEvent(100L, 500L, KeyEvent.ACTION_UP, keyCode, 0)
        rule.onNode(isFocused()).performKeyPress(androidx.compose.ui.input.key.KeyEvent(ev))
        rule.waitForIdle()
    }

    private fun press(keyCode: Int) {
        sendDown(keyCode, 0)
        sendUp(keyCode)
    }

    private fun hold(keyCode: Int, steps: Int): List<String> {
        val trail = mutableListOf<String>()
        for (r in 0 until steps) {
            sendDown(keyCode, r)
            trail += focusedLabel()
        }
        sendUp(keyCode)
        return trail
    }

    private fun mountShell(start: Dest, nav: AppNav? = null) {
        rule.setContent {
            FollowsLanguage {
                VoimaTheme {
                    if (nav != null) AppShell(VoimaCore.get(LocalContext.current), nav = nav) {}
                    else AppShell(VoimaCore.get(LocalContext.current), start = start) {}
                }
            }
        }
        rule.waitForIdle()
    }

    // ---- 1. Rail, Header (Close), and L1/R1 -------------------------------------------------------------------

    private val header get() = setOf("Search settings", CloseLabel)

    @Test fun railStopsWhenHeldAndExitsToTheHeaderOnlyOnNewPush() {
        mountShell(Dest.SYSTEM)
        assertEquals("System", focusedLabel())

        // Holding Up walks through the entire rail and stops at Home instead of jumping into the header.
        val upTrail = hold(KeyEvent.KEYCODE_DPAD_UP, 12)
        assertEquals("Home", upTrail.last())
        assertTrue("Held Up must never reach the header", upTrail.none { it in header })

        // A new push Up at Home reaches the search, with Close to its right.
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("Search settings", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("Search settings", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(CloseLabel, focusedLabel())

        // On Close, Right and Up stay on Close; Down returns to Home in the rail.
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(CloseLabel, focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(CloseLabel, focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("Home", focusedLabel())

        // Holding Down stops at System, and Left anywhere in the rail stays put.
        val downTrail = hold(KeyEvent.KEYCODE_DPAD_DOWN, 12)
        assertEquals("System", downTrail.last())
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("System", focusedLabel())
    }

    @Test fun shouldersKeepSwitchingSectionsAndMaintainFocusArea() {
        val nav = AppNav(AppRoute(Dest.HOME))
        mountShell(Dest.HOME, nav)
        assertEquals("Home", focusedLabel())
        press(KeyEvent.KEYCODE_BUTTON_R1)
        assertEquals(Dest.BOTTOM_SCREEN, nav.route.dest)
        assertEquals("Bottom screen", focusedLabel())

        // Enter content, then switch section with R1: focus stays in content on the new section.
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Edit panel", focusedLabel())
        press(KeyEvent.KEYCODE_BUTTON_R1)
        assertEquals(Dest.POWER, nav.route.dest)
        assertEquals("Performance", focusedLabel())

        // L1 goes back to Bottom screen content.
        press(KeyEvent.KEYCODE_BUTTON_L1)
        assertEquals(Dest.BOTTOM_SCREEN, nav.route.dest)
        assertEquals("Edit panel", focusedLabel())
    }

    // ---- 2. Every top-level page: entry at top, walls, held stops, return to rail & back ----------------------

    @Test fun everyPageObeysSectionEntryWallsAndReturn() {
        val nav = AppNav(AppRoute(Dest.HOME))
        mountShell(Dest.HOME, nav)

        val expectedFirst = mapOf(
            Dest.HOME to "Device health",
            Dest.BOTTOM_SCREEN to "Edit panel",
            Dest.POWER to "Performance",
            Dest.SHORTCUTS to "Press",
            Dest.CAPTURE to "Instant replay",
            Dest.SLEEP to "Manage sleep",
            Dest.LIGHTS to "Manage lights",
            Dest.SYSTEM to "Follow system",
        )

        for (dest in Dest.entries) {
            rule.runOnUiThread { nav.select(dest) }
            rule.waitForIdle()
            rule.onAllNodesWithText(dest.label).onFirst().requestFocus()
            rule.waitForIdle()

            // Entering from rail always lands at the top of the page.
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            val entered = focusedLabel()
            assertEquals("First entry on $dest", expectedFirst.getValue(dest), entered)

            // Holding Up at top never escapes to Close.
            val upHeld = hold(KeyEvent.KEYCODE_DPAD_UP, 3)
            assertTrue("Up from $dest must never reach the header", upHeld.none { it in header })
            press(KeyEvent.KEYCODE_DPAD_UP)
            assertFalse("Fresh Up from $dest top must never reach the header", focusedLabel() in header)

            // Holding Right across any top row never escapes to Close.
            val rightHeld = hold(KeyEvent.KEYCODE_DPAD_RIGHT, 6)
            assertTrue("Held Right on $dest must never reach the header", rightHeld.none { it in header })
            val rightEdge = focusedLabel()
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertEquals("Fresh Right at right edge on $dest must stop", rightEdge, focusedLabel())

            // Holding Left walks back to left edge and stops instead of escaping to rail while held.
            if (rightEdge != entered) {
                val leftHeld = hold(KeyEvent.KEYCODE_DPAD_LEFT, 8)
                assertFalse("Held Left on $dest must not escape to rail", dest.label == leftHeld.last())
            }

            // A new push Left at the left edge goes cleanly to the active rail item.
            press(KeyEvent.KEYCODE_DPAD_LEFT)
            assertEquals("Fresh Left from $dest goes to rail", dest.label, focusedLabel())

            // Coming back Right returns to where focus left that page.
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertNotEquals("Returning to $dest leaves rail", dest.label, focusedLabel())
        }
    }

    // ---- 3. Home: ChoiceChips hold-stop, fresh exit to rail, and focus restoration ----------------------------

    @Test fun homeChoiceChipsHoldStopAndRestoreFocus() {
        mountShell(Dest.HOME)
        press(KeyEvent.KEYCODE_DPAD_RIGHT) // Device health
        press(KeyEvent.KEYCODE_DPAD_DOWN) // Power mode -> Auto (selected)
        assertEquals("Auto", focusedLabel())

        // Hold Right stops at Max; fresh Right stays on Max (never jumps to Close).
        val right = hold(KeyEvent.KEYCODE_DPAD_RIGHT, 6)
        assertEquals(listOf("Battery saver", "Balanced", "Max", "Max", "Max", "Max"), right)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Max", focusedLabel())

        // Hold Left walks to Auto and stops while held.
        val left = hold(KeyEvent.KEYCODE_DPAD_LEFT, 6)
        assertEquals(listOf("Balanced", "Battery saver", "Auto", "Auto", "Auto", "Auto"), left)

        // Move to Balanced, go Down to Games, Up restores Balanced!
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Balanced", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("Games", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("Balanced", focusedLabel())

        // Go to Games, Left -> Home rail, Right -> restores Games!
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("Games", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("Home", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Games", focusedLabel())
    }

    // ---- 4. Power tabs: all 4 tabs, held stops, Up from content always returns to active tab -----------------

    @Test fun powerTabsAndTabContentStaySeparatedAndRestore() {
        mountShell(Dest.POWER)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Performance", focusedLabel())

        // Walk tabs Right with hold -> stops at Overlay; fresh Right stays on Overlay.
        val rightTabs = hold(KeyEvent.KEYCODE_DPAD_RIGHT, 6)
        assertEquals("Overlay", rightTabs.last())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Overlay", focusedLabel())

        // Hold Left stops at Performance; fresh Left goes to Power rail item.
        val leftTabs = hold(KeyEvent.KEYCODE_DPAD_LEFT, 6)
        assertEquals("Performance", leftTabs.last())
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("Power", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Performance", focusedLabel())

        // Switch to Fan tab, enter Fan content, move across profile chips, Up returns to Fan tab!
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Fan", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        val fanFirst = focusedLabel()
        assertEquals("Thor's own", fanFirst)
        // Hold Left across Fan chips -> stops at Auto while held.
        val fanLeft = hold(KeyEvent.KEYCODE_DPAD_LEFT, 8)
        assertEquals("Auto", fanLeft.last())
        // Hold Up at top of Fan content: first push (repeat=0) exits to Fan tab, held repeats stay on Fan tab.
        assertEquals(listOf("Fan", "Fan"), hold(KeyEvent.KEYCODE_DPAD_UP, 2))
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("Fan", focusedLabel())
        // Down returns straight back to Auto in Fan content!
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("Auto", focusedLabel())

        // Switch to Overlay tab: walk into CheckChips FlowRow, verify Right stops at end of row.
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Overlay", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("In-game overlay", focusedLabel())
        val downToEnd = hold(KeyEvent.KEYCODE_DPAD_DOWN, 20)
        assertFalse("Overlay hold Down never reaches Close", CloseLabel in downToEnd)
        // Hold Up all the way back to top of Overlay content: stops at In-game overlay without jumping into tabs!
        val upToTop = hold(KeyEvent.KEYCODE_DPAD_UP, 20)
        assertEquals("In-game overlay", upToTop.last())
        // New push Up goes cleanly to Overlay tab!
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("Overlay", focusedLabel())
    }

    // ---- 5. Lights presets FlowRow + Brightness slider --------------------------------------------------------

    @Test fun lightsSliderKeepsLeftRightAndPresetsStayOnEachVisualRow() {
        mountShell(Dest.LIGHTS)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Manage lights", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_DOWN) // Sticks
        press(KeyEvent.KEYCODE_DPAD_DOWN) // Brightness slider
        assertEquals("Brightness", focusedLabel())

        // Brightness slider keeps both fresh and held Left/Right for its value (never escapes to rail).
        hold(KeyEvent.KEYCODE_DPAD_LEFT, 5)
        assertEquals("Brightness", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("Brightness", focusedLabel())
        hold(KeyEvent.KEYCODE_DPAD_RIGHT, 8)
        assertEquals("Brightness", focusedLabel())

        // Presets multi-row FlowRow: row 2 (Temperature) Right stops on Temperature (never jumps up-right to row 1!).
        rule.onNodeWithText("My colors").performScrollTo().requestFocus()
        rule.waitForIdle()
        val row1Right = hold(KeyEvent.KEYCODE_DPAD_RIGHT, 12)
        assertEquals("Battery", row1Right.last())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Battery", focusedLabel())

        rule.onNodeWithText("My colors").requestFocus()
        rule.waitForIdle()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("Temperature", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Row 2 Right must stay on Temperature", "Temperature", focusedLabel())
        // Fresh Left at row 2 col 0 goes to Lights rail item.
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("Lights", focusedLabel())
    }

    // ---- 6. Scrolling pages (System & Sleep) + disabled/hidden rows -------------------------------------------

    @Test fun scrollingSystemPageWalksAllTheWayAndStopsAtEnds() {
        mountShell(Dest.SYSTEM)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Follow system", focusedLabel())

        // Hidden rows: Advanced settings is off, so Diagnostics is absent.
        assertTrue(rule.onAllNodesWithText("Diagnostics").fetchSemanticsNodes().isEmpty())

        // Hold Down walks through the entire scrolling page and stops at Credits.
        val down = hold(KeyEvent.KEYCODE_DPAD_DOWN, 30)
        assertEquals("Credits", down.last())
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("Credits", focusedLabel())

        // Hold Up walks all the way back to the top row (App theme) and stops (never jumps to Close).
        val up = hold(KeyEvent.KEYCODE_DPAD_UP, 30)
        assertEquals("Follow system", up.last())
        assertFalse(CloseLabel in up)

        // LinksRow (Discord | Website | GitHub): Right stops at GitHub, hold Left stops at Discord, fresh Left -> System rail.
        rule.onNodeWithText("GitHub").performScrollTo().requestFocus()
        rule.waitForIdle()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("GitHub", focusedLabel())
        val linksLeft = hold(KeyEvent.KEYCODE_DPAD_LEFT, 5)
        assertEquals(listOf("Website", "Discord", "Discord", "Discord", "Discord"), linksLeft)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("System", focusedLabel())
    }

    @Test fun disabledControlsStayPredictableAndDisabledButtonsAreSkipped() {
        // 1. Disabled ToggleRow (Join both screens when target is Top screen) stays focusable and obeys walls.
        val panel = PanelSettings(ctx)
        panel.write { screenshotTargetMode = fi.voima.thor.panel.controls.ScreenshotTarget.TOP.value }
        try {
            mountShell(Dest.CAPTURE)
            rule.onNodeWithText("Join both screens").performScrollTo().requestFocus()
            rule.waitForIdle()
            assertEquals("Join both screens", focusedLabel())
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertEquals("Join both screens", focusedLabel())
            press(KeyEvent.KEYCODE_DPAD_LEFT)
            assertEquals("Capture", focusedLabel())
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertEquals("Join both screens", focusedLabel())
        } finally {
            panel.write { screenshotTargetMode = fi.voima.thor.panel.controls.ScreenshotTarget.ASK.value }
        }
    }

    @Test fun disabledPrimaryButtonIsSkippedInProfileEditor() {
        val core = VoimaPower.of(ctx)
        rule.setContent {
            VoimaTheme {
                WithFocusNavigation {
                    SavedProfilesPage(core, core.state.value, null)
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText("New profile").performClick()
        rule.waitForIdle()
        // Save is disabled because profile name is blank; Right from Cancel stays on Cancel.
        rule.onNodeWithText("Cancel").requestFocus()
        rule.waitForIdle()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Cancel", focusedLabel())
    }

    // ---- 7. Sub-pages (Appearance & empty Credits) + PanelEditorPage -----------------------------------------

    @Test fun subPageHeaderAndBodyAreasSeparateAndRestore() {
        val nav = AppNav(AppRoute(Dest.BOTTOM_SCREEN, AssistantTab.APPEARANCE.name))
        mountShell(Dest.BOTTOM_SCREEN, nav)
        // Enter from rail into Appearance.
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        // SubPageHeader (< Bottom screen) is at the top.
        assertEquals("Bottom screen", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("Bottom screen", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Bottom screen", focusedLabel())

        // Down enters Appearance content (Style cards).
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        val firstStyle = focusedLabel()
        assertTrue("Expected style card, got $firstStyle", firstStyle.contains("Style") || firstStyle.contains("60"))
        // Step down into Font cards, then hold Up -> stops at Style card, fresh Up -> back to < Bottom screen!
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        val upHeld = hold(KeyEvent.KEYCODE_DPAD_UP, 5)
        assertEquals(firstStyle, upHeld.last())
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("Bottom screen", focusedLabel())

        // Sub-page with zero focusable body controls (Credits): Down stays safely on < System, Left goes to rail.
        rule.runOnUiThread { nav.go(AppRoute(Dest.SYSTEM, fi.voima.thor.ui.screens.SystemPage.CREDITS.name)) }
        rule.waitForIdle()
        rule.onAllNodesWithText("System")[1].requestFocus() // pinned back pill
        rule.waitForIdle()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("System", focusedLabel())
    }

    @Test fun panelEditorSeparatesBarLayoutsAndChoicesPanes() {
        val panel = PanelSettings(ctx)
        rule.setContent {
            VoimaTheme {
                WithFocusNavigation {
                    PanelEditorPage(panel, panel.snapshot(), bothScreens = true, onClose = {})
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Undo").requestFocus()
        rule.waitForIdle()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Done", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Done", focusedLabel())

        // Down from top bar enters Choices pane; Left from Choices enters Layouts pane (on fresh push).
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        val inChoices = focusedLabel()
        assertNotEquals("Done", inChoices)
        // Hold Left to reach left edge of Choices, then fresh Left crosses into Layouts pane.
        hold(KeyEvent.KEYCODE_DPAD_LEFT, 5)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        val inLayouts = focusedLabel()
        assertNotEquals(inChoices, inLayouts)
        // Hold Right walks row 1 of Layouts and stops at col 2; fresh Right returns to Choices!
        hold(KeyEvent.KEYCODE_DPAD_RIGHT, 5)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(inChoices, focusedLabel())
    }

    // ---- 8. Dialogs: WhatsNew, Update, DraftPrompt, Shortcuts PickerCard, System Reset ------------------------

    @Test fun whatsNewDialogKeepsFocusBetweenListAndFooter() {
        var dismissed = 0
        val changes = listOf(
            Change(ChangeKind.NEW, "First item"),
            Change(ChangeKind.FIXES, "Second item"),
        )
        rule.setContent {
            VoimaTheme { WhatsNewCard(changes, dismiss = { dismissed++ }, navigate = {}) }
        }
        rule.waitForIdle()
        assertEquals("Got it", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Got it", focusedLabel())
        assertEquals(listOf("Full changelog", "Full changelog"), hold(KeyEvent.KEYCODE_DPAD_LEFT, 2))
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("Full changelog", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("First item", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("Second item", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("Full changelog", focusedLabel())
        press(KeyEvent.KEYCODE_BUTTON_B)
        assertEquals(1, dismissed)
    }

    @Test fun updateAndDraftAndResetDialogsConfineFocus() {
        val release = Release(
            Version.parse("1.5.3")!!,
            ReleaseApk("Voimathor-1.5.3.apk", 1024L, null, "https://example.invalid/app.apk"),
            notes = "Bug fixes",
        )
        rule.setContent {
            VoimaTheme { UpdateDialog(release, dismissLabel = "Later", focusInstall = false, onInstall = {}, onDismiss = {}) }
        }
        rule.waitForIdle()
        assertEquals("Later", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("Later", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Install", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Install", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("Install", focusedLabel())
    }

    @Test fun draftPromptConfinesButtons() {
        val gate = DraftGate()
        rule.setContent {
            VoimaTheme { GuardDraft(gate, "Arcade", dirty = true) { true } }
        }
        rule.runOnUiThread { gate.leave {} }
        rule.waitForIdle()
        assertEquals("Save", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Save", focusedLabel())
        val left = hold(KeyEvent.KEYCODE_DPAD_LEFT, 5)
        assertEquals("Keep editing", left.last())
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("Keep editing", focusedLabel())
    }

    @Test fun shortcutsPickerDialogStaysOnEachVisualRow() {
        val panel = PanelSettings(ctx)
        rule.setContent {
            VoimaTheme {
                val book = ShortcutBook(panel.snapshot(), emptyList(), homeNeedsTwo = true, writePanel = { _, _ -> }, writeShortcuts = {})
                PickerCard(book, Picking(setOf(CaptureShortcuts.KEY_AYN), ButtonPress.CLICK, fixed = true), onChange = {}, onClose = {})
            }
        }
        rule.waitForIdle()
        val start = focusedLabel()
        assertTrue("Starts on first option, got $start", start.contains("Open the panel"))
        // Left at first chip stays put (never escapes dialog or jumps to Done).
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(start, focusedLabel())
        // Hold Right stops at "Leave to other apps" (never jumps diagonally to Done or next group).
        val right = hold(KeyEvent.KEYCODE_DPAD_RIGHT, 5)
        assertEquals("Leave to other apps", right.last())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Leave to other apps", focusedLabel())
    }

    @Test fun systemResetDialogConfinesButtons() {
        rule.setContent {
            VoimaTheme { BackupAndResetSection(onResetAll = {}) }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Reset & start fresh").performClick()
        rule.waitForIdle()
        assertEquals("Cancel", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("Cancel", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Reset & start fresh", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Reset & start fresh", focusedLabel())
    }

    // ---- 9. Setup wizard areas --------------------------------------------------------------------------------

    @Test fun setupWizardLanguageAndFooterObeySectionEdges() {
        rule.setContent {
            VoimaTheme {
                SetupWizard(
                    VoimaCore.get(ctx),
                    readAccess = { Grant.entries.associateWith { true } },
                    start = {},
                    dualScreenOverride = false,
                    initialStep = Step.LANGUAGE,
                ) {}
            }
        }
        rule.waitForIdle()
        // Focus starts on picked language card (English in setup()).
        assertEquals("English", focusedLabel())
        // Hold Right stops at 简体中文; fresh Right stays on 简体中文 (never jumps to header/footer).
        val right = hold(KeyEvent.KEYCODE_DPAD_RIGHT, 5)
        assertEquals("简体中文", right.last())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("简体中文", focusedLabel())
        // Hold Left stops at Follow system; fresh Left stays on Follow system.
        val left = hold(KeyEvent.KEYCODE_DPAD_LEFT, 5)
        assertEquals("Follow system", left.last())
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("Follow system", focusedLabel())
        // Down goes straight to Continue (never Skip).
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        rule.onNodeWithText("Continue").assertIsFocused()
        // Footer Left reaches Skip and stops (no Back on step 1).
        hold(KeyEvent.KEYCODE_DPAD_LEFT, 4)
        rule.onNodeWithText("Skip").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        rule.onNodeWithText("Skip").assertIsFocused()
        // Up from footer restores Follow system in the step!
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("Follow system", focusedLabel())
    }

    // ---- 10. Simplified Chinese (zh-rCN) + 2-column Language dropdown -----------------------------------------

    @Test fun simplifiedChinesePagesAndTwoColumnLanguageDropdownObeyRules() {
        AppLanguage.pick(ctx, AppLanguage.CHINESE)
        val nav = AppNav(AppRoute(Dest.SYSTEM))
        mountShell(Dest.SYSTEM, nav)

        // Enter System in Chinese -> lands on App theme's selected chip ("跟随系统").
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        val themeFirst = focusedLabel()
        assertEquals("跟随系统", themeFirst)
        val themeRight = hold(KeyEvent.KEYCODE_DPAD_RIGHT, 5)
        assertEquals("深色", themeRight.last())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("深色", focusedLabel())
        val themeLeft = hold(KeyEvent.KEYCODE_DPAD_LEFT, 5)
        assertEquals("跟随系统", themeLeft.last())
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("系统", focusedLabel())

        // Return to System -> Down to Language -> open 2-column list -> Left/Right stay inside each row!
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("语言", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("跟随系统", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("English", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("English", focusedLabel())
        val row1Left = hold(KeyEvent.KEYCODE_DPAD_LEFT, 4)
        assertEquals("跟随系统", row1Left.last())
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("简体中文", focusedLabel())
        // Row 2 has only 1 item (简体中文): Right must stay on 简体中文 (never jump up-right to English!).
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("简体中文", focusedLabel())

        // Switch to Power in Chinese and verify tabs + Up return.
        rule.runOnUiThread { nav.select(Dest.POWER) }
        rule.waitForIdle()
        rule.onAllNodesWithText("电源").onFirst().requestFocus()
        rule.waitForIdle()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("性能", focusedLabel())
        val tabsRight = hold(KeyEvent.KEYCODE_DPAD_RIGHT, 6)
        assertEquals("悬浮窗", tabsRight.last())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("悬浮窗", focusedLabel())
    }

    // ---- 11. Compact width (468 dp bottom screen) wrapped ChoiceChips -----------------------------------------

    @Config(sdk = [33], qualifiers = "w468dp-h420dp-land-369dpi")
    @Test fun compactWidthWrappedChoiceChipsStayOnEachRow() {
        mountShell(Dest.HOME)
        press(KeyEvent.KEYCODE_DPAD_RIGHT) // Device health
        press(KeyEvent.KEYCODE_DPAD_DOWN) // Auto
        assertEquals("Auto", focusedLabel())
        // Hold Right stops at right end of row 1 (never jumps to Close or rail).
        val right = hold(KeyEvent.KEYCODE_DPAD_RIGHT, 6)
        assertFalse(CloseLabel in right)
        val endOfRow1 = right.last()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(endOfRow1, focusedLabel())
        // Hold Left stops at Auto (never jumps to rail while held); fresh Left goes to Home rail icon.
        val left = hold(KeyEvent.KEYCODE_DPAD_LEFT, 6)
        assertEquals("Auto", left.last())
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("Home", focusedLabel())
    }

    // ---- 12. Equalizer and hex colour field -------------------------------------------------------------------

    @Test fun equalizerChipsAndSlidersStopAtEnds() {
        rule.setContent {
            VoimaTheme {
                WithFocusNavigation {
                    EqualizerTag(
                        picked = EqualizerPreset.CUSTOM,
                        custom = FLAT,
                        state = EqualizerState.ON,
                        onPick = {},
                        onCustom = {},
                        onRetry = {},
                    )
                }
            }
        }
        rule.waitForIdle()
        rule.onAllNodesWithText("Off").onFirst().requestFocus()
        rule.waitForIdle()
        assertEquals("Off", focusedLabel())
        val right = hold(KeyEvent.KEYCODE_DPAD_RIGHT, 8)
        assertEquals("Custom", right.last())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Custom", focusedLabel())

        // Down moves to the 10-band slider strip; Left/Right stay inside the 10 bands.
        fun focusedBand(): String =
            focusedNode()?.config?.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull().orEmpty()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue("Expected band slider, got ${focusedBand()}", focusedBand().endsWith("Hz"))
        hold(KeyEvent.KEYCODE_DPAD_RIGHT, 12)
        assertEquals("16k Hz", focusedBand())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("16k Hz", focusedBand())
        hold(KeyEvent.KEYCODE_DPAD_LEFT, 12)
        assertEquals("32 Hz", focusedBand())
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("32 Hz", focusedBand())
    }

    @Test fun colourPickerHexStripStopsAtEnds() {
        rule.setContent {
            VoimaTheme {
                WithFocusNavigation {
                    ColourPicker(
                        colour = Rgb.parse("#FF5A00")!!,
                        quick = emptyList(),
                        onPick = {},
                        onClose = {},
                    )
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Hex color").requestFocus()
        rule.waitForIdle()
        assertEquals("#FF5A00", focusedLabel())
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("#FF5A00", focusedLabel())
        val right = hold(KeyEvent.KEYCODE_DPAD_RIGHT, 5)
        assertEquals("Keep", right.last())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Keep", focusedLabel())
    }
}
