package fi.voima.thor.duo

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import fi.voima.thor.panel.controls.TelemetrySnapshot
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.ui.PanelStatusBarState
import fi.voima.thor.ui.theme.VoimaTheme
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Duo test 0.2 screens at the Duo's real sizes (top 832x420 dp, bottom 640x480 dp = 1280x960 at 320 dpi). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-369dpi")
class DuoRenderTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val readings = PanelReadings(
        telemetry = TelemetrySnapshot(
            cpuTempC = 46f,
            cpuCurFreqMhz = 2400f,
            cpuMaxFreqMhz = 2803f,
            gpuCurFreqMhz = 825f,
            gpuMaxFreqMhz = 1150f,
            powerWatts = 5.4f,
            ramUsedGb = 4.2f,
            ramTotalGb = 7.4f,
        ),
        cpu = true,
        gpu = true,
        gpuLoadPercent = 34,
        batteryTempC = 28f,
        refreshRateHz = 120,
        modes = DuoModes(fanMode = 4, performanceMode = 2, chargingSeparation = 0, chargeLimit80 = 1, abxyLayout = 0),
        status = PanelStatusBarState(clockText = "21:04", batteryPercent = 69),
    )

    private val sample = reportText(
        "## Device\nModel: Retroid Pocket Duo\nFirmware: RPDuo_V1.0.0.157_20261114_082914_user\n\n## Screens\nScreen 0 (default): 1920 x 1080, 369 dpi\nScreen 2: 1280 x 960, 320 dpi, 120.0 Hz",
        PanelTrial(opens = 1, asked = 2, shownOn = 2, window = "1280 x 960", taps = 6, tileActions = 3, brightnessOnlyBottom = true),
        SettingsWatchState(tried = true, durationSec = 40, changes = listOf("+8s: system/fan_mode: 4 -> 5")),
        RootProbeState(tried = true, uidZero = true, lines = listOf("$ id", "  uid=0(root)")),
        "s,cpu7 MHz,gpu MHz,screen0 Hz,screen2 Hz\n0,2803,1150,120.0,120.0",
    )

    private fun shot(name: String, content: @Composable () -> Unit) {
        val dir = System.getenv("VOIMA_SHOTS")
        assumeTrue(dir != null)
        rule.mainClock.autoAdvance = false
        rule.setContent(content)
        rule.mainClock.advanceTimeBy(1_500)
        rule.waitForIdle()
        val root = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
        File(dir!!, "duo").apply { mkdirs() }.resolve("$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun pageLight() = shot("page_light") {
        VoimaTheme(dark = false) { DuoPage(sample, panelOpen = true, brightnessOnlyBottom = true) }
    }

    @Test fun pageDark() = shot("page_dark") {
        VoimaTheme(dark = true) { DuoPage(sample, panelOpen = true, brightnessOnlyBottom = true, logMs = 83_000) }
    }

    @Test @Config(qualifiers = "+zh-rCN") fun pageChinese() = shot("page_zh") {
        VoimaTheme(dark = false) { DuoPage(sample, panelOpen = false) }
    }

    @Test @Config(qualifiers = "w640dp-h480dp-land-xhdpi") fun panelSettingsLight() = shot("panel_settings_light") {
        DuoPanelContent(readings, null, 60, 50, themeId = PanelThemeId.VOIMATHOR, style = PanelStyle.VOIMA, initialTab = 1)
    }

    @Test @Config(qualifiers = "w640dp-h480dp-land-xhdpi") fun panelSettingsDark() = shot("panel_settings_dark") {
        DuoPanelContent(readings, 83_000, 60, 50, themeId = PanelThemeId.DARK_OLED, style = PanelStyle.VOIMA, initialTab = 1)
    }

    @Test @Config(qualifiers = "w640dp-h480dp-land-xhdpi") fun panelSettingsAyn() = shot("panel_settings_ayn") {
        DuoPanelContent(readings, null, 60, 50, themeId = PanelThemeId.STOCK_DARK, style = PanelStyle.AYN, initialTab = 1)
    }

    @Test @Config(qualifiers = "w640dp-h480dp-land-xhdpi") fun panelModeLight() = shot("panel_mode_light") {
        DuoPanelContent(readings, null, 60, 50, themeId = PanelThemeId.VOIMATHOR, style = PanelStyle.VOIMA, initialTab = 0)
    }

    @Test @Config(qualifiers = "w640dp-h480dp-land-xhdpi") fun panelModeDark() = shot("panel_mode_dark") {
        DuoPanelContent(readings, null, 60, 50, themeId = PanelThemeId.DARK, style = PanelStyle.VOIMA, initialTab = 0)
    }
}
