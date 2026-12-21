package fi.voima.thor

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
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Walks every tab and sub-page by tapping, and saves each as a PNG, for reviewing the whole UI without the device.
 * Skipped unless VOIMA_SHOTS names an output directory. [ScreenTourTest] renders at the Thor's real top-screen size;
 * [ScreenTourTallTest] renders the same pages 1400 dp tall to show what sits below the fold.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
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

    private fun tap(text: String) {
        // A semantics click works below the fold too; a scroll would animate and never finish on the paused clock.
        rule.onAllNodesWithText(text).onFirst().performSemanticsAction(SemanticsActions.OnClick)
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

    @Test fun power() = tour(
        Dest.POWER,
        "fan" to listOf("Fan"),
        "games" to listOf("Games"),
        "overlay" to listOf("Overlay"),
    )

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
    @Test fun bottomGrid() = tour(Dest.BOTTOM_SCREEN, "grid" to listOf("Edit tiles", "Grid & labels"))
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
        rule.onAllNodesWithText("Atkinson Hyperlegible").onFirst().performScrollTo()
        settle()
        snap("panel_fonts", dir)
    }
    @Test fun wallpaper() {
        val dir = out()
        shell(Dest.BOTTOM_SCREEN)
        tap("Appearance")
        rule.mainClock.autoAdvance = true
        rule.onAllNodesWithText("Transparency and blur").onFirst().performScrollTo()
        settle()
        snap("wallpaper", dir)
    }
    /** Custom theme picked, with white text on white cards so the readability note shows. */
    @Test fun customTheme() {
        val runtime = fi.voima.thor.panel.service.PanelRuntime.get(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        val themes = fi.voima.thor.panel.theme.PanelThemes
        runtime.themeId = fi.voima.thor.panel.theme.PanelThemeId.CUSTOM
        runtime.customThemeColors = fi.voima.thor.panel.theme.CustomThemeColors(
            themes.CUSTOM_BACKGROUNDS[0].argb, themes.CUSTOM_CARDS[6].argb, themes.CUSTOM_TEXTS[0].argb,
        )
        try {
            val dir = out()
            shell(Dest.BOTTOM_SCREEN)
            tap("Appearance")
            rule.mainClock.autoAdvance = true
            rule.onAllNodesWithText("hard to read", substring = true).onFirst().performScrollTo()
            settle()
            snap("custom_theme", dir)
            rule.onAllNodesWithText("Custom colour").onFirst().performScrollTo()
            settle()
            snap("custom_accent", dir)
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
        rule.onAllNodesWithText("Notification access").onFirst().performScrollTo()
        org.junit.Assert.assertTrue(rule.onAllNodesWithText("D-pad control").fetchSemanticsNodes().isEmpty())
        settle()
        snap("media_settings", dir)
    }
    @Test fun bottomToggles() = tour(Dest.BOTTOM_SCREEN, "toggles" to listOf("Edit tiles"))

    @Test fun capture() = tour(Dest.CAPTURE)

    @Test fun gamesOnly() {
        fi.voima.thor.replay.ReplaySettings.get(androidx.test.core.app.ApplicationProvider.getApplicationContext()).update {
            it.copy(mode = fi.voima.thor.replay.ReplayMode.GAMES_ONLY)
        }
        val dir = out()
        shell(Dest.CAPTURE)
        rule.mainClock.autoAdvance = true
        rule.onAllNodesWithText("Open Your games").onFirst().performScrollTo()
        settle()
        snap("games_only", dir)
    }
    @Test fun captureShortcuts() {
        seedShortcuts()
        val dir = out()
        shell(Dest.CAPTURE)
        rule.mainClock.autoAdvance = true
        rule.onAllNodesWithText("Vibrate").onFirst().performScrollTo()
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
            "welcome",
            "access",
            "meet_panel",
            "pick_look",
            "customize_tiles",
            "cooling",
            "lights",
            "replay",
            "sleep",
            "finish",
        ).forEachIndexed { i, name ->
            snap("wizard_${i + 1}_$name", dir)
            // A semantics click on the footer's A button, as the tour does elsewhere.
            rule.onAllNodesWithText(
                listOf("Let's go", "Continue", "Turn on instant replay", "Turn on sleep", "Start using Voimathor").first { t ->
                    rule.onAllNodesWithText(t).fetchSemanticsNodes().isNotEmpty()
                },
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
        tap("Let's go")
        snap("wizard_2_access_missing", dir)
    }

    /** Setup on a device that is not a Thor (Robolectric's own model): the message, and nothing else. */
    @Test fun wizardNotThor() {
        val dir = out()
        rule.setContent { VoimaTheme { SetupWizard(VoimaCore.get(LocalContext.current)) {} } }
        settle()
        snap("wizard_not_thor", dir)
    }
}

@Config(sdk = [33], qualifiers = "w832dp-h1400dp-port-xxhdpi")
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
@Config(sdk = [33], qualifiers = "w468dp-h500dp-port-xxhdpi")
class ScreenTourBottomTest : ScreenTourTest() {
    override val suffix = "_bottom"
}
