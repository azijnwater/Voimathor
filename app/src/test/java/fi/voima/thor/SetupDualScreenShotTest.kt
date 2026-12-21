package fi.voima.thor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.priv.Grant
import fi.voima.thor.lights.LightsUiFakes
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.ui.ThorPanelScreen
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.replay.ReplaySettings
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.setup.SetupWizard
import fi.voima.thor.ui.theme.VoimaTheme
import fi.voima.thor.ui.theme.VoimaType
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

/**
 * Renders EVERY setup wizard step as a stacked Dual-Screen Thor Clamshell PNG:
 * Display 0 (`832×420dp`) on top + Display 4 (`500×436dp` scaled 1240×1080 aspect) below,
 * in one image per step into `$VOIMA_SHOTS/`.
 *
 * Skipped unless `VOIMA_SHOTS` is set in the environment.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w880dp-h920dp-port-xxhdpi")
class SetupDualScreenShotTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        ShotTheme.apply()
        LightsUiFakes.install(ctx, started = false, manage = false, setupDone = false)
        ReplaySettings.resetForTest()
        VoimaPower.of(ctx).setFanMode(null)
        val runtime = PanelRuntime.get(ctx)
        runtime.setSetupPreviewMode(false)
        runtime.setLayout(PanelLayout())
        runtime.prefs.remove(TileOrder.KEY_ORDER)
        runtime.prefs.remove(TileOrder.KEY_DISABLED)
        runtime.themeId = PanelThemeId.STOCK_DARK
        runtime.oledPixelShift = true
        runtime.oledIdleAutoDim = false
        runtime.onRequestShowForSetupPreview = { true }
        runtime.onRequestHideAfterSetupPreview = {}
    }

    @After fun tearDown() {
        LightsUiFakes.uninstall()
        ReplaySettings.resetForTest()
        VoimaPower.of(ctx).setFanMode(null)
        val runtime = PanelRuntime.get(ctx)
        runtime.setSetupPreviewMode(false)
        runtime.onRequestShowForSetupPreview = null
        runtime.onRequestHideAfterSetupPreview = null
        runtime.setLayout(PanelLayout())
        runtime.themeId = PanelThemeId.DEFAULT
        runtime.oledPixelShift = true
        runtime.oledIdleAutoDim = false
    }

    private fun outDir(): File {
        val dir = System.getenv("VOIMA_SHOTS")
        assumeTrue(dir != null)
        return File(dir!!).also { it.mkdirs() }
    }

    private fun settle() {
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(400)
    }

    private fun snap(name: String, dir: File) {
        val scroll = SemanticsProperties.VerticalScrollAxisRange
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(scroll)).fetchSemanticsNodes().forEach { node ->
            check(node.config[scroll].maxValue() == 0f) { "$name needs vertical scrolling" }
        }
        val root = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun advanceFooter() {
        val label = listOf(
            "Let's go",
            "Continue",
            "Turn on instant replay",
            "Turn on sleep",
            "Start using Voimathor",
        ).first { t ->
            rule.onAllNodesWithText(t).fetchSemanticsNodes().isNotEmpty()
        }
        choose(label)
    }

    private fun choose(label: String) {
        rule.onAllNodesWithText(label).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        settle()
    }

    @Test
    @Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
    fun permissionsWithOnlyRootGranted() {
        val dir = outDir()
        rule.mainClock.autoAdvance = false
        rule.setContent {
            VoimaTheme {
                SetupWizard(
                    core = VoimaCore.get(LocalContext.current),
                    readAccess = { mapOf(Grant.PSERVER to true) },
                    start = {},
                    dualScreenOverride = true,
                    finished = {},
                )
            }
        }
        settle()
        choose("Let's go")
        snap("02_access_grant_all", dir)
    }

    @Test fun renderAllTenDualScreenSteps() {
        val dir = outDir()
        rule.mainClock.autoAdvance = false
        rule.setContent {
            VoimaTheme {
                val context = LocalContext.current
                val runtime = PanelRuntime.get(context)
                val panelState by runtime.uiState.collectAsState()
                val companionActive by runtime.setupPreviewActive.collectAsState()

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFF151820))
                        .padding(horizontal = 24.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Display 0 — Top Thor Screen (832 x 420 dp)
                    Box(
                        modifier = Modifier
                            .width(832.dp)
                            .height(420.dp)
                            .clip(RoundedCornerShape(18.dp)),
                    ) {
                        SetupWizard(
                            core = VoimaCore.get(context),
                            readAccess = { Grant.entries.associateWith { true } },
                            start = {},
                            exit = null,
                            dualScreenOverride = true,
                            finished = {},
                        )
                    }

                    // Clamshell hinge bar
                    Spacer(Modifier.height(14.dp))
                    Box(
                        modifier = Modifier
                            .width(220.dp)
                            .height(6.dp)
                            .background(Color(0xFF2D3342), RoundedCornerShape(50)),
                    )
                    Spacer(Modifier.height(14.dp))

                    // Display 4 — Bottom Thor Screen (1240:1080 aspect -> 500 x 436 dp)
                    Box(
                        modifier = Modifier
                            .width(500.dp)
                            .height(436.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color(0xFF0A0C10)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (companionActive) {
                            ThorPanelScreen(
                                state = panelState,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Txt(
                                "Display 4 unobstructed (system prompts)",
                                style = VoimaType.Muted.copy(color = Color(0xFF6B7280)),
                            )
                        }
                    }
                }
            }
        }
        settle()

        val names = listOf(
            "01_welcome",
            "02_access",
            "03_meet_panel",
            "04_pick_look",
            "05_customize_tiles",
            "06_cooling",
            "07_lights",
            "08_replay",
            "09_sleep",
            "10_finish",
        )
        names.forEachIndexed { i, name ->
            if (name == "04_pick_look") {
                // Capture default Stock Dark, then switch to Voimathor theme to verify live Display 4 update!
                snap("${name}_stock_dark", dir)
                rule.onAllNodesWithText("Voimathor").onLast().performSemanticsAction(SemanticsActions.OnClick)
                settle()
                snap(name, dir)
            } else if (name == "07_lights") {
                snap("${name}_stock", dir)
                choose("Ember")
                snap(name, dir)
            } else if (name == "08_replay" || name == "09_sleep") {
                val toggle = if (name == "08_replay") "Instant replay" else "Manage sleep"
                choose(toggle)
                snap("${name}_off", dir)
                choose(toggle)
                snap(name, dir)
            } else {
                snap(name, dir)
            }
            if (i < names.lastIndex) {
                advanceFooter()
            }
        }
    }
}
