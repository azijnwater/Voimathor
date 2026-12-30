package fi.voima.thor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.DeviceProfile
import fi.voima.thor.core.Feature
import fi.voima.thor.core.Thor
import fi.voima.thor.core.ThorModel
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.priv.Grant
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.panel.model.PanelPreset
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.ui.ThorPanelScreen
import fi.voima.thor.ui.AppShell
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.setup.SetupWizard
import fi.voima.thor.ui.setup.seedStarterPanelIfFresh
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowBuild
import java.io.File

/** The app and the panel as a Retroid Pocket Duo shows them, at its screens' sizes. With VOIMA_SHOTS set each page is saved too. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-369dpi")
class RetroidDuoUiTest {
    @get:Rule(order = 0) val onADuo = object : ExternalResource() {
        private val own = Thor.builtFor
        override fun before() {
            Thor.builtFor = ThorModel.DUO
            ShadowBuild.setModel("Retroid Pocket Duo")
            ShadowBuild.setSystemOnChipModel(ThorModel.DUO.soc)
        }
        override fun after() { Thor.builtFor = own }
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val runtime get() = PanelRuntime.get(ctx)

    @After fun reset() {
        runtime.setLayout(PanelLayout())
        listOf(TileOrder.KEY_ORDER, TileOrder.KEY_DISABLED).forEach(runtime.prefs::remove)
    }

    private fun settle() { rule.mainClock.advanceTimeBy(1500); rule.waitForIdle(); rule.mainClock.advanceTimeBy(500) }

    private fun show(content: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false
        rule.setContent(content)
        settle()
    }

    private fun tap(text: String) {
        rule.onAllNodesWithText(text).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        settle()
    }

    private fun snap(name: String) {
        val dir = System.getenv("VOIMA_SHOTS")?.let { File(it, "duo").apply { mkdirs() } } ?: return
        val root = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun texts(): List<String> {
        val all = mutableListOf<String>()
        fun walk(node: androidx.compose.ui.semantics.SemanticsNode) {
            node.config.getOrNull(SemanticsProperties.Text)?.forEach { all += it.text }
            node.children.forEach(::walk)
        }
        walk(rule.onRoot(useUnmergedTree = true).fetchSemanticsNode())
        return all
    }

    /** A Duo has no AYN button, stick lights or managed fan, so nothing on its pages may speak of them. */
    private fun saysNothingOfAThor(page: String) {
        snap(page)
        val wrong = texts().filter { text -> listOf("AYN", "Thor", "Stick light", "Fan ").any { it in OWN_NAMES.fold(text) { left, name -> left.replace(name, "") } } }
        assertEquals(page, emptyList<String>(), wrong)
    }

    private fun app(suffix: String = "", bottom: String = "Bottom screen", system: String = "System") {
        VoimaSettings.get(ctx).update { it.copy(advancedSettings = true) }
        seed()
        show { VoimaTheme { AppShell(VoimaCore.get(ctx), start = Dest.HOME) {} } }
        saysNothingOfAThor("home$suffix")
        tap(bottom)
        saysNothingOfAThor("bottom$suffix")
        tap(system)
        saysNothingOfAThor("system$suffix")
        if (suffix.startsWith("_zh")) return
        tap("Device health")
        saysNothingOfAThor("health$suffix")
    }

    @Test fun thePages() = app()
    @Test @Config(sdk = [33], qualifiers = "w832dp-h1500dp-port-369dpi") fun thePagesBelowTheFold() = app("_tall")
    @Test @Config(sdk = [33], qualifiers = "zh-rCN-w832dp-h1500dp-port-369dpi") fun thePagesInChinese() = app("_zh", "下屏", "系统")

    @Test fun theRailHasOnlyWhatTheDuoHas() {
        assertEquals(Dest.entries.filter { it != Dest.LIGHTS }, Dest.shown)
        Thor.builtFor = ThorModel.THOR
        ShadowBuild.setModel("AYN Thor")
        ShadowBuild.setSystemOnChipModel(ThorModel.THOR.soc)
        assertEquals(Dest.entries.toList(), Dest.shown)
        assertEquals(PanelLayout(), PanelLayout().without(DeviceProfile.THOR.missingParts))
    }

    @Test fun setupAsksOnlyWhatTheDuoHas() {
        show { VoimaTheme { SetupWizard(VoimaCore.get(ctx), { Grant.entries.associateWith { true } }, {}) {} } }
        val seen = mutableListOf<String>()
        for (next in listOf("Continue", "Let's go", "Continue", "Continue", "Continue", "Continue")) {
            saysNothingOfAThor("setup_${seen.size + 1}")
            seen += next
            tap(next)
        }
        saysNothingOfAThor("setup_${seen.size + 1}")
        assertTrue(texts().toString(), "Open the panel" in texts())
    }

    @Test fun onAnotherDeviceTheBuildSaysWhatItIsFor() {
        ShadowBuild.setModel("Retroid Pocket Duo Lite")
        show { VoimaTheme { SetupWizard(VoimaCore.get(ctx)) {} } }
        assertTrue("This is the test version for the Retroid Pocket Duo" in texts())
        snap("not_a_duo")
    }

    @Test fun noLayoutBringsTheMissingPartsBack() {
        for (layout in PanelPreset.entries.map { it.layout } + PanelLayout()) {
            runtime.setLayout(layout)
            assertFalse(PanelPart.FAN in runtime.layout.value)
            assertFalse(PanelPart.SCREENS in runtime.layout.value)
            assertTrue(PanelPart.BRIGHTNESS in runtime.layout.value && PanelPart.VOLUME in runtime.layout.value)
        }
        for (preset in PanelPreset.entries) assertFalse(PanelPart.FAN in preset.over(PanelLayout()))
    }

    @Test fun nothingOfTheThorsCanBeTurnedOnFromSavedSettings() {
        runtime.replaceStockPreferred = true
        assertFalse(runtime.replaceStockPreferred)
        assertFalse(runtime.takesOverStock)
        for (off in listOf(Feature.POWER, Feature.LIGHTS, Feature.REPLAY, Feature.STOCK_TAKEOVER)) {
            assertFalse("$off must stay off on Duo", Thor.has(off))
        }
    }

    private fun seed() {
        listOf(TileOrder.KEY_ORDER, TileOrder.KEY_DISABLED).forEach(runtime.prefs::remove)
        VoimaCore.get(ctx).settings.update { it.copy(onboardingDone = false) }
        assertTrue(seedStarterPanelIfFresh(ctx, VoimaCore.get(ctx), runtime))
        VoimaCore.get(ctx).settings.update { it.copy(onboardingDone = true) }
        runtime.setLayout(PanelLayout())
    }

    private fun panel(name: String, tab: Int) {
        seed()
        show {
            val state by runtime.uiState.collectAsState()
            ThorPanelScreen(
                state = state.copy(
                    activeTab = tab,
                    telemetry = state.telemetry.copy(
                        cpuTempC = 51f, cpuCurFreqMhz = 2803f, gpuCurFreqMhz = 615f, powerWatts = 4.2f, ramUsedGb = 3.9f, ramTotalGb = 7.4f, fps = 60,
                    ),
                ),
                callbacks = runtime.callbacks,
            )
        }
        saysNothingOfAThor(name)
    }

    @Test @Config(sdk = [33], qualifiers = "w640dp-h480dp-land-xhdpi") fun thePanelsTiles() = panel("panel_tiles", 1)
    @Test @Config(sdk = [33], qualifiers = "w640dp-h480dp-land-xhdpi") fun thePanelsSliders() = panel("panel_sliders", 0)
    @Test @Config(sdk = [33], qualifiers = "zh-rCN-w640dp-h480dp-land-xhdpi") fun thePanelInChinese() = panel("panel_tiles_zh", 1)

    private companion object {
        /** The panel's style keeps its name everywhere. */
        val OWN_NAMES = listOf("Voimathor", "AYN Style", "AYN 样式")
    }
}
