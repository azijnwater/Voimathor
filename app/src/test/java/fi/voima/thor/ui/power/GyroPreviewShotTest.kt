package fi.voima.thor.ui.power

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import fi.voima.thor.ShotTheme
import fi.voima.thor.power.gyro.GyroConfig
import fi.voima.thor.power.gyro.GyroHoldButton
import fi.voima.thor.power.gyro.GyroMode
import fi.voima.thor.ui.lights.ScreenPreviewScene
import fi.voima.thor.ui.lights.curvedStick
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaTheme
import fi.voima.thor.core.settings.VoimaSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.roundToInt
import kotlin.random.Random

/** Unit tests and 832x420 dp Light/Dark popup renders for Gyro 3D preview (#199) and stick/scene helpers (#200). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-369dpi")
class GyroPreviewShotTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Before fun setup() = ShotTheme.apply()

    @Test fun curvedStickAppliesDeadzoneAndSmoothCurve() {
        assertEquals(0f to 0f, curvedStick(0.05f, 0.05f))
        assertEquals(0f to 0f, curvedStick(0.12f, 0f))
        val (midX, midY) = curvedStick(0.56f, 0f)
        assertTrue("mid tilt should be gentle ($midX)", midX in 0.25f..0.45f)
        assertEquals(0f, midY, 1e-4f)
        val (fullX, _) = curvedStick(1f, 0f)
        assertEquals(1f, fullX, 1e-4f)
    }

    @Test fun wrapDegreesStaysInMinus180To180() {
        assertEquals(0f, wrapDegrees(0f), 1e-4f)
        assertEquals(-170f, wrapDegrees(190f), 1e-4f)
        assertEquals(170f, wrapDegrees(-190f), 1e-4f)
    }

    @Test fun previewSceneSamplesHudAndEnvironmentDistinctly() {
        val hp = ScreenPreviewScene.colourAt(0.12f, 0.10f, 0f)
        val mp = ScreenPreviewScene.colourAt(0.12f, 0.18f, 0f)
        val map = ScreenPreviewScene.colourAt(0.115f, 0.81f, 0f)
        val balloon = ScreenPreviewScene.colourAt(0.79f, 0.36f, 0f)
        val sea = ScreenPreviewScene.colourAt(0.24f, 0.74f, 0f)
        val fire = ScreenPreviewScene.colourAt(0.665f, 0.88f, 0f)
        val pines = ScreenPreviewScene.colourAt(0.945f, 0.80f, 0f)
        assertTrue("health bar should be green at phase 0", hp.g > hp.r && hp.g > hp.b)
        assertTrue("mana bar should be blue/cyan", mp.b > mp.r)
        assertTrue("minimap should be distinct teal", map.g > map.r)
        assertTrue("balloon should be warm ($balloon)", balloon.r > balloon.b + 60)
        assertTrue("sea should be blue ($sea)", sea.b > sea.r + 60)
        assertTrue("fire should be orange ($fire)", fire.r > 200 && fire.r > fire.b + 80)
        assertTrue("pines should be green ($pines)", pines.g > pines.r + 30 && pines.g > pines.b)
    }

    @Test fun gyroPreviewControlsUpdateConfig() {
        var cfg by mutableStateOf(GyroConfig(mode = GyroMode.WHILE_HELD, hold = GyroHoldButton.L2, sensitivity = 5, invertY = false))
        rule.setContent {
            VoimaTheme {
                Box(Modifier.fillMaxSize().background(Voima.Surface)) {
                    GyroPreviewDialog(
                        config = cfg,
                        onChange = { cfg = it },
                        onClose = {},
                        freezeForShot = true,
                    )
                }
            }
        }
        val plus = rule.onAllNodesWithText("+", useUnmergedTree = true)
        assertTrue(plus.fetchSemanticsNodes().isNotEmpty())
        plus[0].performClick()
        rule.waitForIdle()
        assertEquals(6, cfg.sensitivity)

        val invert = rule.onAllNodesWithText("Invert Y-axis", useUnmergedTree = true)
        assertTrue(invert.fetchSemanticsNodes().isNotEmpty())
        invert[0].performClick()
        rule.waitForIdle()
        assertTrue(cfg.invertY)
    }

    /** The range has to look right wherever the player turns, also straight up and down. */
    @Test fun gyroRangeAllRoundShot() {
        val shots = System.getenv("VOIMA_SHOTS")
        assumeTrue(shots != null)
        val range = GyroRange(800f, 450f, 1.5f, rule.activity.resources)
        val views = listOf(0f to 0f, -70f to 0f, 75f to 5f, 180f to 0f, -25f to -45f, 40f to 50f)
        val sheet = Bitmap.createBitmap(1600, 1350, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        views.forEachIndexed { i, (yaw, pitch) ->
            canvas.save()
            canvas.translate(800f * (i % 2), 450f * (i / 2))
            canvas.clipRect(0f, 0f, 800f, 450f)
            range.draw(canvas, yaw, pitch, 1f, GyroArchery())
            canvas.restore()
        }
        val dir = File(shots!!).also { it.mkdirs() }
        File(dir, "199-gyro-range.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** The moments of a shot at full size, and a sheet of the frames from the pull to the next arrow and the flap for a bullseye. */
    @Test fun archeryMomentsShot() {
        val shots = System.getenv("VOIMA_SHOTS")
        assumeTrue(shots != null)
        val range = GyroRange(1260f, 708f, 2.3f, rule.activity.resources)
        val archer = Archer(GyroArchery(Random(4)))
        val game = archer.game
        val dir = File(shots!!).also { it.mkdirs() }
        val view = Bitmap.createBitmap(1260, 708, Bitmap.Config.ARGB_8888)
        val sheet = Bitmap.createBitmap(5 * 420, 7 * 236, Bitmap.Config.ARGB_8888)
        var cell = -1
        // Every frame is drawn, because the bow swings on from one to the next.
        fun play(time: Float, every: Int = 0) = repeat((time * 60f).roundToInt()) { i ->
            archer.frame()
            range.draw(Canvas(view), archer.yaw, archer.pitch, archer.seconds, game)
            if (every > 0 && i % every == 0) {
                cell++
                val x = cell % 5 * 420
                val y = cell / 5 * 236
                Canvas(sheet).drawBitmap(view, null, Rect(x, y, x + 420, y + 236), Paint(Paint.FILTER_BITMAP_FLAG))
            }
        }
        fun shot(name: String, of: Bitmap = view) = File(dir, "archery-$name.png").outputStream().use { of.compress(Bitmap.CompressFormat.PNG, 100, it) }
        play(0.5f)
        shot("1-idle")
        archer.aimAt(archer.standing().first { it.worth == 2 })
        play(0.6f)
        shot("2-aiming")
        game.pull(); play(0.13f, every = 1)
        shot("3-half-drawn")
        play(0.5f, every = 6)
        shot("4-fully-drawn")
        game.release(); play(0.034f, every = 1)
        shot("5-released")
        play(0.18f, every = 1)
        shot("6-reloaded")
        play(0.10f, every = 3)
        shot("7-hit")
        play(0.30f, every = 3)
        shot("8-falling")
        play(0.4f)
        shot("motion", sheet)
    }

    @Test fun gyroPreviewPopupShot() = popup("199-gyro-preview") {}

    @Test @Config(qualifiers = "zh-rCN-w832dp-h420dp-land-369dpi")
    fun archeryInChineseShot() = popup("199-archery-zh") {}

    @Test fun archeryRoundOverShot() = popup("199-archery-over") { Archer(it).playRound(aside = 0.5f) }

    @Test fun archeryNewBestShot() = popup("199-archery-new-best", best = 0) { Archer(it).playRound() }

    private fun popup(name: String, best: Int = 640, prepare: (GyroArchery) -> Unit) {
        val shots = System.getenv("VOIMA_SHOTS")
        assumeTrue(shots != null)
        VoimaSettings.get(rule.activity).update { it.copy(archeryRecord = best) }
        rule.mainClock.autoAdvance = false
        rule.setContent {
            VoimaTheme {
                Box(Modifier.fillMaxSize().background(Voima.Surface)) {
                    GyroPreviewDialog(
                        config = GyroConfig(mode = GyroMode.WHILE_HELD, hold = GyroHoldButton.L2, sensitivity = 6, invertY = false),
                        onChange = {},
                        onClose = {},
                        initialYawDeg = 8f,
                        initialPitchDeg = 4f,
                        freezeForShot = true,
                        prepare = prepare,
                    )
                }
            }
        }
        repeat(4) { rule.mainClock.advanceTimeBy(16) }
        val theme = if (System.getenv("VOIMA_THEME") == "dark") "dark" else "light"
        val dir = File(shots!!).also { it.mkdirs() }
        val root = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        root.draw(canvas)
        val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
        val views = wm.javaClass.getDeclaredField("mViews").apply { isAccessible = true }.get(wm) as List<*>
        val dialogs = views.filterIsInstance<android.view.View>().filter { it !== root && it.isShown }
        if (dialogs.isNotEmpty()) {
            canvas.drawColor(Color.argb(140, 0, 0, 0))
            dialogs.forEach { v ->
                val dx = ((root.width - v.width) / 2f).coerceAtLeast(0f)
                val dy = ((root.height - v.height) / 2f).coerceAtLeast(0f)
                canvas.save()
                canvas.translate(dx, dy)
                v.draw(canvas)
                canvas.restore()
            }
        }
        File(dir, "$name-$theme.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
