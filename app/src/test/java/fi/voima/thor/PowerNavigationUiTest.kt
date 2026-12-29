package fi.voima.thor

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.power.device.FakeThor
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.ui.power.SavedProfilesPage
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.Priority
import fi.voima.thor.ui.AppNav
import fi.voima.thor.ui.AppRoute
import fi.voima.thor.ui.AppShell
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.DraftGate
import fi.voima.thor.ui.GuardDraft
import fi.voima.thor.ui.LocalNav
import fi.voima.thor.ui.power.GameEditor
import fi.voima.thor.ui.power.InstalledApp
import fi.voima.thor.ui.power.OverlayPage
import fi.voima.thor.ui.theme.VoimaTheme
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Power's ways in and out: profiles browsed without applying, inherited values, unsaved drafts and the overlay preview. */
@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h1400dp-land-xxhdpi")
class PowerNavigationUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val core get() = VoimaPower.of(ctx)
    private val settings get() = core.state.value.settings
    private val game = InstalledApp("com.example.game", "Example Game")
    private val limitLine = "Not while charging. Some games can still use more."

    @After fun tearDown() {
        core.deleteAllSetups()
        core.removeGame(game.packageName)
        core.setMode(PowerMode.AUTO)
        core.selectSetup(null)
        core.setQuickMenu(false)
    }

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun click(text: String) {
        val node = rule.onAllNodesWithText(text).onFirst()
        // Rows in the page scroll into view first; the prompt's buttons sit in a dialog with nothing to scroll.
        runCatching { node.performScrollTo() }
        node.performClick()
        rule.waitForIdle()
    }

    /** Opening a profile shows it and changes nothing; only Use applies it. Back returns to Performance. */
    @Test fun profilesAreBrowsedWithoutApplying() {
        val quiet = core.createSetup("Quiet", Limits())
        // Saved profiles are a tuning tool, shown with Advanced settings on.
        fi.voima.thor.core.settings.VoimaSettings.get(androidx.test.core.app.ApplicationProvider.getApplicationContext())
            .update { it.copy(advancedSettings = true) }
        rule.setContent { VoimaTheme { AppShell(VoimaCore.get(LocalContext.current), start = Dest.POWER) {} } }
        rule.waitForIdle()
        rule.onNodeWithText("1 saved").assertExists()
        click("Saved profiles")
        click("Quiet")
        rule.onNodeWithText("Edit Quiet").assertExists()
        assertEquals(PowerMode.AUTO, settings.mode)
        assertNull(settings.selectedSetup)
        back()
        rule.onNodeWithText("Edit Quiet").assertDoesNotExist()
        click("Use")
        rule.waitUntil(3000) { settings.mode == PowerMode.CUSTOM }
        assertEquals(quiet.id, settings.selectedSetup)
        rule.onNodeWithText("In use").assertExists()
        back()
        rule.onNodeWithText("Quiet in use").assertExists()
    }

    /** Off is the top of the slider: one step left is the highest limit, and going right from there is Off again. */
    @Config(sdk = [33], qualifiers = "w832dp-h420dp-land-369dpi")
    @Test fun thePowerLimitStepsDownFromOff() {
        fi.voima.thor.core.settings.VoimaSettings.get(ctx).update { it.copy(advancedSettings = true) }
        rule.setContent { VoimaTheme { AppShell(VoimaCore.get(LocalContext.current), start = Dest.POWER) {} } }
        fun row() = rule.onNode(hasText("Power limit") and hasClickAction())
        row().performScrollTo().requestFocus()
        rule.onNodeWithText(limitLine).assertDoesNotExist()
        row().performKeyInput { pressKey(Key.DirectionLeft) }
        rule.onNodeWithText("15 W").assertExists()
        rule.onNodeWithText(limitLine).assertExists()
        rule.waitUntil(3000) { settings.wattLimit == 15 }
        row().performKeyInput { pressKey(Key.DirectionRight) }
        rule.waitUntil(3000) { settings.wattLimit == 0 }
        rule.onNodeWithText(limitLine).assertDoesNotExist()
    }

    /** A game's limit says when it doesn't hold, as the global one does. */
    @Test fun aGamesPowerLimitSaysWhenItDoesNotHold() {
        rule.setContent {
            VoimaTheme {
                val st by core.state.collectAsStateWithLifecycle()
                Column(Modifier.verticalScroll(rememberScrollState())) { GameEditor(core, st, game, GameSettings(game.packageName, wattLimit = 6)) {} }
            }
        }
        rule.onNodeWithText(limitLine).assertExists()
        click("Power limit")
        // Power limit's expanded Off comes before Gyro aiming's inline Off chip below it.
        rule.onAllNodesWithText("Off").onFirst().performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText(limitLine).assertDoesNotExist()
    }

    /** Every inherited choice names the global value it follows now. */
    @Test fun inheritedChoicesNameTheGlobalValue() {
        rule.setContent {
            VoimaTheme {
                val st by core.state.collectAsStateWithLifecycle()
                Column(Modifier.verticalScroll(rememberScrollState())) { GameEditor(core, st, game, null) {} }
            }
        }
        rule.onNodeWithText("Use global (Auto)").assertExists()
        rule.onNodeWithText("Use global (${if (settings.overlay) "Show" else "Hide"})").assertExists()
        assertTrue(rule.onAllNodesWithText("Use global (", substring = true).fetchSemanticsNodes().size >= 3)
    }

    /** Shows the editor with a global mode that hides the target, the parking and the priority. */
    private fun editInMax(existing: GameSettings?) {
        core.setMode(PowerMode.MAX)
        rule.waitUntil(3000) { settings.mode == PowerMode.MAX }
        rule.setContent {
            VoimaTheme {
                val st by core.state.collectAsStateWithLifecycle()
                Column(Modifier.verticalScroll(rememberScrollState())) { GameEditor(core, st, game, existing) {} }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Target fps").assertDoesNotExist()
    }

    @Test fun aGameIsAddedWhileTheGlobalModeIsNotAuto() {
        editInMax(null)
        click("Save")
        rule.waitUntil(3000) { game.packageName in settings.games }
    }

    /** The global mode can go back to Auto at any time, and the game then needs what it had. */
    @Test fun savingAGameKeepsWhatTheGlobalModeHides() {
        val before = GameSettings(game.packageName, fan = FanMode.QUIET, share = FrameShare.HALF, park = false, priority = Priority.SMOOTH, wattLimit = 8)
        core.saveGame(before)
        rule.waitUntil(3000) { settings.games[game.packageName] == before }
        editInMax(before)
        click("Show")
        click("Save")
        rule.waitUntil(3000) { settings.games[game.packageName]?.overlay == true }
        assertEquals(before.copy(overlay = true), settings.games[game.packageName])
    }

    @Test fun aGameGetsItsOwnButtons() {
        rule.setContent {
            VoimaTheme {
                val st by core.state.collectAsStateWithLifecycle()
                Column(Modifier.verticalScroll(rememberScrollState())) { GameEditor(core, st, game, null) {} }
            }
        }
        rule.onNodeWithText("Buttons work like").assertExists()
        rule.onNodeWithText("Use global (Nintendo)").assertExists()
        click("Buttons work like")
        click("Xbox")
        click("Save")
        rule.waitUntil(3000) { settings.games[game.packageName]?.buttons == ControllerStyle.XBOX }
    }

    /** A game with a mode of its own that has no target doesn't get one. */
    @Test fun aGameWithItsOwnModeStoresNoTarget() {
        val max = GameSettings(game.packageName, mode = GameMode.Of(PowerMode.MAX))
        core.saveGame(max)
        rule.waitUntil(3000) { settings.games[game.packageName] == max }
        editInMax(max)
        click("Show")
        click("Save")
        rule.waitUntil(3000) { settings.games[game.packageName]?.overlay == true }
        assertEquals(max.copy(overlay = true), settings.games[game.packageName])
    }

    private fun store(entry: GameSettings) {
        core.saveGame(entry)
        rule.waitUntil(3000) { settings.games[game.packageName] == entry }
        rule.waitForIdle()
    }

    /** The editor on what is stored now, as in the Games tab: the quick menu can write the same entry while it is open. */
    private fun editStored(entry: GameSettings) {
        store(entry)
        rule.setContent {
            VoimaTheme {
                val st by core.state.collectAsStateWithLifecycle()
                Column(Modifier.verticalScroll(rememberScrollState())) { GameEditor(core, st, game, st.settings.games[game.packageName]) {} }
            }
        }
        rule.waitForIdle()
    }

    @Test fun savingAGameKeepsWhatTheQuickMenuChangedMeanwhile() {
        editStored(GameSettings(game.packageName, mode = GameMode.Of(PowerMode.AUTO), wattLimit = 8, buttons = ControllerStyle.XBOX))
        val picked = GameSettings(game.packageName, mode = GameMode.Of(PowerMode.MAX), overlay = false, buttons = ControllerStyle.XBOX)
        store(picked)
        click("Fan")
        click("Quiet")
        click("Save")
        rule.waitUntil(3000) { settings.games[game.packageName]?.fan == FanMode.QUIET }
        assertEquals(picked.copy(fan = FanMode.QUIET), settings.games[game.packageName])
    }

    @Test fun aRowChangedInTheEditorWinsOverTheQuickMenu() {
        val auto = GameSettings(game.packageName, mode = GameMode.Of(PowerMode.AUTO), share = FrameShare.HALF, wattLimit = 8, buttons = ControllerStyle.XBOX)
        editStored(auto)
        click("Fan")
        click("Quiet")
        store(auto.copy(fan = FanMode.PERFORMANCE, overlay = false, wattLimit = 10))
        click("Save")
        rule.waitUntil(3000) { settings.games[game.packageName]?.fan == FanMode.QUIET }
        assertEquals(auto.copy(fan = FanMode.QUIET, overlay = false, wattLimit = 10), settings.games[game.packageName])
    }

    /** A game opened from far down the list shows Cancel and Save, and afterwards the list is where it was. */
    @Test
    @Config(qualifiers = "w832dp-h420dp-land-xxhdpi")
    fun aGameOpensAtItsTopAndTheListKeepsItsPlace() {
        fi.voima.thor.core.settings.VoimaSettings.get(ctx).update { it.copy(advancedSettings = true) }
        org.robolectric.Shadows.shadowOf(ctx.packageManager).apply {
            (10..69).forEach {
                val name = android.content.ComponentName("com.example.app$it", "com.example.app$it")
                addActivityIfNotPresent(name)
                addIntentFilterForActivity(name, android.content.IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
            }
        }
        val nav = AppNav(AppRoute(Dest.POWER, "GAMES"))
        rule.setContent { VoimaTheme { AppShell(VoimaCore.get(LocalContext.current), nav = nav) {} } }
        fun row(n: Int) = rule.onNode(hasText("app$n", substring = true) and hasClickAction())
        rule.waitUntil(5_000) { rule.onAllNodes(hasText("app69", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        row(66).performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Cancel").assertIsDisplayed()
        rule.onNodeWithText("Save").assertIsDisplayed()

        rule.onAllNodesWithText("Overlay").onLast().performScrollTo()
        click("Cancel")
        row(66).assertIsDisplayed()

        // Again from its top, and Save, which takes the game out of this part of the list, keeps the place too.
        row(66).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Save").assertIsDisplayed().performClick()
        rule.waitUntil(3000) { "com.example.app66" in settings.games }
        rule.waitForIdle()
        row(65).assertIsDisplayed()
        core.removeGame("com.example.app66")
        core.setPerGame(false)
    }

    /** A profile needs a name: Save in the question goes back to the form, where the name is missing. */
    @Test fun saveInTheQuestionGoesBackToAProfileWithoutAName() {
        val tables = Tables.read(FakeThor.fs())
        rule.setContent {
            VoimaTheme {
                val st by core.state.collectAsStateWithLifecycle()
                Column(Modifier.verticalScroll(rememberScrollState())) { SavedProfilesPage(core, st, tables) }
            }
        }
        click("New profile")
        fun gpu() = rule.onNode(hasText("GPU") and hasClickAction())
        gpu().performScrollTo().requestFocus()
        gpu().performKeyInput { pressKey(Key.DirectionLeft) }
        rule.waitForIdle()
        back()
        rule.onNodeWithText("Save changes to this profile?").assertExists()
        rule.onAllNodesWithText("Save").onLast().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Save changes to this profile?").assertDoesNotExist()
        rule.onNodeWithText("New profile").assertExists()
        assertTrue(settings.setups.isEmpty())
    }

    /** With larger text the three answers no longer fit beside each other; the last one goes to a line of its own. */
    @Test fun theDraftQuestionsButtonsStayOneLineHighWithLargerText() {
        val gate = DraftGate()
        rule.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, 1.3f)) {
                VoimaTheme { GuardDraft(gate, game.label, dirty = true) { true } }
            }
        }
        rule.runOnUiThread { gate.leave {} }
        rule.waitForIdle()
        fun height(text: String) = rule.onNodeWithText(text).fetchSemanticsNode().size.height
        assertEquals(height("Discard"), height("Keep editing"))
    }

    /** With unsaved changes, the rail and Back ask first: Keep editing stays, Save writes, Discard leaves. */
    @Test fun unsavedGameAsksBeforeLeaving() {
        val nav = AppNav(AppRoute(Dest.POWER, "GAMES"))
        var closed = 0
        rule.setContent {
            VoimaTheme {
                CompositionLocalProvider(LocalNav provides nav) {
                    val st by core.state.collectAsStateWithLifecycle()
                    Column(Modifier.verticalScroll(rememberScrollState())) { GameEditor(core, st, game, null) { closed++ } }
                }
            }
        }
        // Clean: Back leaves at once.
        back()
        assertEquals(1, closed)

        click("Show")
        rule.runOnUiThread { nav.select(Dest.HOME) }
        rule.waitForIdle()
        rule.onNodeWithText("Save changes to Example Game?").assertExists()
        assertEquals(Dest.POWER, nav.route.dest)
        click("Keep editing")
        rule.onNodeWithText("Save changes to Example Game?").assertDoesNotExist()

        back()
        rule.onNodeWithText("Save changes to Example Game?").assertExists()
        click("Discard")
        assertEquals(2, closed)
        assertFalse(game.packageName in settings.games)

        // A fresh change after Discard is a new draft.
        click("Use global (Hide)")
        click("Show")
        rule.runOnUiThread { nav.select(Dest.HOME) }
        rule.waitForIdle()
        rule.onNodeWithText("Save changes to Example Game?").assertExists()
        // The prompt's Save, in its own window after the editor's.
        rule.onAllNodesWithText("Save").onLast().performClick()
        rule.waitForIdle()
        assertEquals(Dest.HOME, nav.route.dest)
        rule.waitUntil(3000) { settings.games[game.packageName]?.overlay == true }
    }

    /** Android rebuilds the window for a new text size or language. */
    @Test fun anUnsavedGameSurvivesARebuiltWindow() {
        val window = StateRestorationTester(rule)
        window.setContent {
            VoimaTheme {
                val st by core.state.collectAsStateWithLifecycle()
                Column(Modifier.verticalScroll(rememberScrollState())) { GameEditor(core, st, game, null) {} }
            }
        }
        click("Show")
        window.emulateSavedInstanceStateRestore()
        back()
        rule.onNodeWithText("Save changes to Example Game?").assertExists()
        rule.onAllNodesWithText("Save").onLast().performClick()
        rule.waitUntil(3000) { settings.games[game.packageName]?.overlay == true }
        core.removeGame(game.packageName)
    }

    @Test fun unsavedProfileLimitsSurviveARebuiltWindow() {
        val quiet = core.createSetup("Quiet", Limits(gpuKhz = 348_000))
        val tables = Tables.read(FakeThor.fs())
        val window = StateRestorationTester(rule)
        window.setContent {
            VoimaTheme {
                val st by core.state.collectAsStateWithLifecycle()
                Column(Modifier.verticalScroll(rememberScrollState())) { SavedProfilesPage(core, st, tables) }
            }
        }
        click("Quiet")
        fun gpu() = rule.onNode(hasText("GPU") and hasClickAction())
        gpu().performScrollTo().requestFocus()
        gpu().performKeyInput { pressKey(Key.DirectionRight) }
        rule.waitForIdle()
        rule.onNodeWithText("348 MHz").assertDoesNotExist()
        window.emulateSavedInstanceStateRestore()
        rule.waitForIdle()
        rule.onNodeWithText("348 MHz").assertDoesNotExist()
        rule.onAllNodesWithText("Save").onFirst().performClick()
        rule.waitUntil(3000) { settings.setups.first { it.id == quiet.id }.gpuKhz != 348_000 }
        core.deleteSetup(quiet.id)
    }

    /** The overlay shows over Voimathor only during Position preview, which Done or leaving the page ends. */
    @Test fun positionPreviewIsExplicitAndCleansUp() {
        val overlays = VoimaPower.overlays(ctx)
        var shown by mutableStateOf(true)
        rule.setContent {
            VoimaTheme {
                val st by core.state.collectAsStateWithLifecycle()
                if (shown) Column(Modifier.verticalScroll(rememberScrollState())) { OverlayPage(core, st) }
            }
        }
        assertFalse(overlays.previewing.value)
        click("Move")
        assertTrue(overlays.previewing.value)
        click("Done")
        assertFalse(overlays.previewing.value)
        click("Move")
        assertTrue(overlays.previewing.value)
        shown = false
        rule.waitForIdle()
        assertFalse(overlays.previewing.value)
    }
}
