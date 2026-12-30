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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.R
import fi.voima.thor.core.OnAThor
import fi.voima.thor.core.str
import fi.voima.thor.power.engine.GpuTaker
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.overlay.powerState
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaTheme
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Performance page says why the GPU doesn't follow the mode, and only then. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-369dpi")
class GpuTakenLineTest {
    @get:Rule(order = 0) val onAThor = OnAThor()
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun theLineComesAndGoesWithTheOtherApp() {
        val st = mutableStateOf(powerState(PowerSettings(manage = true)).copy(gpuTaker = GpuTaker.LIMITS))
        val core = VoimaPower.of(ApplicationProvider.getApplicationContext())
        rule.setContent {
            VoimaTheme {
                Column(Modifier.fillMaxSize().background(Voima.Surface).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                    PerformancePage(core, st.value) {}
                }
            }
        }
        rule.onNodeWithText(str(R.string.droiddeck_controls_the_gpu)).assertIsDisplayed()
        System.getenv("VOIMA_SHOTS")?.let { shots ->
            val root = rule.activity.window.decorView
            val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bmp))
            File(shots).mkdirs()
            File(shots, "gpu_taken.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        st.value = st.value.copy(gpuTaker = null)
        rule.waitForIdle()
        rule.onNodeWithText(str(R.string.droiddeck_controls_the_gpu)).assertDoesNotExist()
    }
}
