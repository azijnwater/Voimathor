package fi.voima.thor

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.panel.ui.PanelViewport
import fi.voima.thor.panel.ui.PanelWallpaper
import fi.voima.thor.panel.ui.SetupCompanionKind
import fi.voima.thor.panel.ui.SetupCompanionState
import fi.voima.thor.panel.ui.ThorPanelScreen
import fi.voima.thor.panel.ui.WallpaperPreset
import fi.voima.thor.ui.setup.SealFlight
import fi.voima.thor.ui.setup.SealStage
import fi.voima.thor.ui.setup.SetupCompanionScreen
import fi.voima.thor.ui.setup.SetupScene
import fi.voima.thor.ui.setup.SetupScenery
import fi.voima.thor.ui.setup.SetupTraveller
import fi.voima.thor.ui.setup.SetupWake
import fi.voima.thor.ui.setup.rememberSceneChange
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Frames of the moving places, one for every frame of the screen, into `$VOIMA_SHOTS/clips/`. Skipped without it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EffectClipTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** [act] gets the time in steps of two frames, and is called for every frame. */
    private fun film(name: String, frames: Int, act: (Float) -> Unit) {
        val dir = File(System.getenv("VOIMA_SHOTS")!!, "clips/$name").apply { mkdirs() }
        val root = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        var spent = 0L
        repeat(frames) { i ->
            repeat(2) { half ->
                act(i + half / 2f)
                Snapshot.sendApplyNotifications()
                rule.mainClock.advanceTimeByFrame()
                rule.runOnUiThread {
                    val start = System.nanoTime()
                    root.draw(android.graphics.Canvas(bmp))
                    spent += System.nanoTime() - start
                }
                File(dir, "%04d.jpg".format(2 * i + half)).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 94, it) }
            }
        }
        File(dir, "draw.txt").writeText("%.2f ms a frame in software, ${root.width}x${root.height}".format(spent / 1e6 / (2 * frames)))
    }

    private fun companion(first: SetupCompanionState): (SetupCompanionState) -> Unit {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        var state by mutableStateOf(first)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            VoimaTheme(dark = false) { PanelViewport(PanelThemes.STOCK_DARK) { SetupCompanionScreen(state) } }
        }
        rule.mainClock.advanceTimeBy(1600)
        return { state = it }
    }

    @Test @Config(sdk = [33], qualifiers = "w744dp-h648dp-land-mdpi")
    fun sky() {
        fun lights(left: Long, right: Long, label: String) = SetupCompanionState(
            active = true, kind = SetupCompanionKind.LIGHTS, stepIndex = 8, stepCount = 12,
            stickLeftArgb = left.toInt(), stickRightArgb = right.toInt(), stickLabel = label,
        )
        val show = companion(lights(0xFF00E6FF, 0xFF4060FF, "Thor blue"))
        film("sky", 240) {
            if (it == 62f) show(lights(0xFFFF5A00, 0xFFFF1E00, "Ember"))
            if (it == 140f) show(lights(0xFF30FF70, 0xFFB040FF, "My colors"))
        }
    }

    @Test @Config(sdk = [33], qualifiers = "w744dp-h648dp-land-mdpi")
    fun touch() {
        val coast = SetupCompanionState(active = true, kind = SetupCompanionKind.WELCOME, stepIndex = 1, stepCount = 12)
        val show = companion(coast)
        val input = rule.onRoot()
        fun at(x: Float, y: Float, act: androidx.compose.ui.test.TouchInjectionScope.(Offset) -> Unit) =
            input.performTouchInput { act(Offset(x * width, y * height)) }
        fun tap(x: Float, y: Float) = at(x, y) { down(it); up() }
        fun drag(i: Float, first: Int, last: Int, from: Offset, to: Offset) {
            if (i < first || i > last) return
            val k = (i - first) / (last - first)
            at(from.x + (to.x - from.x) * k, from.y + (to.y - from.y) * k) { p -> if (i == first.toFloat()) down(p) else moveTo(p); if (i == last.toFloat()) up() }
        }
        film("touch", 235) {
            if (it == 15f) tap(0.30f, 0.93f)
            if (it == 38f) tap(0.70f, 0.95f)
            drag(it, 62, 90, Offset(0.10f, 0.96f), Offset(0.92f, 0.92f))
            if (it == 118f) show(coast.copy(kind = SetupCompanionKind.REPLAY, stepIndex = 9, replayEnabled = true, replayLengthLabel = "1 min"))
            if (it == 160f) tap(0.5f, 0.93f)
            drag(it, 182, 210, Offset(0.92f, 0.95f), Offset(0.12f, 0.91f))
        }
    }

    @Test @Config(sdk = [33], qualifiers = "w832dp-h468dp-land-hdpi")
    fun leap() {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        var scene by mutableStateOf(SetupScene.CLOUDS)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                val change = rememberSceneChange(scene, scene.ordinal)
                val flights = remember { arrayOfNulls<SealFlight>(1) }
                val flight = remember(change) { SealFlight(change, flights[0], lands = false).also { flights[0] = it } }
                LaunchedEffect(flight) { if (change.from == null) flight.finish() else flight.run() }
                SetupScenery(change, false, Modifier.fillMaxSize())
                SetupWake(flight, Modifier.fillMaxSize())
                SetupTraveller(flight, Modifier.fillMaxSize())
            }
        }
        rule.mainClock.advanceTimeBy(600)
        film("leap", 150) {
            if (it == 12f) scene = SetupScene.COAST
            if (it == 84f) scene = SetupScene.UNDERWATER
        }
    }

    /** One place on the top screen as setup has it, with something picked right away. */
    private fun place(scene: SetupScene, name: String, frames: Int = 170) {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        rule.mainClock.autoAdvance = false
        rule.setContent { SetupScenery(rememberSceneChange(scene, scene.ordinal), false, Modifier.fillMaxSize()) }
        rule.mainClock.advanceTimeBy(700)
        film(name, frames) { if (it == 12f) SealStage.picks++ }
    }

    @Test @Config(sdk = [33], qualifiers = TOP) fun whale() = place(SetupScene.FLOES, "whale")
    @Test @Config(sdk = [33], qualifiers = TOP) fun snow() = place(SetupScene.SNOWFALL, "snow")
    @Test @Config(sdk = [33], qualifiers = TOP) fun deep() = place(SetupScene.UNDERWATER, "deep")
    @Test @Config(sdk = [33], qualifiers = TOP) fun stars() = place(SetupScene.NIGHT, "stars", 220)
    @Test @Config(sdk = [33], qualifiers = TOP) fun clouds() = place(SetupScene.CLOUDS, "clouds")
    @Test @Config(sdk = [33], qualifiers = TOP) fun coast() = place(SetupScene.COAST, "coast")
    @Test @Config(sdk = [33], qualifiers = TOP) fun peaks() = place(SetupScene.PEAKS, "peaks")
    @Test @Config(sdk = [33], qualifiers = TOP) fun rainbow() = place(SetupScene.RAINBOW, "rainbow")
    @Test @Config(sdk = [33], qualifiers = TOP) fun wind() = place(SetupScene.WIND, "wind")
    @Test @Config(sdk = [33], qualifiers = TOP) fun sunset() = place(SetupScene.SUNSET, "sunset")
    @Test @Config(sdk = [33], qualifiers = TOP) fun sunrise() = place(SetupScene.SUNRISE, "sunrise")

    @Test @Config(sdk = [33], qualifiers = "w744dp-h648dp-land-mdpi")
    fun poke() {
        companion(SetupCompanionState(active = true, kind = SetupCompanionKind.WELCOME, stepIndex = 1, stepCount = 12))
        film("poke", 200) { if (it in listOf(20f, 80f, 94f, 108f)) rule.onRoot().performTouchInput { val p = Offset(width * 0.5f, height * 0.36f); down(p); up() } }
    }

    /** Voima on each step that has it on the bottom screen, one after the other. */
    @Test @Config(sdk = [33], qualifiers = "w744dp-h648dp-land-mdpi")
    fun dressed() {
        val kinds = listOf(SetupCompanionKind.ACCESS, SetupCompanionKind.REPLAY, SetupCompanionKind.SLEEP, SetupCompanionKind.FINISH)
        fun at(i: Int) = SetupCompanionState(active = true, kind = kinds[i], stepIndex = i, stepCount = 12, replayEnabled = true, sleepEnabled = true, replayLengthLabel = "1 min")
        val show = companion(at(0))
        film("dressed", 240) { if (it > 0 && it % 60 == 0f) show(at((it / 60).toInt())) }
    }

    private fun panel(name: String, frames: Int, act: ClipPanel.(Float) -> Unit) {
        assumeTrue(System.getenv("VOIMA_SHOTS") != null)
        val runtime = PanelRuntime.get(rule.activity)
        val p = ClipPanel(runtime)
        rule.mainClock.autoAdvance = false
        // The panel itself opens in the first frames.
        film(name, frames) { i ->
            if (i == 3f) rule.setContent {
                val state by runtime.uiState.collectAsState()
                ThorPanelScreen(
                    state = state.copy(
                        activeTab = p.tab, telemetry = state.telemetry.copy(cpuTempC = 43f, fanPercent = 55, cpuCurFreqMhz = 3187f, gpuCurFreqMhz = 615f, powerWatts = 2.55f, ramUsedGb = 3.98f, ramTotalGb = 16f, fps = 60),
                        quickTiles = state.quickTiles.map { if (it.tile in p.flipped) it.copy(active = !it.active) else it },
                        topBrightness = p.brightness, displayMode = p.mode, themeId = PanelThemeId.STOCK_DARK, palette = PanelThemes.STOCK_DARK,
                    ),
                    callbacks = runtime.callbacks.copy(
                        onQuickTileClick = { t -> p.flipped = if (t in p.flipped) p.flipped - t else p.flipped + t }, onSelectTab = { p.tab = it },
                        onTopBrightnessChange = { v, _ -> p.brightness = v }, onSelectDisplayMode = { p.mode = it },
                    ),
                )
            }
            p.act(i)
        }
    }

    private class ClipPanel(val runtime: PanelRuntime) {
        var tab by mutableStateOf(1)
        var flipped by mutableStateOf(emptySet<PanelTile>())
        var brightness by mutableStateOf(70)
        var mode by mutableStateOf(0)
    }

    private fun touchAt(x: Float, y: Float, act: androidx.compose.ui.test.TouchInjectionScope.(Offset) -> Unit) =
        rule.onRoot().performTouchInput { act(Offset(x * width, y * height)) }

    private fun drag(i: Float, first: Int, last: Int, from: Offset, to: Offset) {
        if (i < first || i > last) return
        val k = ((i - first) / (last - first)).let { it * it * (3 - 2 * it) }
        touchAt(from.x + (to.x - from.x) * k, from.y + (to.y - from.y) * k) { p -> if (i == first.toFloat()) down(p) else moveTo(p); if (i == last.toFloat()) up() }
    }

    @Test @Config(sdk = [33], qualifiers = "w744dp-h648dp-land-mdpi")
    fun panel() = panel("panel", 230) { i ->
        fun tap(at: Int, x: Float, y: Float) { if (i == at.toFloat()) touchAt(x, y) { down(it) }; if (i == at + 2f) touchAt(x, y) { up() } }
        tap(45, 0.63f, 0.17f); tap(62, 0.76f, 0.38f); tap(79, 0.50f, 0.38f); tap(92, 0.63f, 0.38f)
        if (i == 112f) tab = 0
        drag(i, 136, 166, Offset(0.38f, 0.505f), Offset(0.17f, 0.505f))
        drag(i, 168, 190, Offset(0.17f, 0.505f), Offset(0.42f, 0.505f))
        if (i == 205f) tab = 1
    }

    @Test @Config(sdk = [33], qualifiers = "w744dp-h648dp-land-mdpi")
    fun arrange() = panel("arrange", 150) { i ->
        if (i == 30f) runtime.editor.open()
        drag(i, 50, 82, Offset(0.72f, 0.67f), Offset(0.28f, 0.62f))
        drag(i, 100, 128, Offset(0.15f, 0.30f), Offset(0.75f, 0.35f))
    }

    /** Each wallpaper as it lies behind the cards. */
    @Test @Config(sdk = [33], qualifiers = "w744dp-h648dp-land-mdpi")
    fun wallpaper() {
        val all = WallpaperPreset.entries
        panel("wallpaper", all.size * 12) { i -> if (i % 12 == 0f) PanelWallpaper.pick(rule.activity, runtime.prefs, all[(i / 12).toInt()]); if (i % 12 > 6) Thread.sleep(40) }
    }

    private companion object { const val TOP = "w832dp-h468dp-land-hdpi" }
}
