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
open class SetupDualScreenShotTest {
    protected open val suffix = ""
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        ShotTheme.apply()
        LightsUiFakes.install(ctx, started = false, manage = false, setupDone = false)
        fi.voima.thor.panel.host.ReplayPanelContract.delegate = FakeReplayPanel()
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
        runtime.onRequestShowForApp = {}
    }

    @After fun tearDown() {
        LightsUiFakes.uninstall()
        fi.voima.thor.panel.host.ReplayPanelContract.delegate = null
        ReplaySettings.resetForTest()
        VoimaPower.of(ctx).setFanMode(null)
        val runtime = PanelRuntime.get(ctx)
        runtime.setSetupPreviewMode(false)
        runtime.onRequestShowForApp = null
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
        // Voima is still on the way for a while. The opening takes the longest.
        rule.mainClock.advanceTimeBy(3_500)
        rule.waitForIdle()
        val scroll = SemanticsProperties.VerticalScrollAxisRange
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(scroll)).fetchSemanticsNodes().forEach { node ->
            check(node.config[scroll].maxValue() == 0f) { "$name needs vertical scrolling" }
        }
        val root = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File(dir, "$name$suffix.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun advanceFooter() {
        val label = listOf(
            "Let's go",
            "Continue",
            "Turn on replay",
            "Turn on sleep",
            "Start using Voimathor",
        ).first { onScreen(shown(it, ::onScreen)) }
        choose(label)
    }

    private fun onScreen(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun choose(label: String) {
        rule.onAllNodesWithText(shown(label, ::onScreen)).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        settle()
    }

    @Test
    @Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
    open fun permissionsWithOnlyRootGranted() {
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
        choose("Continue")
        choose("Let's go")
        snap("03_access_grant_all", dir)
    }

    /** Edit panel, as setup opens it over the whole top screen. */
    @Test
    @Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
    open fun editPanelFromSetup() {
        val dir = outDir()
        rule.mainClock.autoAdvance = false
        rule.setContent {
            VoimaTheme {
                SetupWizard(
                    core = VoimaCore.get(LocalContext.current),
                    readAccess = { Grant.entries.associateWith { true } },
                    start = {},
                    dualScreenOverride = true,
                    finished = {},
                )
            }
        }
        settle()
        repeat(8) { if (!onScreen(shown("Edit panel", ::onScreen))) advanceFooter() }
        choose("Edit panel")
        snap("06_edit_panel", dir)
    }

    @Test fun renderEveryStepOnBothScreens() {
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

        fun step(number: Int, name: String, variants: (String) -> Unit = {}) {
            val file = "%02d_%s".format(number, name)
            variants(file)
            snap(file, dir)
        }
        step(1, "language"); advanceFooter()
        step(2, "welcome"); advanceFooter()
        step(3, "access"); advanceFooter()
        step(4, "meet_panel"); advanceFooter()
        step(5, "pick_look") {
            snap("${it}_stock_dark", dir)
            rule.onAllNodesWithText("Voimathor").onLast().performSemanticsAction(SemanticsActions.OnClick)
            settle()
        }
        advanceFooter()
        step(6, "your_panel"); advanceFooter()
        step(7, "both_screens") { snap("${it}_off", dir); choose("Keyboard tile"); }
        advanceFooter()
        step(8, "power_fan"); advanceFooter()
        step(9, "lights") { snap("${it}_stock", dir); choose("Ember") }
        advanceFooter()
        step(10, "replay") { choose("Instant replay"); snap("${it}_off", dir); choose("Instant replay") }
        advanceFooter()
        step(11, "sleep") { choose("Manage sleep"); snap("${it}_off", dir); choose("Manage sleep") }
        advanceFooter()
        step(12, "finish")
    }
}

@Config(sdk = [33], qualifiers = "$SHOT_LANGUAGE-w880dp-h920dp-port-xxhdpi")
class SetupDualScreenShotLanguageTest : SetupDualScreenShotTest() {
    override val suffix = "_$SHOT_LANGUAGE"

    // The qualifiers on the tests themselves win over the ones on this class.
    @Test @Config(sdk = [33], qualifiers = "$SHOT_LANGUAGE-w832dp-h420dp-land-xxhdpi")
    override fun permissionsWithOnlyRootGranted() = super.permissionsWithOnlyRootGranted()

    @Test @Config(sdk = [33], qualifiers = "$SHOT_LANGUAGE-w832dp-h420dp-land-xxhdpi")
    override fun editPanelFromSetup() = super.editPanelFromSetup()
}
