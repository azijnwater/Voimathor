package fi.voima.thor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.key.Key
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.priv.Grant
import fi.voima.thor.panel.controls.TelemetrySnapshot
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.panel.ui.PanelStatusBarState
import fi.voima.thor.panel.ui.QuickToggleTileUi
import fi.voima.thor.panel.ui.ThorPanelScreen
import fi.voima.thor.panel.ui.ThorPanelUiState
import fi.voima.thor.panel.ui.TileEditUiState
import fi.voima.thor.ui.setup.SetupWizard
import fi.voima.thor.ui.theme.VoimaTheme
import java.io.File
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders offline before/after verification PNGs of the Dual-Screen Tile Editor:
 * - `top.png`: Display 0 (`w832dp-h420dp-land-xxhdpi`) opened from SetupWizard's "Make it yours" step.
 * - `bottom.png`: Display 4 (`1240×1080`) in `VOIMATHOR` light theme, Page 3 of 3 with 7 tiles + circular `+` slot.
 *
 * Skipped unless `VOIMA_SHOTS` is set in the environment.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DualScreenTileEditorShotTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @After fun tearDown() {
        val runtime = PanelRuntime.get(ctx)
        runtime.setTileEditMode(false)
        runtime.setSetupPreviewMode(false)
        runtime.setLayout(PanelLayout())
        runtime.resetTileOrder()
        runtime.themeId = PanelThemeId.DEFAULT
    }

    private fun outDir(): File {
        val dir = System.getenv("VOIMA_SHOTS")
        assumeTrue(dir != null)
        return File(dir!!).also { it.mkdirs() }
    }

    private fun capture(file: File) {
        val root = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    @Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
    fun renderTopDisplay0TileEditorFromSetupWizard() {
        val dir = outDir()
        val runtime = PanelRuntime.get(ctx)
        runtime.resetTileOrder()
        runtime.setLayout(PanelLayout(columns = 4, rows = 2, toggleNames = true))
        VoimaCore.get(ctx).settings.update { it.copy(onboardingDone = true) }

        rule.mainClock.autoAdvance = false
        rule.setContent {
            VoimaTheme {
                SetupWizard(
                    VoimaCore.get(LocalContext.current),
                    readAccess = { Grant.entries.associateWith { true } },
                    start = {},
                    dualScreenOverride = true,
                ) {}
            }
        }
        fun settle() {
            rule.mainClock.advanceTimeBy(600)
            rule.waitForIdle()
            rule.mainClock.advanceTimeBy(400)
        }
        settle()
        listOf("Let's go", "Continue", "Continue", "Continue", "Got it").forEach { btn ->
            rule.onAllNodesWithText(btn).onFirst().performSemanticsAction(SemanticsActions.OnClick)
            settle()
        }
        rule.onAllNodesWithText("Add or remove tiles").onFirst().performSemanticsAction(SemanticsActions.OnClick)
        settle()
        capture(File(dir, "top.png"))
    }

    @Test
    @Config(sdk = [33], qualifiers = "w620dp-h540dp-land-xhdpi")
    fun renderBottomDisplay4EditModeVoimathorLight() {
        val dir = outDir()
        val all23 = PanelTile.entries.take(23).mapIndexed { i, tile ->
            QuickToggleTileUi(
                tile = tile,
                label = tile.defaultLabel,
                active = i in setOf(17, 19, 21, 22),
            )
        }
        rule.mainClock.autoAdvance = false
        rule.setContent {
            ThorPanelScreen(
                state = ThorPanelUiState(
                    themeId = PanelThemeId.VOIMATHOR,
                    palette = PanelThemes.resolve(PanelThemeId.VOIMATHOR),
                    activeTab = 1,
                    initialQuickTogglePage = 2,
                    layout = PanelLayout(columns = 4, rows = 2, toggleNames = true),
                    quickTiles = all23,
                    refreshRateHz = 60,
                    telemetry = TelemetrySnapshot(
                        fps = 10,
                        cpuTempC = 51f,
                        fanPercent = 0,
                        cpuCurFreqMhz = 2960f,
                        cpuMaxFreqMhz = 3200f,
                        gpuCurFreqMhz = 125f,
                        gpuMaxFreqMhz = 900f,
                        powerWatts = -2.57f,
                        ramUsedGb = 6.82f,
                        ramTotalGb = 12f,
                    ),
                    statusBar = PanelStatusBarState(
                        clockText = "3:57 PM",
                        networkConnected = true,
                        networkRxBytesPerSec = 0.0,
                        wifiConnected = true,
                        wifiLevel = 3,
                        batteryPercent = 89,
                    ),
                    showEditButton = false,
                    tileEdit = TileEditUiState(active = true),
                ),
            )
        }
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(500)
        capture(File(dir, "bottom.png"))
    }
}
