package fi.voima.thor

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.ui.power.GameEditor
import fi.voima.thor.ui.power.InstalledApp
import fi.voima.thor.ui.screens.WhatsNewCard
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.update.Changelog
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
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
                    fi.voima.thor.replay.ControllerShortcut(1, fi.voima.thor.core.ShortcutPick(fi.voima.thor.core.ShortcutAction.SAVE_CLIP), setOf(314, 315)),
                    fi.voima.thor.replay.ControllerShortcut(2, fi.voima.thor.core.ShortcutPick(fi.voima.thor.core.ShortcutAction.SCREENSHOT), setOf(310, 318), holdMs = 1_000),
                    fi.voima.thor.replay.ControllerShortcut(3, fi.voima.thor.core.ShortcutPick(fi.voima.thor.core.ShortcutAction.RECENT_APPS), setOf(158), fi.voima.thor.core.ButtonPress.TWICE),
                    fi.voima.thor.replay.ControllerShortcut(5, fi.voima.thor.core.ShortcutPick(fi.voima.thor.core.ShortcutAction.CLOSE_BOTTOM_APP), setOf(158)),
                    fi.voima.thor.replay.ControllerShortcut(7, fi.voima.thor.core.ShortcutPick(fi.voima.thor.core.ShortcutAction.BRIGHTER, screen = fi.voima.thor.core.ShortcutScreen.BOTTOM), setOf(158, 544), fi.voima.thor.core.ButtonPress.CLICK),
                    fi.voima.thor.replay.ControllerShortcut(10, fi.voima.thor.core.ShortcutPick(fi.voima.thor.core.ShortcutAction.SWITCH_CONTROLS, screen = fi.voima.thor.core.ShortcutScreen.BOTTOM), setOf(102, 545), fi.voima.thor.core.ButtonPress.CLICK),
                    fi.voima.thor.replay.ControllerShortcut(8,fi.voima.thor.core.ShortcutPick(fi.voima.thor.core.ShortcutAction.VOLUME_DOWN, screen = fi.voima.thor.core.ShortcutScreen.BOTTOM), setOf(310), fi.voima.thor.core.ButtonPress.CLICK),
                    fi.voima.thor.replay.ControllerShortcut(
                        9, fi.voima.thor.core.ShortcutPick(fi.voima.thor.core.ShortcutAction.OPEN_APP, fi.voima.thor.BuildConfig.APPLICATION_ID, fi.voima.thor.core.ShortcutScreen.BOTTOM),
                        setOf(310), fi.voima.thor.core.ButtonPress.TWICE,
                    ),
                    fi.voima.thor.replay.ControllerShortcut(4, fi.voima.thor.core.ShortcutPick(fi.voima.thor.core.ShortcutAction.MUTE), setOf(304, 307, 310)),
                    fi.voima.thor.replay.ControllerShortcut(6, fi.voima.thor.core.ShortcutPick(fi.voima.thor.core.ShortcutAction.SETTINGS), setOf(102)),
                ),
            )
        }
    }

    private fun seedSleep() {
        val woke = System.currentTimeMillis() - 45 * 60_000
        val hour = fi.voima.thor.sleep.SleepSession.HOUR_MS
        fi.voima.thor.sleep.PrefsSessionStore.open(androidx.test.core.app.ApplicationProvider.getApplicationContext()).saveHistory(
            listOf(
                fi.voima.thor.sleep.SleepSession(
                    woke - 7 * hour, woke, 82, 79, 7 * hour, false, 0, 6 * hour,
                    wokenBy = fi.voima.thor.sleep.WokenBy(fi.voima.thor.sleep.WakeCause.POWER_BUTTON),
                ),
            ),
        )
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

    /** The underclock presets switched on, and the choice of which modes show. */
    @Test fun powerModesOnPanel() {
        val dir = out()
        val core = fi.voima.thor.power.facade.VoimaPower.of(rule.activity)
        core.setModesShown(fi.voima.thor.power.device.PowerMode.PICKABLE.toSet())
        core.setMode(fi.voima.thor.power.device.PowerMode.UNDERCLOCK_MEDIUM)
        try {
            shell(Dest.POWER)
            snap("power_modes", dir)
            rule.mainClock.autoAdvance = true
            rule.onAllNodesWithText(shown("Large")).onLast().performScrollTo()
            settle()
            snap("power_modes_on_panel", dir)
            core.setMode(fi.voima.thor.power.device.PowerMode.AUTO)
            core.setModesShown(fi.voima.thor.power.device.PowerMode.PLAIN)
            settle()
            rule.onAllNodesWithText(shown("Large")).onLast().performScrollTo()
            settle()
            snap("power_modes_on_panel_default", dir)
        } finally {
            core.setMode(fi.voima.thor.power.device.PowerMode.AUTO)
            core.setModesShown(fi.voima.thor.power.device.PowerMode.PLAIN)
        }
    }

    /** Max with its GPU switch and the heat warning beside it. */
    @Test fun powerMax() {
        val dir = out()
        val core = fi.voima.thor.power.facade.VoimaPower.of(rule.activity)
        core.setMode(fi.voima.thor.power.device.PowerMode.MAX)
        core.setMaxGpuTop(true)
        try {
            shell(Dest.POWER)
            rule.mainClock.autoAdvance = true
            rule.onAllNodesWithText(shown("GPU at 680 MHz")).onLast().performScrollTo()
            settle()
            snap("power_max", dir)
        } finally {
            core.setMode(fi.voima.thor.power.device.PowerMode.AUTO)
            core.setMaxGpuTop(false)
        }
    }

    @Test fun powerLimit() {
        advancedOn()
        val dir = out()
        val core = fi.voima.thor.power.facade.VoimaPower.of(rule.activity)
        core.setWattLimit(8)
        try {
            shell(Dest.POWER)
            // On the paused clock the scroll never moves, and performScrollTo keeps asking for it.
            rule.mainClock.autoAdvance = true
            rule.onAllNodesWithText(shown("Power limit")).onFirst().performScrollTo()
            settle()
            snap("power_limit", dir)
        } finally {
            core.setWattLimit(0)
        }
    }

    @Test fun powerCharging() {
        val dir = out()
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val limiter = fi.voima.thor.power.charge.ChargeLimiter.get(app)
        try {
            shell(Dest.POWER)
            rule.mainClock.autoAdvance = true
            rule.onAllNodesWithText(shown("Direct Power Supply")).onFirst().performScrollTo()
            settle()
            snap("power_charging", dir)
            fi.voima.thor.sleep.VoimaSleep.setEnabled(app, true)
            fi.voima.thor.sleep.VoimaSleep.setLidCharge(app, true)
            settle()
            rule.onAllNodesWithText(shown("Direct Power Supply")).onFirst().performScrollTo()
            settle()
            snap("power_charging_lid", dir)
            limiter.setCap(fi.voima.thor.power.charge.ChargeCap.P80)
            fi.voima.thor.panel.service.PanelRuntime.get(app).controls.setChargingSeparation(true)
            settle()
            rule.onAllNodesWithText(shown("Direct Power Supply")).onFirst().performScrollTo()
            settle()
            snap("power_charging_limited", dir)
        } finally {
            limiter.setCap(fi.voima.thor.power.charge.ChargeCap.OFF)
        }
    }

    @Test fun powerLimitForAGame() {
        advancedOn()
        val dir = out()
        val core = fi.voima.thor.power.facade.VoimaPower.of(rule.activity)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            VoimaTheme {
                Box(Modifier.fillMaxSize().background(Voima.Muted)) {
                    GameEditor(core, core.state.value, InstalledApp("example.game", "Arcade"), GameSettings("example.game", wattLimit = 6)) {}
                }
            }
        }
        settle()
        snap("power_limit_game", dir)
    }

    @Test fun aGamesOwnButtons() {
        val dir = out()
        val core = fi.voima.thor.power.facade.VoimaPower.of(rule.activity)
        rule.mainClock.autoAdvance = false
        val own = GameSettings("example.game", buttons = fi.voima.thor.panel.controls.ControllerStyle.XBOX)
        rule.setContent {
            VoimaTheme {
                Box(Modifier.fillMaxSize().background(Voima.Muted).verticalScroll(rememberScrollState())) {
                    GameEditor(core, core.state.value, InstalledApp("example.game", "Arcade"), own) {}
                }
            }
        }
        settle()
        rule.mainClock.autoAdvance = true
        rule.onAllNodesWithText(shown("Buttons work like")).onFirst().performScrollTo()
        settle()
        snap("game_buttons", dir)
        tap("Buttons work like")
        snap("game_buttons_open", dir)
    }

    @Test fun bottomScreenNextToAnotherPanel() {
        val pkg = fi.voima.thor.core.Conflict.PANEL.pkg
        val info = android.content.pm.ApplicationInfo().apply { packageName = pkg; enabled = true }
        org.robolectric.Shadows.shadowOf(rule.activity.packageManager)
            .installPackage(android.content.pm.PackageInfo().apply { packageName = pkg; applicationInfo = info })
        val dir = out()
        shell(Dest.BOTTOM_SCREEN)
        snap("bottom_screen_other_panel", dir)
    }

    @Test fun sleep() { seedSleep(); tour(Dest.SLEEP) }
    @Test fun sleepPausedApps() = tour(Dest.SLEEP, "paused_apps" to listOf("Pause other apps"))
    @Test fun sleepBattery() { seedSleep(); tour(Dest.SLEEP, "battery" to listOf("Battery drain")) }
    @Test fun sleepActivity() = tour(Dest.SLEEP, "activity" to listOf("Activity"))

    @Test fun lights() = tour(Dest.LIGHTS)
    @Test fun lightsOneStickDark() {
        val dir = out()
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        fi.voima.thor.lights.LightsUiFakes.install(ctx).core.setSticks(fi.voima.thor.lights.Sticks.LEFT)
        val settings = fi.voima.thor.core.settings.VoimaSettings.get(ctx)
        val theme = settings.value.appTheme
        settings.update { it.copy(appTheme = fi.voima.thor.core.settings.AppTheme.DARK) }
        try {
            shell(Dest.LIGHTS)
            snap("lights_one_stick_dark", dir)
        } finally {
            settings.update { it.copy(appTheme = theme) }
        }
    }
    @Test fun lightsPresets() = tour(Dest.LIGHTS, "presets" to listOf("All presets"))
    @Test fun lightsPicker() = tour(Dest.LIGHTS, "picker" to listOf("Cyan"))
    @Test fun lightsPickerTyping() {
        val dir = out()
        shell(Dest.LIGHTS)
        tap("Cyan")
        rule.onNodeWithContentDescription(shown("Hex color")).performSemanticsAction(SemanticsActions.OnClick)
        settle()
        rule.onNodeWithContentDescription(shown("Hex color")).performTextReplacement("#FF5A00")
        settle()
        snap("lights_picker_typing", dir)
    }

    /** While gaming without what it needs: Manage power off, then another power app installed. */
    @Test fun lightsNeedPower() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val power = fi.voima.thor.power.facade.VoimaPower.of(ctx)
        val dir = out()
        fun gaming(name: String) {
            settle()
            rule.onAllNodesWithText(shown("Flash when a clip is saved")).onFirst().performScrollTo()
            settle()
            snap("lights_$name", dir)
        }
        power.setManage(false)
        shell(Dest.LIGHTS)
        rule.mainClock.autoAdvance = true
        gaming("needs_manage_power")
        org.robolectric.shadows.ShadowBuild.setModel("AYN Thor")
        org.robolectric.shadows.ShadowBuild.setSystemOnChipModel("QCS8550")
        val pkg = "com.aure.clustertune"
        val info = ApplicationInfo().apply { packageName = pkg; enabled = true }
        shadowOf(ctx.packageManager).installPackage(android.content.pm.PackageInfo().apply { packageName = pkg; applicationInfo = info })
        power.start()
        rule.waitUntil(5_000) { power.state.value.blocked == fi.voima.thor.power.facade.Blocked.STANDALONE }
        gaming("another_power_app")
    }

    @Test fun bottom() = tour(Dest.BOTTOM_SCREEN)
    @Test fun keyboardLanguage() {
        val dir = out()
        shell(Dest.BOTTOM_SCREEN)
        rule.mainClock.autoAdvance = true
        rule.onAllNodesWithText(shown("Layout")).onFirst().performScrollTo()
        tap("Layout")
        snap("bottom_screen_keyboard_language", dir)
    }

    @Test fun bottomAdvanced() {
        advancedOn()
        val dir = out()
        shell(Dest.BOTTOM_SCREEN)
        snap("bottom_screen_advanced", dir)
    }
    @Test fun bottomKeyboard() {
        val dir = out()
        val runtime = fi.voima.thor.panel.service.PanelRuntime.get(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        val before = runtime.keyboardModes
        val settings = fi.voima.thor.core.settings.VoimaSettings.get(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        val theme = settings.value.appTheme
        fun lightAndDark(name: String) {
            for ((look, end) in listOf(fi.voima.thor.core.settings.AppTheme.LIGHT to "", fi.voima.thor.core.settings.AppTheme.DARK to "_dark")) {
                settings.update { it.copy(appTheme = look) }
                settle()
                snap(name + end, dir)
            }
        }
        try {
            shell(Dest.BOTTOM_SCREEN)
            rule.mainClock.autoAdvance = true
            rule.onAllNodesWithText(shown("Number of touchpads")).onFirst().performScrollTo()
            settle()
            lightAndDark("bottom_screen_keyboard")
            tap("Two")
            org.junit.Assert.assertTrue(runtime.twoTouchpads)
            lightAndDark("bottom_screen_keyboard_two_touchpads")
            tap("Whole screen")
            org.junit.Assert.assertEquals(fi.voima.thor.panel.keyboard.KeyPlace.FULL, runtime.keyboardPlace)
            // The last one can't be hidden.
            listOf("Type", "Touchpad", "Game").forEach { tap(it) }
            org.junit.Assert.assertEquals(listOf(fi.voima.thor.panel.keyboard.KeyboardMode.GAME), runtime.keyboardModes)
            snap("bottom_screen_keyboard_game_only", dir)
            rule.onAllNodesWithText(shown("Theme's own")).onFirst().performScrollTo()
            settle()
            lightAndDark("bottom_screen_keyboard_look")
            rule.onNodeWithContentDescription(shown("Pink")).performClick()
            tap("Dark")
            org.junit.Assert.assertEquals(
                fi.voima.thor.panel.keyboard.KeyboardColours(fi.voima.thor.panel.theme.PanelThemeId.DARK, 0xFFEC407A.toInt()),
                runtime.keyboardColours,
            )
            lightAndDark("bottom_screen_keyboard_look_picked")
        } finally {
            settings.update { it.copy(appTheme = theme) }
            runtime.keyboardColours = fi.voima.thor.panel.keyboard.KeyboardColours()
            runtime.keyboardModes = before
            runtime.keyboardPlace = fi.voima.thor.panel.keyboard.KeyPlace.MIDDLE
            runtime.twoTouchpads = false
        }
    }
    /** English in the app, on a Thor in Dutch: swiping over the keys can't work there. */
    @Test fun bottomKeyboardOnADutchThor() {
        val dir = out()
        val system = android.content.res.Resources.getSystem()
        val real = android.content.res.Configuration(system.configuration)
        try {
            @Suppress("DEPRECATION")
            system.updateConfiguration(android.content.res.Configuration(real).apply { setLocales(android.os.LocaleList.forLanguageTags("nl-NL,en-US")) }, system.displayMetrics)
            shell(Dest.BOTTOM_SCREEN)
            rule.mainClock.autoAdvance = true
            rule.onAllNodesWithText(shown("Needs English as the Thor's language")).onFirst().performScrollTo()
            settle()
            snap("bottom_screen_keyboard_dutch", dir)
        } finally {
            @Suppress("DEPRECATION")
            system.updateConfiguration(real, system.displayMetrics)
        }
    }
    @Test fun bottomLook() = tour(Dest.BOTTOM_SCREEN, "look" to listOf("Appearance"))
    @Test fun panelFonts() {
        val dir = out()
        shell(Dest.BOTTOM_SCREEN)
        tap("Appearance")
        rule.mainClock.autoAdvance = true
        rule.onAllNodesWithText(shown("Pixelify Sans")).onFirst().performScrollTo()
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
    @Test fun oledProtection() {
        val dir = out()
        shell(Dest.BOTTOM_SCREEN)
        tap("Appearance")
        rule.mainClock.autoAdvance = true
        rule.onAllNodesWithText(shown("Bottom screen off when idle")).onFirst().performScrollTo()
        settle()
        snap("oled_protection", dir)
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
            rule.onNodeWithContentDescription(shown("Color field")).performTouchInput { click(androidx.compose.ui.geometry.Offset(width * 0.9f, height * 0.4f)) }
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
    /** One color picked: a single row for it. A pale pick makes the panel light, Cancel puts the color back. */
    @Test fun oneColourTheme() {
        val runtime = fi.voima.thor.panel.service.PanelRuntime.get(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        runtime.themeId = fi.voima.thor.panel.theme.PanelThemeId.ONE_COLOUR
        try {
            val dir = out()
            shell(Dest.BOTTOM_SCREEN)
            tap("Appearance")
            rule.mainClock.autoAdvance = true
            rule.onAllNodesWithText(shown("Color")).onFirst().performScrollTo()
            settle()
            snap("one_colour_theme", dir)
            rule.onAllNodesWithText(shown("Color")).onFirst().performClick()
            settle()
            rule.onNodeWithContentDescription(shown("Color field")).performTouchInput { click(androidx.compose.ui.geometry.Offset(width * 0.2f, height * 0.05f)) }
            settle()
            snap("one_colour_picked", dir)
            org.junit.Assert.assertFalse(
                fi.voima.thor.panel.theme.PanelThemes.resolve(runtime.themeId, customColors = runtime.customThemeColors).isDark,
            )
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
        tap("Show music controls")
        // Opens once root was asked to lift Android's block.
        var opened: android.content.Intent? = null
        rule.waitUntil(5_000) { opened = opened ?: org.robolectric.Shadows.shadowOf(rule.activity).nextStartedActivity; opened != null }
        val intent = checkNotNull(opened)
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
    @Test fun shortcuts() {
        seedShortcuts()
        val dir = out()
        shell(Dest.SHORTCUTS)
        snap("shortcuts", dir)
        rule.mainClock.autoAdvance = true
        rule.onAllNodesWithText(shown("System vibration")).onFirst().performScrollTo()
        settle()
        snap("shortcuts_end", dir)
        fi.voima.thor.core.settings.VoimaSettings.get(androidx.test.core.app.ApplicationProvider.getApplicationContext())
            .update { it.copy(buttonLook = fi.voima.thor.core.settings.ButtonLook.PLAYSTATION) }
        settle()
        snap("shortcuts_playstation", dir)
    }

    /** The picker for Home twice, a combination and a button the game gets too, and the recorder with two buttons held. */
    @Test fun shortcutPicker() {
        seedShortcuts()
        val dir = out()
        var page by androidx.compose.runtime.mutableStateOf<@androidx.compose.runtime.Composable () -> Unit>({})
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val book = fi.voima.thor.ui.screens.ShortcutBook(
            fi.voima.thor.ui.assistant.PanelSettings(ctx).readSnapshot(), fi.voima.thor.replay.ReplaySettings.get(ctx).value.shortcuts, homeNeedsTwo = true,
            writePanel = { _, _ -> }, writeShortcuts = {},
        )
        fun picker(vararg buttons: Int, press: fi.voima.thor.core.ButtonPress, fixed: Boolean) {
            page = { androidx.compose.runtime.key(buttons.toList()) { fi.voima.thor.ui.screens.PickerCard(book, fi.voima.thor.ui.screens.Picking(buttons.toSet(), press, fixed), {}, {}) } }
        }
        rule.mainClock.autoAdvance = false
        rule.setContent {
            VoimaTheme {
                Box(Modifier.fillMaxSize().background(if (Voima.Dark) Voima.Surface else Voima.Muted), contentAlignment = Alignment.Center) { page() }
            }
        }
        picker(102, press = fi.voima.thor.core.ButtonPress.TWICE, fixed = true)
        settle()
        snap("shortcut_home_twice", dir)
        picker(102, press = fi.voima.thor.core.ButtonPress.CLICK, fixed = true)
        settle()
        snap("shortcut_home_press", dir)
        picker(194, press = fi.voima.thor.core.ButtonPress.HOLD, fixed = true)
        settle()
        snap("shortcut_ayn_hold", dir)
        picker(314, 315, press = fi.voima.thor.core.ButtonPress.HOLD, fixed = false)
        settle()
        snap("shortcut_combination", dir)
        picker(312, press = fi.voima.thor.core.ButtonPress.HOLD, fixed = false)
        settle()
        snap("shortcut_new_button", dir)
        picker(310, press = fi.voima.thor.core.ButtonPress.TWICE, fixed = true)
        settle()
        snap("shortcut_app_screen", dir)
        picker(158, 544, press = fi.voima.thor.core.ButtonPress.CLICK, fixed = false)
        settle()
        // The book writes nothing, so the brightness up stays; a pick scrolls to the screens.
        tap("Brightness down")
        snap("shortcut_brightness_screen", dir)
        picker(102, 545, press = fi.voima.thor.core.ButtonPress.CLICK, fixed = false)
        settle()
        tap("Brightness down")
        snap("shortcut_controls_screen", dir)
        page = { fi.voima.thor.ui.screens.RecordCard(fi.voima.thor.dual.ShortcutsStatus.Ready, setOf(310, 318), null, {}, {}) }
        settle()
        snap("shortcut_recording", dir)
        fi.voima.thor.core.settings.VoimaSettings.get(ctx).update { it.copy(buttonLook = fi.voima.thor.core.settings.ButtonLook.PLAYSTATION) }
        page = { fi.voima.thor.ui.screens.RecordCard(fi.voima.thor.dual.ShortcutsStatus.Ready, setOf(304, 305, 307, 308), null, {}, {}) }
        settle()
        snap("shortcut_recording_playstation", dir)
    }
    @Test fun system() = tour(Dest.SYSTEM)
    /** Better speakers with its line, while JamesDSP is installed. */
    @Test fun systemSpeakers() {
        val dir = out()
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val settings = fi.voima.thor.core.settings.VoimaSettings.get(ctx)
        val speakers = fi.voima.thor.sound.VoimaSpeakers
        val pkg = fi.voima.thor.core.Conflict.SOUND.pkg
        shadowOf(ctx.packageManager).installPackage(
            android.content.pm.PackageInfo().apply {
                packageName = pkg
                applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = pkg; enabled = true }
            },
        )
        settings.update { it.copy(onboardingDone = true, betterSpeakers = true) }
        speakers.start(ctx)
        try {
            waitUntil("the other app") { speakers.state.value == fi.voima.thor.sound.SpeakersState.OTHER_APP }
            shell(Dest.SYSTEM)
            rule.mainClock.autoAdvance = true
            rule.onAllNodesWithText(shown("Device health")).onFirst().performScrollTo()
            settle()
            snap("system_speakers", dir)
        } finally {
            settings.update { it.copy(betterSpeakers = false) }
            waitUntil("off") { speakers.state.value == fi.voima.thor.sound.SpeakersState.OFF }
        }
    }
    /** The song under Better speakers, and the line that takes its place with headphones. */
    @Test fun systemSpeakerSong() {
        val dir = out()
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val media = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).build()
        fun plays(type: Int) = shadowOf(ctx.getSystemService(android.media.AudioManager::class.java)).setAudioDevicesForAttributes(
            media, com.google.common.collect.ImmutableList.of(org.robolectric.shadows.AudioDeviceInfoBuilder.newBuilder().setType(type).build()),
        )
        plays(android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        shell(Dest.SYSTEM)
        rule.mainClock.autoAdvance = true
        rule.onAllNodesWithText(shown("Device health")).onFirst().performScrollTo()
        settle()
        snap("system_speaker_song", dir)
        plays(android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
        fi.voima.thor.sound.VoimaSpeakers.outputPicked()
        waitUntil("headphones", between = { settle() }) {
            rule.onAllNodesWithText(shown("Only for the Thor's speakers")).fetchSemanticsNodes().isNotEmpty()
        }
        snap("system_speaker_song_headphones", dir)
    }
    /** The equalizer under Better speakers: off, a preset and Custom. */
    @Test fun systemEqualizer() {
        val dir = out()
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        org.robolectric.shadows.ShadowAudioEffect.addEffect(
            android.media.audiofx.AudioEffect.EFFECT_TYPE_EQUALIZER.toString().let { type ->
                android.media.audiofx.AudioEffect.Descriptor(type, type, android.media.audiofx.AudioEffect.EFFECT_INSERT, "Equalizer", "Thor")
            },
        )
        val media = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).build()
        shadowOf(ctx.getSystemService(android.media.AudioManager::class.java)).setAudioDevicesForAttributes(
            media,
            com.google.common.collect.ImmutableList.of(
                org.robolectric.shadows.AudioDeviceInfoBuilder.newBuilder().setType(android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER).build(),
            ),
        )
        val settings = fi.voima.thor.core.settings.VoimaSettings.get(ctx)
        val curve = listOf(5, 3, 0, -2, -4, 0, 2, 6, 4, -10)
        shell(Dest.SYSTEM)
        rule.mainClock.autoAdvance = true
        fun shot(name: String, preset: fi.voima.thor.sound.EqualizerPreset?) {
            settings.update { it.copy(equalizer = preset, equalizerCustom = curve) }
            settle()
            rule.onAllNodesWithText(shown("Device health")).onFirst().performScrollTo()
            settle()
            snap("system_equalizer_$name", dir)
        }
        waitUntil("the presets", between = { settle() }) { onScreen(shown("Bass")) }
        shot("off", null)
        shot("preset", fi.voima.thor.sound.EqualizerPreset.BASS)
        shot("custom", fi.voima.thor.sound.EqualizerPreset.CUSTOM)
        settings.update { it.copy(equalizer = null, equalizerCustom = null) }
    }
    @Test fun systemLanguages() = tour(Dest.SYSTEM, "languages" to listOf("Language"))
    @Test fun systemAccess() = tour(Dest.SYSTEM, "access" to listOf("Permissions"))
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

    /** The search over its page: open, with results, with none, and the page after a pick. */
    @Test fun search() {
        val dir = out()
        shell(Dest.POWER)
        fun open() {
            // On a busy build machine the search of the last pick can still be closing.
            rule.waitUntil(5_000) { rule.onAllNodes(androidx.compose.ui.test.hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
            rule.onNodeWithContentDescription(shown("Search settings")).performSemanticsAction(SemanticsActions.OnClick)
            settle()
        }
        fun shot(name: String, keyboard: Int = 0) {
            val root = rule.activity.window.decorView
            val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!
            if (keyboard > 0) {
                val ime = android.view.WindowInsets.Type.ime()
                val insets = android.view.WindowInsets.Builder().setInsets(ime, android.graphics.Insets.of(0, 0, 0, keyboard)).setVisible(ime, true)
                rule.runOnUiThread { dialog.decorView.dispatchApplyWindowInsets(insets.build()) }
                settle()
            }
            val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            root.draw(canvas)
            canvas.drawColor(android.graphics.Color.argb((dialog.attributes.dimAmount * 255).toInt(), 0, 0, 0))
            dialog.decorView.draw(canvas)
            canvas.drawRect(
                0f, (root.height - keyboard).toFloat(), root.width.toFloat(), root.height.toFloat(),
                android.graphics.Paint().apply { color = android.graphics.Color.GRAY },
            )
            File(dir, "$name$suffix.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        fun type(text: String) {
            rule.onNode(androidx.compose.ui.test.hasSetTextAction()).performTextReplacement(text)
            settle()
        }
        // Only as long as the row is lit.
        fun pick(text: String) {
            rule.onNodeWithText(shown(text)).performSemanticsAction(SemanticsActions.OnClick)
            rule.waitForIdle()
            rule.mainClock.advanceTimeBy(900)
            rule.waitForIdle()
        }
        open()
        shot("search")
        type("batt")
        shot("search_results")
        type("rgb")
        shot("search_rgb")
        type("qqqq")
        shot("search_none")
        type("fan")
        shot("search_keyboard", keyboard = (220 * rule.activity.resources.displayMetrics.density).toInt())
        type("turn the thor off")
        pick("Turn the Thor off at")
        snap("search_picked", dir)
        open()
        type("oled")
        pick("OLED protection")
        snap("search_picked_section", dir)
        open()
        type("tile names")
        pick("Tile names")
        snap("search_picked_below_tiles", dir)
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
                listOf("Let's go", "Continue", "Turn on replay", "Turn on sleep", "Start using Voimathor").map { shown(it, ::onScreen) }.first(::onScreen),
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

/** The same pages in [SHOT_LANGUAGE], to look for cut-off text and missing glyphs. */
@Config(sdk = [33], qualifiers = "$SHOT_LANGUAGE-w832dp-h420dp-land-369dpi")
class ScreenTourLanguageTest : ScreenTourTest() {
    override val suffix = "_$SHOT_LANGUAGE"
}

@Config(sdk = [33], qualifiers = "$SHOT_LANGUAGE-w468dp-h500dp-port-369dpi")
class ScreenTourLanguageBottomTest : ScreenTourTest() {
    override val suffix = "_${SHOT_LANGUAGE}_bottom"
}
