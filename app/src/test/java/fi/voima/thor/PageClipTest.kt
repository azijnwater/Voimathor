package fi.voima.thor

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.lights.LightsUiFakes
import fi.voima.thor.panel.ui.WallpaperPreset
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.power.store.FanPoint
import fi.voima.thor.sleep.PrefsSessionStore
import fi.voima.thor.sleep.SleepSession
import fi.voima.thor.sleep.WakeCause
import fi.voima.thor.sleep.WokenBy
import fi.voima.thor.ui.AppNav
import fi.voima.thor.ui.AppRoute
import fi.voima.thor.ui.AppShell
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.power.InteractiveCurveGraph
import fi.voima.thor.ui.rememberAppNav
import fi.voima.thor.ui.screens.HomeLiveStatsSection
import fi.voima.thor.ui.screens.UpdateCard
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaTheme
import fi.voima.thor.update.Release
import fi.voima.thor.update.ReleaseApk
import fi.voima.thor.update.Version
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Frames of the app's pages as they open, one for every frame of the screen, into `$VOIMA_SHOTS/clips/`. Skipped without it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-hdpi")
class PageClipTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val dark = System.getenv("VOIMA_THEME") == "dark"
    private val shots get() = System.getenv("VOIMA_SHOTS")

    @Before fun ready() { assumeTrue(shots != null); LightsUiFakes.install(ctx); rule.mainClock.autoAdvance = false }
    @After fun lightsBack() { if (shots != null) LightsUiFakes.uninstall() }

    private fun film(name: String, frames: Int, act: (Int) -> Unit = {}) {
        val dir = File(shots!!, "clips/$name").apply { mkdirs() }
        val root = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        var spent = 0L
        repeat(frames) { i ->
            rule.runOnUiThread { act(i) }
            Snapshot.sendApplyNotifications()
            repeat(2) { half ->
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

    private fun shell(start: Dest): AppNav {
        lateinit var nav: AppNav
        rule.setContent { VoimaTheme(dark = dark) { nav = rememberAppNav(start); AppShell(VoimaCore.get(ctx), nav = nav, rerunSetup = {}) } }
        rule.mainClock.advanceTimeBy(1500)
        // What a page reads off the main thread is there before the film starts.
        repeat(8) { Thread.sleep(60); rule.waitForIdle(); rule.mainClock.advanceTimeBy(100) }
        return nav
    }

    private fun open(start: Dest, vararg routes: AppRoute, name: String, each: Int = 75) {
        val nav = shell(start)
        film(name, routes.size * each) { i -> if (i % each == 4) nav.go(routes[i / each]) }
    }

    private fun part(name: String, frames: Int, act: (Int) -> Unit = {}, content: @Composable () -> Unit) {
        var shown by mutableStateOf(false)
        rule.setContent {
            VoimaTheme(dark = dark) { Box(Modifier.fillMaxSize().background(Voima.Surface).padding(24.dp), Alignment.Center) { if (shown) content() } }
        }
        film(name, frames) { if (it == 4) shown = true; act(it) }
    }

    @Test fun sections() = open(Dest.HOME, *listOf(Dest.BOTTOM_SCREEN, Dest.POWER, Dest.SHORTCUTS, Dest.CAPTURE, Dest.SLEEP, Dest.LIGHTS, Dest.SYSTEM, Dest.HOME).map { AppRoute(it) }.toTypedArray(), name = "sections", each = 50)

    @Test fun lightsPage() = open(Dest.HOME, AppRoute(Dest.LIGHTS), name = "lightsPage")

    @Test fun empty() {
        open(Dest.LIGHTS, AppRoute(Dest.LIGHTS, "presets"), AppRoute(Dest.POWER, "GAMES"), AppRoute(Dest.SLEEP, "ACTIVITY"), name = "empty", each = 60)
    }

    @Test fun sleepSky() {
        val hour = SleepSession.HOUR_MS
        val woke = System.currentTimeMillis() - 45 * 60_000
        PrefsSessionStore.open(ctx).saveHistory(listOf(SleepSession(woke - 8 * hour, woke, 82, 79, 8 * hour, false, 0, 7 * hour, wokenBy = WokenBy(WakeCause.POWER_BUTTON))))
        val nav = shell(Dest.SLEEP)
        rule.runOnUiThread { nav.go(AppRoute(Dest.SLEEP, "BATTERY")) }
        // The last sleep is at the bottom of the page.
        film("sleepSky", 110) { i ->
            if (i == 14) scrollable()?.let { it(560f) }
        }
    }

    private fun scrollable(): ((Float) -> Unit)? {
        val nodes = rule.onAllNodes(androidx.compose.ui.test.hasScrollAction(), useUnmergedTree = true).fetchSemanticsNodes()
        val node = nodes.maxByOrNull { it.size.height * it.size.width } ?: return null
        val scroll = node.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { null } ?: return null
        return { y -> scroll.action?.invoke(0f, y) }
    }

    @Test fun readings() = part("readings", 80) {
        HomeLiveStatsSection(PowerSample(cpuC = 58, watts = 6.4, fanPercent = 38, batteryPercent = 74)) {}
    }

    @Test fun air() {
        var points by mutableStateOf(listOf(FanPoint(40, 20), FanPoint(60, 35), FanPoint(75, 60), FanPoint(90, 100)))
        part("air", 170, { i -> if (i in 90..110) points = points.toMutableList().also { it[1] = FanPoint(60, 35 + (i - 90) * 2) } }) {
            InteractiveCurveGraph(points, 0, 1, 58, 38, false, true, {}, { _, _, _ -> }, { _, _ -> })
        }
    }

    @Test fun parcel() = part("parcel", 80) {
        Column { UpdateCard(Release(Version(1, 5, 2), ReleaseApk("Voimathor-1.5.2.apk", 1000, null, "u"), notes = "- The panel moves with your finger\n- A sleep shows its hours as stars"), "Later", true, FocusRequester(), {}, {}) }
    }

    @Test fun wallpapers() {
        val dir = File(shots!!, "wallpapers").apply { mkdirs() }
        for (preset in WallpaperPreset.entries) {
            val image = ImageBitmap(1240, 1080)
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(1240f, 1080f)) { with(preset) { draw() } }
            File(dir, "${preset.name.lowercase()}.png").outputStream().use { image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
