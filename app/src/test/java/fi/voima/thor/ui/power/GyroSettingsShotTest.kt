package fi.voima.thor.ui.power

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.ShotTheme
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.gyro.GyroConfig
import fi.voima.thor.power.gyro.GyroHoldButton
import fi.voima.thor.power.gyro.GyroMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Renders the per-game Gyro aiming section at 832x420 dp. Skipped unless VOIMA_SHOTS is set. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-369dpi")
class GyroSettingsShotTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Before fun theme() = ShotTheme.apply()

    @Test fun gyroSection() {
        val shots = System.getenv("VOIMA_SHOTS")
        assumeTrue(shots != null)
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val core = VoimaPower.of(ctx)
        val existing = GameSettings(
            pkg = "com.example.hades",
            gyro = GyroConfig(
                mode = GyroMode.WHILE_HELD,
                hold = GyroHoldButton.L2,
                sensitivity = 5,
                invertY = false,
            ),
        )
        rule.setContent {
            VoimaTheme {
                Column(Modifier.fillMaxSize().background(Voima.Surface).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                    GameEditor(core, core.state.value, InstalledApp("com.example.hades", "Hades"), existing) {}
                }
            }
        }
        rule.waitForIdle()
        rule.onAllNodesWithText("Invert Y-axis", useUnmergedTree = true).onFirst().performScrollTo()
        rule.waitForIdle()
        val theme = if (System.getenv("VOIMA_THEME") == "dark") "dark" else "light"
        val dir = File(shots!!).also { it.mkdirs() }
        val root = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File(dir, "199-gyro-ui-$theme.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
