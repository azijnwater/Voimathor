package fi.voima.thor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.OnLineage
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.panel.host.LightsPanelContract
import fi.voima.thor.panel.host.PowerPanelContract
import fi.voima.thor.panel.service.FakeHal
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.service.ThorOsLights
import fi.voima.thor.panel.service.ThorOsPowerControls
import fi.voima.thor.panel.ui.PanelDialog
import fi.voima.thor.panel.ui.ThorPanelScreen
import fi.voima.thor.ui.screens.HomeScreen
import fi.voima.thor.ui.theme.VoimaTheme
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What a Thor with LineageOS shows. With VOIMA_SHOTS it also saves the pictures. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w468dp-h538dp-xhdpi")
class LineagePanelRenderTest {
    @get:Rule(order = 0) val onLineage = OnLineage()
    @get:Rule(order = 1) internal val hal = FakeHal()
    @get:Rule(order = 2) val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob())
    private val power = ThorOsPowerControls(scope) {}
    private val lights = ThorOsLights(scope)

    @Before fun controls() {
        hal.fanMode = 5
        hal.fanSpeed = 50
        power.start()
        lights.start()
        power.refreshPanel()
        lights.refresh()
        waitUntil("the first readings") { power.fanSpeed.value == 50 && power.fanMode.value == 6 && lights.state.value.selectedId != null }
    }

    @After fun tearDown() {
        power.stop()
        lights.stop()
        scope.cancel()
        PowerPanelContract.delegate = null
        LightsPanelContract.delegate = null
    }

    private fun panel(name: String, dialog: PanelDialog? = null) {
        val runtime = PanelRuntime.get(ctx)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            val state by runtime.uiState.collectAsState()
            ThorPanelScreen(state = state.copy(activeTab = 1, activeDialog = dialog), callbacks = runtime.callbacks)
        }
        save(name)
    }

    private fun save(name: String) {
        rule.mainClock.advanceTimeBy(1500); rule.waitForIdle(); rule.mainClock.advanceTimeBy(500)
        val dir = System.getenv("VOIMA_SHOTS") ?: return
        val root = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File(dir, "panel").apply { mkdirs() }.resolve("lineage_$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun tiles() {
        panel("tiles")
        for (missing in listOf("Touch lock", "Manage sleep", "Direct Power Supply")) rule.onNodeWithText(missing).assertDoesNotExist()
    }

    @Test fun fan() {
        panel("fan", PanelDialog.FanControl)
        rule.onNodeWithText("Quiet Mode").assertIsDisplayed()
        rule.onNodeWithText("Off").assertDoesNotExist()
    }

    @Test fun performance() {
        panel("performance", PanelDialog.PerformanceMode)
        rule.onNodeWithText("Battery").assertIsDisplayed()
    }

    @Test fun lights() {
        panel("lights", PanelDialog.Lights)
        rule.onNodeWithText("Green").assertIsDisplayed()
        rule.onNodeWithText("Open Lights on top screen").assertDoesNotExist()
    }

    @Test @Config(sdk = [33], qualifiers = "+zh-rCN") fun fanChinese() = panel("fan_zh", PanelDialog.FanControl)

    @Test @Config(sdk = [33], qualifiers = "w832dp-h468dp-land-xhdpi") fun home() {
        rule.mainClock.autoAdvance = false
        rule.setContent { VoimaTheme { Column { HomeScreen(VoimaCore.get(ctx)) {} } } }
        save("home")
        rule.onNodeWithText("Power mode").assertDoesNotExist()
        rule.onNodeWithText("Fan").assertDoesNotExist()
    }
}
