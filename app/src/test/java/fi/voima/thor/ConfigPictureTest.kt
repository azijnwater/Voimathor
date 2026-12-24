package fi.voima.thor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.settings.AppConfigBackup
import fi.voima.thor.core.settings.ConfigImportResult
import fi.voima.thor.panel.host.HostTileId
import fi.voima.thor.panel.host.HostTileState
import fi.voima.thor.panel.host.HostTilesContract
import fi.voima.thor.panel.host.HostTilesDelegate
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.ui.PanelWallpaper
import fi.voima.thor.panel.ui.ThorPanelScreen
import fi.voima.thor.panel.ui.WallpaperPreset
import fi.voima.thor.ui.setup.SealMood
import fi.voima.thor.ui.setup.SetupScene
import fi.voima.thor.ui.setup.drawStill
import fi.voima.thor.ui.setup.drawVoima
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Draws both screens for a shared config, to put on a picture of a Thor. VOIMA_CONFIG names a file with the shared parts
 * (`{"panel": {...}, "power": {...}, "fan": {...}}`) and VOIMA_PICTURE the folder for `panel.png`, `top.png` and
 * `colours.json`; skipped without them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w538dp-h468dp-369dpi")
class ConfigPictureTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun draw() {
        val source = System.getenv("VOIMA_CONFIG")
        assumeTrue(source != null)
        val folder = File(System.getenv("VOIMA_PICTURE")!!)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val parts = JSONObject(File(source!!).readText())
        fi.voima.thor.lights.LightsUiFakes.install(ctx)
        fi.voima.thor.panel.host.ReplayPanelContract.delegate = FakeReplayPanel()
        // Tiles the app itself runs only show once it reports them.
        HostTilesContract.delegate = HostTiles
        // On top of what a new install has, as when a player loads it.
        val config = JSONObject(AppConfigBackup.exportJson(ctx))
        fun take(part: String, section: String = part) =
            parts.optJSONObject(part)?.let { shared -> shared.keys().forEach { config.getJSONObject(section).put(it, shared.get(it)) } }
        take("panel"); take("power"); take("fan", "power")
        config.getJSONObject("power").put("manage", true)
        assertEquals(ConfigImportResult.Success, AppConfigBackup.importJson(ctx, config.toString()))
        // The Performance and Fan tiles then show Voimathor's modes, as on a Thor.
        fi.voima.thor.power.facade.VoimaPower.setupPreview(ctx, true)
        val runtime = PanelRuntime.get(ctx)
        val version = runtime.prefs.getLong(PanelWallpaper.VERSION, 0)
        // Held until the end: the panel then has its wallpaper in the first frame.
        val wallpaper = if (version != 0L) PanelWallpaper.load(ctx, version) else null

        rule.mainClock.autoAdvance = false
        rule.setContent {
            val state by runtime.uiState.collectAsState()
            ThorPanelScreen(
                state = state.copy(
                    activeTab = 1, activeDialog = null, oledPixelShift = false, oledIdleAutoDim = false,
                    telemetry = state.telemetry.copy(
                        cpuTempC = 43f, fanPercent = 20, cpuCurFreqMhz = 3187f, gpuCurFreqMhz = 615f, powerWatts = 2.55f,
                        ramUsedGb = 3.98f, ramTotalGb = 16f, fps = 60,
                        frameTimesMs = if (!runtime.showFrameTimeGraph) emptyList() else listOf(17f, 16f, 16f, 25f, 18f, 16f, 17f, 33f, 16f, 16f, 17f),
                    ),
                    statusBar = state.statusBar.copy(
                        networkConnected = runtime.showNetworkSpeed, networkRxBytesPerSec = 1_234_567.0,
                        bluetoothConnected = true, wifiConnected = true, batteryPercent = 75, batteryMinutes = 425,
                    ),
                ),
                callbacks = runtime.callbacks,
            )
        }
        rule.mainClock.advanceTimeBy(1500); rule.waitForIdle(); rule.mainClock.advanceTimeBy(500)
        val root = rule.activity.window.decorView
        val panel = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { root.draw(Canvas(panel)) }
        save(panel, File(folder, "panel.png"))
        wallpaper?.width

        val palette = runtime.uiState.value.palette
        val dark = palette.primaryBackground.luminance() < 0.2f
        val choices = if (dark) DARK else LIGHT
        save(topScreen(WallpaperPreset.of(version)?.scene ?: choices[runtime.themeId % choices.size]), File(folder, "top.png"))
        fun hex(argb: Int) = "#%06x".format(argb and 0xFFFFFF)
        File(folder, "colours.json").writeText(
            JSONObject().put("dark", dark).put("background", hex(palette.primaryBackground.toArgb())).put("accent", hex(palette.accent.toArgb())).toString(),
        )
    }

    /** The top screen isn't in a config, so Voima has it. */
    private fun topScreen(scene: SetupScene): Bitmap {
        val picture = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(picture.asImageBitmap()), Size(1920f, 1080f)) {
            drawStill(scene)
            drawVoima(if (scene == SetupScene.UNDERWATER) SealMood.PLAYING else SealMood.WAVING, 0.12f, Offset(if (scene == SetupScene.SUNSET) 520f else 960f, 690f), 560f, shadow = scene != SetupScene.UNDERWATER)
        }
        return picture
    }

    private fun save(picture: Bitmap, to: File) = to.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }

    private object HostTiles : HostTilesDelegate {
        override val tiles = MutableStateFlow(
            HostTileId.entries.associateWith { id ->
                if (id == HostTileId.FPS_TARGET) HostTileState(active = true, label = "60 FPS")
                else HostTileState(active = false, label = PanelTile.entries.first { it.key == id.key }.defaultLabel)
            },
        )
        override val messages = emptyFlow<String>()
        override fun press(id: HostTileId) = Unit
        override fun refresh() = Unit
    }

    private companion object {
        val DARK = listOf(SetupScene.NIGHT, SetupScene.GLOW)
        val LIGHT = listOf(SetupScene.COAST, SetupScene.RAINBOW, SetupScene.PEAKS, SetupScene.SUNSET)
    }
}
