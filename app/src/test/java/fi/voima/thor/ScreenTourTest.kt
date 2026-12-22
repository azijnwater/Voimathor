package fi.voima.thor

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import fi.voima.thor.ui.screens.WhatsNewCard
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.update.Changelog
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.semantics.SemanticsActions
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.ui.AppShell
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.setup.SetupWizard
import fi.voima.thor.ui.theme.VoimaTheme
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Walks every tab and sub-page by tapping, and saves each as a PNG, for reviewing the whole UI without the device.
 * Skipped unless VOIMA_SHOTS names an output directory. [ScreenTourTest] renders at the Thor's real top-screen size;
 * [ScreenTourTallTest] renders the same pages 1400 dp tall to show what sits below the fold.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-369dpi")
open class ScreenTourTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    protected open val suffix = ""

    // Lights on fakes, as on a Thor: off one, the page is a single "not supported" line.
    @org.junit.Before fun lightsOnFakes() {
        ShotTheme.apply()
        fi.voima.thor.lights.LightsUiFakes.install(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        fi.voima.thor.dual.ControllerShortcuts.installForTest(androidx.test.core.app.ApplicationProvider.getApplicationContext())
    }

    /** Pages as they look with System > Advanced settings on. */
    private fun advancedOn() =
        fi.voima.thor.core.settings.VoimaSettings.get(androidx.test.core.app.ApplicationProvider.getApplicationContext())
            .update { it.copy(advancedSettings = true) }

    @org.junit.After fun lightsBack() {
        fi.voima.thor.lights.LightsUiFakes.uninstall()
        fi.voima.thor.replay.ReplaySettings.get(androidx.test.core.app.ApplicationProvider.getApplicationContext()).reset()
    }

    private fun seedShortcuts() {
        fi.voima.thor.replay.ReplaySettings.get(androidx.test.core.app.ApplicationProvider.getApplicationContext()).update {
            it.copy(
                shortcuts = listOf(
                    fi.voima.thor.replay.ControllerShortcut(1, fi.voima.thor.replay.ShortcutAction.SAVE_CLIP, setOf(314, 315)),
                    fi.voima.thor.replay.ControllerShortcut(2, fi.voima.thor.replay.ShortcutAction.SCREENSHOT, setOf(310, 318), 1_000),
                ),
            )
        }
    }

    private fun out(): File {
        val dir = System.getenv("VOIMA_SHOTS")
        assumeTrue(dir != null)
        return File(dir!!, "tour").also { it.mkdirs() }
    }

    private fun settle() { rule.mainClock.advanceTimeBy(1500); rule.waitForIdle(); rule.mainClock.advanceTimeBy(500) }

    private fun onScreen(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun tap(text: String) {
        // A semantics click works below the fold too; a scroll would animate and never finish on the paused clock.
        rule.onAllNodesWithText(shown(text, ::onScreen)).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        settle()
    }

    private fun snap(name: String, dir: File) {
        val root = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File(dir, "$name$suffix.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun shell(dest: Dest) {
        rule.mainClock.autoAdvance = false
        rule.setContent { VoimaTheme { AppShell(VoimaCore.get(LocalContext.current), start = dest) {} } }
        settle()
    }

    /** Opens [dest], then for each (name, taps) goes back to the page root by re-tapping the rail and follows taps. */
    private fun tour(dest: Dest, vararg pages: Pair<String, List<String>>) {
        val dir = out()
        shell(dest)
        snap(dest.name.lowercase(), dir)
        for ((name, taps) in pages) {
            taps.forEach { tap(it) }
            snap("${dest.name.lowercase()}_$name", dir)
        }
    }

    @Test fun home() = tour(Dest.HOME)

    @Test fun power() {
        val dir = out()
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val pm = shadowOf(rule.activity.packageManager)
        val games = listOf("Arcade", "Cloud Racing", "Pocket Rally").mapIndexed { index, label ->
            val info = ActivityInfo().apply {
                packageName = "example.game$index"
                name = "$packageName.Main"
                nonLocalizedLabel = label
                applicationInfo = ApplicationInfo().also { it.packageName = packageName }
            }
            ResolveInfo().apply { activityInfo = info }
        }
        pm.setResolveInfosForIntent(launcher, games)
        shell(Dest.POWER)
        snap("power", dir)
        tap("Fan")
        snap("power_fan", dir)
        tap("Games")
        // The package query runs off the UI thread, independently of the paused frame clock.
        rule.waitUntil(5_000) {
            rule.mainClock.advanceTimeByFrame()
            rule.onAllNodesWithText(shown("Pocket Rally")).fetchSemanticsNodes().isNotEmpty()
        }
        settle()
        snap("power_games", dir)
        tap("Overlay")
        snap("power_overlay", dir)
    }

    @Test fun powerAdvanced() {
        advancedOn()
        val dir = out()
        shell(Dest.POWER)
        snap("power_advanced", dir)
        tap("Fan")
        snap("power_fan_advanced", dir)
    }

    @Test fun sleep() = tour(Dest.SLEEP)
    @Test fun sleepBattery() = tour(Dest.SLEEP, "battery" to listOf("Battery drain"))
    @Test fun sleepActivity() = tour(Dest.SLEEP, "activity" to listOf("Activity"))

    @Test fun lights() = tour(Dest.LIGHTS)
    @Test fun lightsPresets() = tour(Dest.LIGHTS, "presets" to listOf("All presets"))
    @Test fun lightsPicker() = tour(Dest.LIGHTS, "picker" to listOf("Left"))

    @Test fun bottom() = tour(Dest.BOTTOM_SCREEN)
    @Test fun bottomAdvanced() {
        advancedOn()
        val dir = out()
        shell(Dest.BOTTOM_SCREEN)
        snap("bottom_screen_advanced", dir)
    }
    @Test fun bottomLook() = tour(Dest.BOTTOM_SCREEN, "look" to listOf("Appearance"))
    @Test fun panelFonts() {
        val dir = out()
        shell(Dest.BOTTOM_SCREEN)
        tap("Appearance")
        rule.mainClock.autoAdvance = true
        rule.onAllNodesWithText(shown("Atkinson Hyperlegible")).onFirst().performScrollTo()
        settle()
        snap("panel_fonts", dir)
    }
    @Test fun wallpaper() {
        val dir = out()
        shell(Dest.BOTTOM_SCREEN)
        tap("Appearance")
        rule.mainClock.autoAdvance = true
        rule.onAllNodesWithText(shown("Transparency and blur")).onFirst().performScrollTo()
        settle()
        snap("wallpaper", dir)
    }
    /** Custom theme picked: a row for each colour, each opening the colour picker. */
    @Test fun customTheme() {
        val runtime = fi.voima.thor.panel.service.PanelRuntime.get(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        runtime.themeId = fi.voima.thor.panel.theme.PanelThemeId.CUSTOM
        try {
            val dir = out()
            shell(Dest.BOTTOM_SCREEN)
            tap("Appearance")
            rule.mainClock.autoAdvance = true
            rule.onAllNodesWithText(shown("Accent")).onFirst().performScrollTo()
            settle()
            snap("custom_theme", dir)
            rule.onAllNodesWithText(shown("Background")).onFirst().performClick()
            settle()
            snap("custom_picker", dir)
            rule.onNodeWithContentDescription(shown("Colour field")).performTouchInput { click(androidx.compose.ui.geometry.Offset(width * 0.9f, height * 0.4f)) }
            settle()
            snap("custom_picked", dir)
            val picked = runtime.customThemeColors.background
            org.junit.Assert.assertNotEquals(fi.voima.thor.panel.theme.CustomThemeColors.DEFAULT.background, picked)
            rule.onAllNodesWithText(shown("Cancel", ::onScreen)).onFirst().performClick()
            settle()
            org.junit.Assert.assertEquals(fi.voima.thor.panel.theme.CustomThemeColors.DEFAULT, runtime.customThemeColors)
        } finally {
            runtime.themeId = fi.voima.thor.panel.theme.PanelThemeId.DEFAULT
            runtime.customThemeColors = fi.voima.thor.panel.theme.CustomThemeColors.DEFAULT
        }
    }
    @Test fun mediaSettings() {
        val dir = out()
        shell(Dest.BOTTOM_SCREEN)
        tap("Show playback controls")
        val intent = org.robolectric.Shadows.shadowOf(rule.activity).nextStartedActivity
        org.junit.Assert.assertTrue(intent.action in setOf(
            android.provider.Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS,
            android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS,
        ))
        rule.mainClock.autoAdvance = true
        rule.onAllNodesWithText(shown("Notification access")).onFirst().performScrollTo()
        org.junit.Assert.assertTrue(rule.onAllNodesWithText(shown("D-pad control")).fetchSemanticsNodes().isEmpty())
        settle()
        snap("media_settings", dir)
    }
    @Test fun bottomToggles() = tour(Dest.BOTTOM_SCREEN, "edit_panel" to listOf("Edit panel"))

    @Test fun capture() = tour(Dest.CAPTURE)

    @Test fun gamesOnly() {
        fi.voima.thor.replay.ReplaySettings.get(androidx.test.core.app.ApplicationProvider.getApplicationContext()).update {
            it.copy(mode = fi.voima.thor.replay.ReplayMode.GAMES_ONLY)
        }
        val dir = out()
        shell(Dest.CAPTURE)
        rule.mainClock.autoAdvance = true
        rule.onAllNodesWithText(shown("Open Your games")).onFirst().performScrollTo()
        settle()
        snap("games_only", dir)
    }
    @Test fun captureShortcuts() {
        seedShortcuts()
        val dir = out()
        shell(Dest.CAPTURE)
        rule.mainClock.autoAdvance = true
        rule.onAllNodesWithText(shown("Vibrate")).onFirst().performScrollTo()
        settle()
        snap("capture_shortcuts", dir)
    }

    /** The shortcut editor: editing (with a quick-menu warning), and recording with Select + Start held. */
    @Test fun shortcutEditor() {
        val dir = out()
        val list = listOf(fi.voima.thor.replay.ControllerShortcut(1, fi.voima.thor.replay.ShortcutAction.SAVE_CLIP, setOf(314, 315)))
        val editing = fi.voima.thor.replay.ShortcutDraft(list[0], recording = false)
        val recording = fi.voima.thor.replay.ShortcutDraft(fi.voima.thor.replay.newShortcut(list), recording = false).apply { startRecording() }
        val pressed = kotlinx.coroutines.flow.MutableStateFlow(listOf(310, 318))
        var draft by androidx.compose.runtime.mutableStateOf(editing)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            VoimaTheme {
                Box(Modifier.fillMaxSize().background(if (Voima.Dark) Voima.Surface else Voima.Muted), contentAlignment = Alignment.Center) {
                    fi.voima.thor.replay.ShortcutEditorCard(
                        draft, isNew = draft === recording, list = list, quickMenu = listOf(314, 315),
                        status = fi.voima.thor.dual.ShortcutsStatus.Ready, pressed = pressed, onSave = {}, onDelete = {}, onDismiss = {},
                    )
                }
            }
        }
        settle()
        snap("shortcut_editor", dir)
        draft = recording
        settle()
        snap("shortcut_recording", dir)
    }
    @Test fun system() = tour(Dest.SYSTEM)
    @Test fun systemAccess() = tour(Dest.SYSTEM, "access" to listOf("Permissions and setup"))
    @Test fun systemHealth() = tour(Dest.SYSTEM, "health" to listOf("Device health"))
    @Test fun systemDiagnostics() {
        advancedOn()
        val dir = out()
        shell(Dest.SYSTEM)
        snap("system_advanced", dir)
        tap("Diagnostics")
        snap("system_diagnostics", dir)
    }
    @Test fun changelog() = tour(Dest.SYSTEM, "changelog" to listOf("Changelog"))

    @Test fun whatsNew() {
        val dir = out()
        val entries = Changelog.highlights(Changelog.read(rule.activity), 1_000_000, 1_000_002)
        rule.setContent {
            VoimaTheme {
                Box(Modifier.fillMaxSize().background(if (Voima.Dark) Voima.Surface else Voima.Muted), contentAlignment = Alignment.Center) {
                    WhatsNewCard(entries, {}) {}
                }
            }
        }
        settle()
        snap("whats_new", dir)
    }

    @Test fun systemCredits() = tour(Dest.SYSTEM, "credits" to listOf("Credits"))

    @Test fun wizard() {
        val dir = out()
        rule.mainClock.autoAdvance = false
        rule.setContent {
            VoimaTheme {
                SetupWizard(VoimaCore.get(LocalContext.current), { fi.voima.thor.core.priv.Grant.entries.associateWith { true } }, {}) {}
            }
        }
        settle()
        listOf(
            "language",
            "welcome",
            "access",
            "meet_panel",
            "pick_look",
            "customize_tiles",
            "both_screens",
            "cooling",
            "lights",
            "replay",
            "sleep",
            "finish",
        ).forEachIndexed { i, name ->
            snap("wizard_${i + 1}_$name", dir)
            // On the panel, the keyboard also makes the last step's sheet as long as it gets.
            if (name == "both_screens") {
                rule.onAllNodesWithText(shown("Keyboard tile", ::onScreen)).onFirst().performSemanticsAction(SemanticsActions.OnClick)
                settle()
            }
            // A semantics click on the footer's A button, as the tour does elsewhere.
            rule.onAllNodesWithText(
                listOf("Let's go", "Continue", "Turn on instant replay", "Turn on sleep", "Start using Voimathor").map { shown(it, ::onScreen) }.first(::onScreen),
            ).onFirst().performSemanticsAction(SemanticsActions.OnClick)
            settle()
        }
    }

    /** The Lights step on a fresh setup (lights not started, Manage lights off), then after picking Ember. */
    @Test fun wizardLights() {
        val dir = out()
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        fi.voima.thor.lights.LightsUiFakes.install(ctx, started = false, manage = false, setupDone = false)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            VoimaTheme {
                androidx.compose.foundation.layout.Box(
                    androidx.compose.ui.Modifier.fillMaxSize().background(fi.voima.thor.ui.theme.Voima.Surface),
                ) { fi.voima.thor.ui.setup.LightsStep(fi.voima.thor.ui.setup.StepUndo()) }
            }
        }
        settle()
        snap("wizard_lights", dir)
        tap("Ember")
        snap("wizard_lights_ember", dir)
    }

    @Test fun wizardAccessMissing() {
        val dir = out()
        org.robolectric.shadows.ShadowBuild.setModel("AYN Thor")
        org.robolectric.shadows.ShadowBuild.setSystemOnChipModel("QCS8550")
        rule.mainClock.autoAdvance = false
        rule.setContent { VoimaTheme { SetupWizard(VoimaCore.get(LocalContext.current)) {} } }
        settle()
        tap("Continue")
        tap("Let's go")
        snap("wizard_3_access_missing", dir)
    }

    /** Setup on a device that is not a Thor (Robolectric's own model): the message, and nothing else. */
    @Test fun wizardNotThor() {
        val dir = out()
        rule.setContent { VoimaTheme { SetupWizard(VoimaCore.get(LocalContext.current)) {} } }
        settle()
        snap("wizard_not_thor", dir)
    }
}

@Config(sdk = [33], qualifiers = "w832dp-h1400dp-port-369dpi")
class ScreenTourTallTest : ScreenTourTest() {
    override val suffix = "_tall"
}

/**
 * Every page with every focus mark drawn at once (suffix "_focus"), so a mark that sits on text, gets clipped or hides
 * on its own fill shows up in review. Focus itself can't be held under native graphics, hence the preview switch.
 */
class ScreenTourFocusTest : ScreenTourTest() {
    override val suffix = "_focus"

    @org.junit.Before fun marksOn() { fi.voima.thor.ui.components.FocusMarkPreview.showAll = true }
    @org.junit.After fun marksOff() { fi.voima.thor.ui.components.FocusMarkPreview.showAll = false }
}

/** The same pages at the bottom screen's size (1080 x 1240 px at 369 dpi), where the app can also be opened. */
@Config(sdk = [33], qualifiers = "w468dp-h500dp-port-369dpi")
class ScreenTourBottomTest : ScreenTourTest() {
    override val suffix = "_bottom"
}

/** The same pages in Chinese, to look for cut-off text and missing glyphs. */
@Config(sdk = [33], qualifiers = "zh-rCN-w832dp-h420dp-land-369dpi")
class ScreenTourChineseTest : ScreenTourTest() {
    override val suffix = "_zh"
}

@Config(sdk = [33], qualifiers = "zh-rCN-w468dp-h500dp-port-369dpi")
class ScreenTourChineseBottomTest : ScreenTourTest() {
    override val suffix = "_zh_bottom"
}
