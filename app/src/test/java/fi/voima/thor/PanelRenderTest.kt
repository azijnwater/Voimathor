package fi.voima.thor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.panel.host.HostTileId
import fi.voima.thor.panel.host.HostTileState
import fi.voima.thor.panel.host.HostTilesContract
import fi.voima.thor.panel.host.HostTilesDelegate
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.Readouts
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.ui.ThorPanelScreen
import java.io.File
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the bottom-screen panel ([ThorPanelScreen]) at the Thor's bottom-screen size, 1240 x 1080 px, in several
 * Layout page settings, for reviewing layouts without the device. Skipped unless VOIMA_SHOTS names an output directory.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w620dp-h540dp-land-xhdpi")
class PanelRenderTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val runtime get() = PanelRuntime.get(ctx)

    @After fun reset() {
        HostTilesContract.delegate = null
        runtime.setLayout(PanelLayout())
        runtime.resetTileOrder()
    }

    private fun out(): File {
        val dir = System.getenv("VOIMA_SHOTS")
        assumeTrue(dir != null)
        return File(dir!!, "panel").also { it.mkdirs() }
    }

    private fun render(name: String, tab: Int, layout: PanelLayout = PanelLayout()) {
        val dir = out()
        runtime.setLayout(layout)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            val state by runtime.uiState.collectAsState()
            ThorPanelScreen(
                state = state.copy(activeTab = tab),
                callbacks = runtime.callbacks,
            )
        }
        rule.mainClock.advanceTimeBy(1500); rule.waitForIdle(); rule.mainClock.advanceTimeBy(500)
        val root = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** The eight tiles added for the Thor, first on the panel, with a host that lights two of them. */
    private fun newTilesFirst() {
        val added = listOf(
            PanelTile.REFRESH_RATE, PanelTile.MUTE, PanelTile.NIGHT_LIGHT,
            PanelTile.PERF_OVERLAY, PanelTile.CLOSE_GAME, PanelTile.SWAP_SCREENS,
            PanelTile.FPS_TARGET, PanelTile.WIRELESS_DEBUGGING,
        )
        HostTilesContract.install(object : HostTilesDelegate {
            override val tiles = MutableStateFlow(
                mapOf(
                    HostTileId.MUTE to HostTileState(active = true, label = "Mute"),
                    HostTileId.NIGHT_LIGHT to HostTileState(active = false, label = "Night Light"),
                    HostTileId.PERF_OVERLAY to HostTileState(active = true, label = "Performance Overlay"),
                    HostTileId.CLOSE_GAME to HostTileState(active = false, label = "Close Game"),
                    HostTileId.FPS_TARGET to HostTileState(active = true, label = "60 FPS"),
                    HostTileId.WIRELESS_DEBUGGING to HostTileState(active = false, label = "Wireless Debugging"),
                ),
            )
            override val messages = MutableSharedFlow<String>()
            override fun press(id: HostTileId) = Unit
            override fun refresh() = Unit
        })
        added.forEach { runtime.setTileEnabled(it.key, true) }
        val keys = added.map { it.key }
        val current = runtime.getTileOrderState()
        val reordered = keys + (current.order - keys.toSet())
        runtime.prefs.putString(PanelPrefs.KEY_QUICK_TILE_ORDER, reordered.joinToString(","))
    }

    @Test fun mode() = render("mode", 0)
    @Test fun settings() = render("settings", 1)

    @Test fun modeBrightnessOnly() = render("mode_brightness_only", 0, PanelLayout(displayModes = false, volume = false))
    @Test fun modeNoDisplayModes() = render("mode_sliders_only", 0, PanelLayout(displayModes = false))
    @Test fun modeDisplayModesOnly() = render("mode_modes_only", 0, PanelLayout(brightness = false, volume = false))
    @Test fun noModePage() = render("no_mode_page", 0, PanelLayout(displayModes = false, brightness = false, volume = false))

    @Test fun maxBesideFps() = render("settings_fps_names_4x2", 1, PanelLayout(columns = 9, rows = 9))
    @Test fun maxBesideFpsNoNames() = render("settings_fps_nonames_5x3", 1, PanelLayout(columns = 9, rows = 9, toggleNames = false))
    @Test fun lineReadouts() = render("settings_line_4x3", 1, PanelLayout(columns = 9, rows = 9, readouts = Readouts.LINE))
    @Test fun noFps() = render("settings_nofps_6x2", 1, PanelLayout(columns = 9, rows = 9, fpsCard = false))
    @Test fun noFpsLine() = render("settings_nofps_line_6x3", 1, PanelLayout(columns = 9, rows = 9, fpsCard = false, readouts = Readouts.LINE))
    @Test fun allToggles() = render("settings_all_toggles_6x3", 1, PanelLayout(columns = 9, rows = 9, fpsCard = false, readouts = Readouts.OFF))
    @Test fun allTogglesNoNames() = render("settings_all_nonames_7x4", 1, PanelLayout(columns = 9, rows = 9, fpsCard = false, toggleNames = false, readouts = Readouts.OFF))
    @Test fun sparse() = render("settings_nofps_3x1", 1, PanelLayout(columns = 3, rows = 1, fpsCard = false))

    @Test fun newTiles() {
        newTilesFirst()
        render("settings_new_tiles", 1, PanelLayout(columns = 9, rows = 9, fpsCard = false, readouts = Readouts.LINE))
    }
}
