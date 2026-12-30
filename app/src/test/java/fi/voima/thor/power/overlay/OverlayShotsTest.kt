package fi.voima.thor.power.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import fi.voima.thor.R
import fi.voima.thor.power.device.MemInfo
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.power.store.OverlayElement
import fi.voima.thor.power.store.OverlayLayout
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.ui.theme.VoimaTheme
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
 * The overlay and quick menu over a stand-in game frame at the Thor's top-screen size (1920x1080 px, 369 dpi), to PNGs.
 * Skipped unless VOIMA_SHOTS names an output directory.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-369dpi")
class OverlayShotsTest {
    private val game = Brush.linearGradient(listOf(Color(0xFF2E4A3A), Color(0xFF8FA6B8), Color(0xFF1C1F2A)))

    private val input = OverlayInput(
        sample = PowerSample(
            cpuMhz = mapOf(0 to 1804, 7 to 2803), gpuMhz = 492, gpuBusy = 71, cpuC = 77, gpuC = 68,
            watts = 8.6, fps = 54.0, coreBusy = mapOf(0 to 35, 7 to 80), ram = MemInfo(16_000_000, 7_400_000),
            chargeUah = 3_900_000, voltageMv = 4100,
        ),
        auto = autoStatus(),
        tables = null,
        fps = List(100) { 60.0 - (it % 7) - if (it % 23 == 0) 9 else 0 },
        averageDrawW = 8.2,
        sinceMs = 1_874_000,
    )

    private fun shoot(name: String, content: @Composable () -> Unit) {
        val out = System.getenv("VOIMA_SHOTS")
        assumeTrue(out != null)
        fi.voima.thor.ShotTheme.apply()
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.setContent { VoimaTheme { Box(Modifier.fillMaxSize().background(game)) { content() } } }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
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

    private fun overlay(name: String, elements: Set<OverlayElement>, style: OverlayStyle) = shoot(name) {
        OverlayPanel(OverlayContent.cells(elements, input), style, Modifier.padding(24.dp))
    }

    private val defaults = PowerSettings().overlayElements

    @Test fun oneLine() = overlay("overlay_one_line", defaults, OverlayStyle(OverlayLayout.ONE_LINE))
    @Test fun block() = overlay("overlay_block", defaults, OverlayStyle(OverlayLayout.BLOCK))
    @Test fun blockEverything() = overlay("overlay_block_all", OverlayElement.entries.toSet(), OverlayStyle(OverlayLayout.BLOCK))
    @Test fun oneLineEverythingSmall() =
        overlay("overlay_one_line_all_80", OverlayElement.entries.toSet(), OverlayStyle(OverlayLayout.ONE_LINE, 80, 60))
    @Test fun blockLarge() = overlay("overlay_block_150", defaults, OverlayStyle(OverlayLayout.BLOCK, 150, 100))

    @Test fun banner() = shoot("banner") {
        Box(Modifier.fillMaxSize().padding(top = 24.dp), contentAlignment = Alignment.TopCenter) {
            BannerView("Hades · Auto Half (60) · Fan Sport")
        }
    }

    @Test fun noticeLong() = shoot("notice_long") {
        Box(Modifier.fillMaxSize().padding(top = 24.dp), contentAlignment = Alignment.TopCenter) {
            NoticeView("Couldn’t save the clip: Voimathor has no root access, so it can’t write to the recordings folder")
        }
    }

    @Test fun noticeHome() = homeAgain("notice_home")
    @Test @Config(qualifiers = "+zh-rCN") fun noticeHomeChinese() = homeAgain("notice_home_zh")

    private fun homeAgain(name: String) = shoot(name) {
        Box(Modifier.fillMaxSize().padding(top = 24.dp), contentAlignment = Alignment.TopCenter) {
            NoticeView(stringResource(R.string.press_home_again))
        }
    }

    @Test fun quickMenu() = quickMenuShot("quick_menu", PowerSettings(perGame = true))

    @Test fun quickMenuPerGameAfter() = quickMenuShot(
        "quick_menu_per_game_after",
        PowerSettings(
            perGame = true,
            games = mapOf(
                GAME to fi.voima.thor.power.store.GameSettings(
                    GAME,
                    mode = fi.voima.thor.power.store.GameMode.Of(fi.voima.thor.power.device.PowerMode.AUTO),
                    fan = fi.voima.thor.power.device.FanMode.PERFORMANCE,
                    share = fi.voima.thor.power.store.FrameShare.HALF,
                ),
            ),
        ),
    )

    @Test fun quickMenuOffBefore() = quickMenuShot("quick_menu_off_before", PowerSettings(perGame = false))

    @Test fun quickMenuOffAfter() = quickMenuShot(
        "quick_menu_off_after",
        PowerSettings(
            perGame = false,
            mode = fi.voima.thor.power.device.PowerMode.AUTO,
            fanMode = fi.voima.thor.power.device.FanMode.PERFORMANCE,
            frameShare = fi.voima.thor.power.store.FrameShare.HALF,
        ),
    )

    private fun quickMenuShot(name: String, settings: PowerSettings) = shoot(name) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = WindowSpec.DIM))) {
            QuickMenuPanel("Hades", QuickMenu.rows(settings, GAME, 120), { _, _ -> }, {})
        }
    }
}
