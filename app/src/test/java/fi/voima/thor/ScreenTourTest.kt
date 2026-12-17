package fi.voima.thor

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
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
        fi.voima.thor.lights.LightsUiFakes.install(androidx.test.core.app.ApplicationProvider.getApplicationContext())
    }

    @org.junit.After fun lightsBack() = fi.voima.thor.lights.LightsUiFakes.uninstall()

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

    @Test fun sleep() = tour(Dest.SLEEP)
    @Test fun sleepConditions() = tour(Dest.SLEEP, "conditions" to listOf("Conditions"))
    @Test fun sleepBattery() = tour(Dest.SLEEP, "battery" to listOf("Battery drain"))
    @Test fun sleepApps() = tour(Dest.SLEEP, "apps" to listOf("Apps & sync"))
    @Test fun sleepActivity() = tour(Dest.SLEEP, "activity" to listOf("Activity"))

    @Test fun lights() = tour(Dest.LIGHTS)
    @Test fun lightsPresets() = tour(Dest.LIGHTS, "presets" to listOf("All presets"))
    @Test fun lightsPicker() = tour(Dest.LIGHTS, "picker" to listOf("Left"))

    @Test fun bottom() = tour(Dest.BOTTOM_SCREEN)
    @Test fun bottomGrid() = tour(Dest.BOTTOM_SCREEN, "grid" to listOf("Grid & labels"))
    @Test fun bottomButton() = tour(Dest.BOTTOM_SCREEN, "button" to listOf("AYN button & opening"))
    @Test fun bottomMode() = tour(Dest.BOTTOM_SCREEN, "mode" to listOf("Mode controls"))
    @Test fun bottomLook() = tour(Dest.BOTTOM_SCREEN, "look" to listOf("Appearance"))
    @Test fun bottomReadouts() = tour(Dest.BOTTOM_SCREEN, "readouts" to listOf("Readouts"))
    @Test fun bottomDiagnostics() = tour(Dest.BOTTOM_SCREEN, "diagnostics" to listOf("Panel connection"))
    @Test fun bottomToggles() = tour(Dest.BOTTOM_SCREEN, "toggles" to listOf("Edit tiles"))

    @Test fun capture() = tour(Dest.CAPTURE)
    @Test fun system() = tour(Dest.SYSTEM)
    @Test fun systemAccess() = tour(Dest.SYSTEM, "access" to listOf("Access & setup"))
    @Test fun systemHealth() = tour(Dest.SYSTEM, "health" to listOf("Device health"))
    @Test fun systemDiagnostics() = tour(Dest.SYSTEM, "diagnostics" to listOf("Diagnostics"))
    @Test fun systemAbout() = tour(Dest.SYSTEM, "about" to listOf("About"))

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
            "panel_tricks",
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
                listOf("Let's go", "Continue", "Got it", "Turn on instant replay", "Turn on sleep", "Start using Voimathor").first { t ->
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
        snap("wizard_1_access_missing", dir)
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
