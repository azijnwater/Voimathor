package fi.voima.thor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.ui.AppShell
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.theme.VoimaTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import java.io.File
import java.time.Duration
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders each top-level page at the Thor's top-screen size (832x468 dp, 1920x1080 px) to PNGs, for looking at the
 * UI without the device. Skipped unless VOIMA_SHOTS names an output directory:
 * `VOIMA_SHOTS=/tmp/voima-shots ./gradlew :app:testDebugUnitTest --tests fi.voima.thor.ScreenshotTest`
 * Pages poll telemetry forever and never idle, so the looper is stepped a fixed time instead of waiting for idle.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
class ScreenshotTest {
    private fun shoot(dest: Dest) = shootContent(dest.name.lowercase()) {
        val core = VoimaCore.get(androidx.compose.ui.platform.LocalContext.current)
        AppShell(core, start = dest) {}
    }

    private fun shootContent(name: String, content: @androidx.compose.runtime.Composable () -> Unit) {
        val out = System.getenv("VOIMA_SHOTS")
        assumeTrue(out != null)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.setContent { VoimaTheme { content() } }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1500))
            val root = activity.window.decorView
            val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bmp))
            File(out!!).mkdirs()
            File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        // Closing posts the end of the page's collectors. Unrun, it is dropped with the queue after the test, and Compose's
        // main dispatcher then waits for it for good: no later test hears of a state change.
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun home() = shoot(Dest.HOME)
    @Test fun power() = shoot(Dest.POWER)
    @Test fun sleep() = shoot(Dest.SLEEP)
    @Test fun bottomScreen() = shoot(Dest.BOTTOM_SCREEN)
    @Test fun capture() = shoot(Dest.CAPTURE)
    @Test fun system() = shoot(Dest.SYSTEM)

    private val release = fi.voima.thor.update.Release(
        fi.voima.thor.update.Version(0, 2, 0),
        fi.voima.thor.update.ReleaseApk("Voimathor-0.2.0.apk", 1000, null, "u"),
    )

    private fun shootUpdates(name: String, state: fi.voima.thor.update.UpdateState) = shootContent(name) {
        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.background(fi.voima.thor.ui.theme.Voima.Surface).padding(16.dp)) {
            fi.voima.thor.ui.screens.UpdatesSection(fi.voima.thor.update.Version(0, 1, 0), state, true, fi.voima.thor.update.UpdateChannel.STABLE, {}, {}, {}, {})
        }
    }

    /** System > Updates in a debug build, and while a download runs. */
    @Test fun updatesDebug() = shootUpdates("updates_debug", fi.voima.thor.update.UpdateState.Off.DEBUG)
    @Test fun updatesDownloading() = shootUpdates("updates_downloading", fi.voima.thor.update.UpdateState.Downloading(release, 450))
    @Test fun updatesAheadOfStable() = shootUpdates("updates_ahead_of_stable", fi.voima.thor.update.UpdateState.AheadOfStable(fi.voima.thor.update.Version(1, 0, 3)))
    @Test fun updatesBackToStable() = shootUpdates(
        "updates_back_to_stable",
        fi.voima.thor.update.UpdateState.Available(release.copy(toStable = true)),
    )
    /** The confirm before an install, with release notes, and the way back to Stable. */
    @Test fun updateDialog() = shootContent("update_dialog") {
        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.background(fi.voima.thor.ui.theme.Voima.Surface).padding(24.dp)) {
            fi.voima.thor.ui.screens.UpdateCard(
                release.copy(notes = "- Fan curve follows the board sensor\n- Calmer update prompts\n- Lights keep their colour after sleep"),
                "Cancel", true, androidx.compose.ui.focus.FocusRequester(), {}, {},
            )
        }
    }
    @Test fun updateDialogBackToStable() = shootContent("update_dialog_back_to_stable") {
        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.background(fi.voima.thor.ui.theme.Voima.Surface).padding(24.dp)) {
            fi.voima.thor.ui.screens.UpdateCard(release.copy(toStable = true), "Later", false, androidx.compose.ui.focus.FocusRequester(), {}, {})
        }
    }
    @Test fun updatesSwitchLater() = shootUpdates(
        "updates_switch_later",
        fi.voima.thor.update.UpdateState.SwitchLater(fi.voima.thor.update.Version(1, 0, 3), fi.voima.thor.update.Version(1, 0, 2)),
    )

    /** Edit panel, full screen at the Thor's top-screen size as on the device. */
    @Test fun panelToggles() = shootContent("panel_toggles") {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val panel = androidx.compose.runtime.remember { fi.voima.thor.ui.assistant.PanelSettings(ctx) }
        val snap = panel.snapshot()
        fi.voima.thor.ui.assistant.PanelEditorPage(panel, snap) {}
    }
}
