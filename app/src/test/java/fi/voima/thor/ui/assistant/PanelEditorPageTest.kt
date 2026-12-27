package fi.voima.thor.ui.assistant

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.dual.HostPanelTiles
import fi.voima.thor.panel.host.HostTilesContract
import fi.voima.thor.panel.model.PanelDetail
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.panel.model.PanelPreset
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.PlacedPart
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.ui.EDIT_LAYER_TAG
import fi.voima.thor.panel.ui.QuickToggleTileUi
import fi.voima.thor.panel.ui.ThorPanelScreen
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runners.model.Statement
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Edit panel on both screens: dragging on the panel itself, picking on the page. Runs in LEGACY graphics; see [PanelEditorShotTest] for VOIMA_SHOTS captures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w620dp-h540dp-land-xhdpi")
open class PanelEditorPageTest {
    protected open val requiresShots: Boolean get() = false
    private val composeRule = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val chain: RuleChain = RuleChain
        .outerRule(TestRule { base, _ ->
            object : Statement() {
                override fun evaluate() {
                    if (requiresShots) assumeTrue(System.getenv("VOIMA_SHOTS") != null)
                    base.evaluate()
                }
            }
        })
        .around(object : TestWatcher() {
            override fun finished(description: Description) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
            }
        })
        .around(composeRule)
    protected val rule get() = composeRule

    protected val ctx = ApplicationProvider.getApplicationContext<Context>()
    protected val runtime get() = PanelRuntime.get(ctx)
    protected val layout get() = runtime.layout.value
    protected var closed = 0

    protected fun pages() = runtime.editor.state.value.tilePages

    @Before @After fun fresh() {
        runtime.setEditing(false)
        runtime.onRequestShowForApp = null
        runtime.setLayout(PanelLayout())
        runtime.resetTileOrder()
        runtime.showFrameTimeGraph = true
        runtime.tempFahrenheit = false
        runtime.showLedBrightnessSlider = true
    }

    protected fun panel() {
        runtime.setEditing(true)
        rule.setContent {
            val ui by runtime.uiState.collectAsState()
            ThorPanelScreen(ui, runtime.callbacks)
        }
        rule.waitForIdle()
    }

    protected fun page(both: Boolean = true, tile: String? = null) {
        val panel = PanelSettings(ctx)
        rule.setContent { VoimaTheme {
            Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                PanelEditorPage(panel, panel.snapshot(), tile, bothScreens = both) { closed++ }
            }
        } }
        rule.waitForIdle()
    }

    /** The middle of a cell of the 10 by 10 grid. */
    private fun TouchInjectionScope.cell(x: Float, y: Float) = Offset(width * (x + 0.5f) / 10, height * (y + 0.5f) / 10)

    private fun drag(from: Pair<Float, Float>, to: Pair<Float, Float>, holdMs: Long = 0, release: Boolean = true) {
        rule.onNodeWithTag(EDIT_LAYER_TAG).performTouchInput {
            val a = cell(from.first, from.second)
            val b = cell(to.first, to.second)
            down(a)
            for (i in 1..8) moveTo(a + (b - a) * (i / 8f))
            if (holdMs > 0) advanceEventTime(holdMs)
            if (release) up()
        }
        rule.waitForIdle()
    }

    private fun tap(x: Float, y: Float) {
        rule.onNodeWithTag(EDIT_LAYER_TAG).performTouchInput {
            down(cell(x, y))
            up()
        }
        rule.waitForIdle()
    }

    protected open fun shoot(name: String) {}

    @Test fun draggingTheFpsCardToTheRightMovesTheTilesLeft() {
        panel()
        shoot("1_open")
        drag(1.5f to 3f, 7f to 2.6f, release = false)
        shoot("2_dragging")
        rule.onNodeWithTag(EDIT_LAYER_TAG).performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(PlacedPart(PanelPart.FPS, 6, 0, 4, 7), layout.placed(PanelPart.FPS))
        assertEquals(PlacedPart(PanelPart.TILES, 0, 0, 6, 7), layout.placed(PanelPart.TILES))
        shoot("3_moved")
        rule.onNodeWithText("Undo").performClick()
        rule.waitForIdle()
        assertEquals(PanelLayout(), layout)
    }

    @Test fun aTappedPartResizesByItsSideAndIsDroppedOffOnTheBar() {
        panel()
        tap(1.5f, 3f)
        assertEquals(PanelPart.FPS, runtime.editor.state.value.selected)
        drag(3.48f to 3f, 5.48f to 3f)
        assertEquals(6, layout.placed(PanelPart.FPS)?.w)
        assertEquals(PlacedPart(PanelPart.TILES, 6, 0, 4, 7), layout.placed(PanelPart.TILES))
        shoot("4_wider")
        drag(2f to 3f, 5f to 11.4f)
        assertFalse(PanelPart.FPS in layout)
        assertEquals(null, runtime.editor.state.value.selected)
    }

    @Test fun aHeldPartGoesToTheOtherPageOverTheSideOrTheBar() {
        panel()
        drag(1.5f to 3f, 2f to 11.4f, release = false)
        shoot("8_other_page")
        rule.onNodeWithTag(EDIT_LAYER_TAG).performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(0, layout.pageOf(PanelPart.FPS))
        assertEquals("the panel shows the page it went to", 0, runtime.activeTab.value)
        rule.onNodeWithText("Undo").performClick()
        rule.waitForIdle()
        assertEquals(PanelLayout(), layout)
    }

    @Test fun aSmallPartCanBePickedUpNearItsSide() {
        panel()
        tap(0.9f, 8.5f)
        assertEquals(PanelPart.TEMP, runtime.editor.state.value.selected)
        drag(0.6f to 8.5f, 2.6f to 8.5f)
        assertEquals(2, layout.placed(PanelPart.TEMP)?.w)
        assertEquals(2, layout.placed(PanelPart.TEMP)?.x)
        assertEquals(0, layout.placed(PanelPart.FAN)?.x)
    }

    @Test fun anOpenTileBoxMovesSingleTilesAndAClosedOneMovesWhole() {
        panel()
        val first = pages()[0]
        tap(5f, 1.5f)
        assertEquals(PanelPart.TILES, runtime.editor.state.value.selected)
        shoot("5_tiles")
        drag(4.3f to 1.4f, 9f to 1.4f)
        assertEquals("the first tile went to the end of its row", first[0], pages()[0][3])
        assertEquals(PanelLayout().placed(PanelPart.TILES), layout.placed(PanelPart.TILES))

        rule.onNodeWithContentDescription("Add a tile page").performClick()
        rule.waitForIdle()
        shoot("6_new_page")
        assertTrue(pages().last().isEmpty())
        rule.runOnIdle { runtime.editor.select(null) }
        drag(5f to 1.5f, 1f to 1.5f)
        assertEquals(0, layout.placed(PanelPart.TILES)?.x)
    }

    /** Middle of what [description] names, in px of the edit layer. */
    private fun middle(description: String): Offset {
        val layer = rule.onNodeWithTag(EDIT_LAYER_TAG).fetchSemanticsNode().boundsInRoot
        return rule.onNodeWithContentDescription(description).fetchSemanticsNode().boundsInRoot.center - layer.topLeft
    }

    @Test fun aHeldTileGoesToThePageItIsDroppedOn() {
        panel()
        tap(5f, 1.5f)
        val before = pages()
        fun drop(description: String, shot: String? = null) {
            val to = middle(description)
            rule.onNodeWithTag(EDIT_LAYER_TAG).performTouchInput {
                val from = cell(4.3f, 1.4f)
                down(from)
                for (i in 1..8) moveTo(from + (to - from) * (i / 8f))
            }
            rule.waitForIdle()
            shot?.let(::shoot)
            rule.onNodeWithTag(EDIT_LAYER_TAG).performTouchInput { up() }
            rule.waitForIdle()
        }
        drop("Tile page 2", "9_tile_over_page")
        assertTrue(before[0][0] in pages()[1])
        assertEquals("the panel shows the page it went to", 1, runtime.editor.state.value.tilePage)
        assertEquals("the box stays put", PanelLayout().placed(PanelPart.TILES), layout.placed(PanelPart.TILES))

        rule.onNodeWithContentDescription("Tile page 1").performClick()
        rule.waitForIdle()
        val next = pages()[0][0]
        val count = pages().size
        drop("Add a tile page")
        assertEquals(count + 1, pages().size)
        assertEquals(listOf(next), pages().last())
    }

    @Test fun aTappedTileIsChosenAndAMissBesideThePagesDoesNothing() {
        panel()
        tap(5f, 1.5f)
        tap(4.3f, 1.4f)
        assertEquals(pages()[0][0], runtime.editor.state.value.chosenTile)
        shoot("10_tile_chosen")
        tap(4.3f, 1.4f)
        assertEquals(null, runtime.editor.state.value.chosenTile)
        val beside = middle("Tile page 1").let { it.copy(x = it.x - 60f) }
        rule.onNodeWithTag(EDIT_LAYER_TAG).performTouchInput { down(beside); up() }
        rule.waitForIdle()
        assertEquals("the box is still open", PanelPart.TILES, runtime.editor.state.value.selected)
    }

    @Test fun tilesAndCardsDoNothingWhileEditing() {
        panel()
        val hz = runtime.uiState.value.refreshRateHz
        rule.onNodeWithTag(EDIT_LAYER_TAG).performTouchInput {
            down(cell(5f, 1.5f))
            advanceEventTime(900)
            up()
        }
        rule.waitForIdle()
        assertEquals(null, runtime.uiState.value.activeDialog)
        assertEquals(hz, runtime.uiState.value.refreshRateHz)
    }

    @Test fun bothPagesOpenWhileEditingEvenWithoutParts() {
        runtime.setLayout(PanelLayout(displayModes = false, brightness = false, volume = false))
        panel()
        rule.onNodeWithText("Mode").performClick()
        rule.waitForIdle()
        assertEquals(0, runtime.activeTab.value)
        rule.runOnIdle { runtime.editor.add(PanelPart.VOLUME, 0) }
        assertEquals(0, layout.pageOf(PanelPart.VOLUME))
        rule.runOnIdle { runtime.setEditing(false) }
        assertTrue(layout.modePageShown)
    }

    /** What the app opens, the player closes. */
    @Test fun editingAndLooksOpenThePanelAndLeaveItOpen() {
        var open = false
        runtime.onRequestShowForApp = { open = true }
        runtime.setEditing(true, onPanel = false)
        assertFalse("one screen leaves the panel alone", open)
        runtime.setEditing(false)
        runtime.setEditing(true)
        runtime.setEditing(false)
        assertTrue("still there after editing", open)

        open = false
        var page by mutableStateOf(true)
        rule.setContent { if (page) ShowPanelAlong(runtime, bothScreens = true) }
        rule.waitForIdle()
        assertTrue(open)
        page = false
        rule.waitForIdle()
        assertTrue("still there after the page", open)
    }

    @Test fun aChangeInTheAppOpensThePanelOnThePageWithItsTile() {
        val shows = mutableListOf<Boolean>()
        runtime.onOverlayVisibilityChanged(false)
        runtime.onRequestShowForApp = { shows += it }
        val fan = runtime.uiState.value.tilePagesShown.indexOfFirst { p -> p.any { it.tile == PanelTile.FAN_CONTROL } }
        runtime.showTileForApp(PanelTile.FAN_CONTROL)
        assertEquals(if (fan >= 0) listOf(false) else emptyList<Boolean>(), shows)
        if (fan >= 0) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(fan, runtime.uiState.value.pageRequest?.page)
        }
        runtime.setTileEnabled(PanelTile.FAN_CONTROL.key, false)
        shows.clear()
        runtime.showTileForApp(PanelTile.FAN_CONTROL)
        assertEquals("nothing there to see", emptyList<Boolean>(), shows)
    }

    @Test
    @Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
    fun thePageAddsPartsTilesAndLayouts() {
        page()
        shoot("top_1_open")
        rule.onNodeWithText("Gaming").performClick()
        rule.waitForIdle()
        assertEquals(10, layout.placed(PanelPart.TILES)?.w)
        rule.onNodeWithText("Undo").performClick()
        rule.waitForIdle()
        assertEquals(PanelLayout(), layout)

        rule.runOnIdle { runtime.editor.select(PanelPart.FPS) }
        rule.waitForIdle()
        shoot("top_2_fps")
        rule.onNodeWithText("Frame time graph").performClick()
        rule.waitForIdle()
        assertFalse(runtime.showFrameTimeGraph)
        rule.onNodeWithText("Remove").performClick()
        rule.waitForIdle()
        assertFalse(PanelPart.FPS in layout)
        shoot("top_3_removed")
        rule.onNodeWithText("+ FPS and refresh rate").performClick()
        rule.waitForIdle()
        assertTrue(PanelPart.FPS in layout)
        repeat(3) {
            rule.onNodeWithText("Undo").performClick()
            rule.waitForIdle()
        }
        assertTrue("undo brings the graph back too", runtime.showFrameTimeGraph)

        rule.runOnIdle { runtime.editor.select(PanelPart.TILES) }
        rule.waitForIdle()
        shoot("top_4_tiles")
        val before = pages().flatten().size
        rule.onAllNodesWithText("Swap Screens").onFirst().performClick()
        rule.waitForIdle()
        assertEquals(before + 1, pages().flatten().size)
        assertTrue("swap_screens" in TileOrder.visibleTiles(runtime.getTileOrderState(), dualScreenMode = true))

        // The list stays where it is when its first tile is added.
        rule.onAllNodesWithText("Refresh Rate").onFirst().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Touch Lock").assertIsDisplayed()
        val tile = pages()[0][0]
        rule.runOnIdle { runtime.editor.chooseTile(tile) }
        rule.waitForIdle()
        shoot("top_8_tile_chosen")
        rule.onNodeWithText("2").performClick()
        rule.waitForIdle()
        assertTrue("the page number moves the chosen tile", tile in pages()[1])
        rule.onNodeWithText("Remove").performClick()
        rule.waitForIdle()
        assertFalse("Remove takes the tile, not the box", tile in pages().flatten())
        assertTrue(PanelPart.TILES in layout)
        rule.onNodeWithText("Done").performClick()
        assertEquals(1, closed)
    }

    @Test
    @Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
    fun manageSleepIsOfferedAndCanBeAdded() = offers("Manage sleep", "manage_sleep", "top_9_manage_sleep")

    @Test
    @Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
    fun tailscaleIsOfferedOnceItIsInstalledAndCanBeAdded() {
        shadowOf(ctx.packageManager).installPackage(PackageInfo().apply {
            packageName = "com.tailscale.ipn"
            applicationInfo = ApplicationInfo().apply { packageName = "com.tailscale.ipn" }
        })
        offers("Tailscale", "tailscale", "top_10_tailscale")
    }

    private fun offers(name: String, key: String, shot: String) {
        HostTilesContract.delegate = null
        HostPanelTiles.install(ctx)
        try {
            page()
            rule.runOnIdle { runtime.editor.select(PanelPart.TILES) }
            rule.waitForIdle()
            rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(name))
            rule.waitForIdle()
            shoot(shot)
            rule.onNodeWithText(name).performClick()
            rule.waitForIdle()
            assertTrue(key in pages().flatten())
        } finally {
            HostTilesContract.delegate = null
        }
    }

    @Test
    @Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
    fun extraDimIsOfferedAndCanBeAdded() {
        page()
        rule.runOnIdle { runtime.editor.select(PanelPart.TILES) }
        rule.waitForIdle()
        assertFalse("off by default", "extra_dim" in pages().flatten())
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Extra Dim"))
        rule.waitForIdle()
        shoot("top_9_extra_dim")
        rule.onNodeWithText("Extra Dim").performClick()
        rule.waitForIdle()
        assertTrue("extra_dim" in pages().flatten())
    }

    @Test
    @Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
    fun theLastReadingOfAPartStays() {
        page()
        rule.runOnIdle { runtime.editor.select(PanelPart.GAUGES) }
        rule.waitForIdle()
        for (name in listOf("CPU", "GPU", "Power")) rule.onNodeWithText(name).performClick()
        rule.waitForIdle()
        assertEquals(setOf("cpu", "gpu", "power"), layout.hidden)
        rule.onNodeWithText("RAM").performClick()
        rule.waitForIdle()
        assertTrue(layout.shows(PanelDetail.RAM))
        shoot("top_5_gauges")
    }

    @Test
    @Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
    fun aTileAskedForIsAddedAndShown() {
        page(tile = "swap_screens")
        val s = runtime.editor.state.value
        assertEquals(PanelPart.TILES, s.selected)
        assertTrue("swap_screens" in s.tilePages[s.tilePage])
    }

    @Test
    @Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
    fun withOneScreenThePanelIsOnThePage() {
        page(both = false)
        rule.onNodeWithTag(EDIT_LAYER_TAG, useUnmergedTree = true).assertExists()
        shoot("top_6_one_screen")
    }

    @Test
    @Config(sdk = [33], qualifiers = "w468dp-h540dp-port-xhdpi")
    fun itFitsTheBottomScreen() {
        page(both = false)
        shoot("top_7_compact")
        rule.runOnIdle { runtime.editor.chooseTile(pages()[0][0]) }
        rule.waitForIdle()
        shoot("top_9_compact_tile")
        rule.onNodeWithText("Done").performClick()
        assertEquals(1, closed)
    }

    @Test
    @Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
    fun doneOnThePanelClosesThePage() {
        page()
        rule.onNodeWithText("Undo").assertExists()
        rule.runOnIdle { runtime.callbacks.onEditDone?.invoke() }
        rule.waitForIdle()
        assertEquals(1, closed)
    }
}

/** Native-graphics screenshot pass for the panel editor; runs only when VOIMA_SHOTS is set. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w620dp-h540dp-land-xhdpi")
class PanelEditorShotTest : PanelEditorPageTest() {
    override val requiresShots: Boolean get() = true

    override fun shoot(name: String) {
        val dir = System.getenv("VOIMA_SHOTS") ?: return
        rule.mainClock.advanceTimeBy(800)
        rule.waitForIdle()
        val root = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File(dir, "edit").apply { mkdirs() }.resolve("$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Every layout with the panel in use: nothing may be cut off or lie over something else. */
    @Test fun everyLayoutShowsOnBothPages() {
        var ui by mutableStateOf(runtime.uiState.value.copy(quickTiles = PanelTile.entries.take(12).map { QuickToggleTileUi(it) }, tilePages = null))
        rule.setContent { ThorPanelScreen(ui) }
        for (preset in PanelPreset.entries) for (page in 0..1) {
            ui = ui.copy(layout = preset.layout, activeTab = page)
            rule.waitForIdle()
            if (preset.layout.parts[page].isNotEmpty()) shoot("layout_${preset.name.lowercase()}_$page")
        }
        val small = PanelLayout().withPages(listOf(
            listOf(PlacedPart(PanelPart.SCREENS, 0, 0, 5, 3), PlacedPart(PanelPart.BRIGHTNESS, 5, 0, 2, 10), PlacedPart(PanelPart.VOLUME, 7, 0, 3, 5)),
            listOf(
                PlacedPart(PanelPart.FPS, 0, 0, 3, 2), PlacedPart(PanelPart.TEMP, 3, 0, 2, 2), PlacedPart(PanelPart.FAN, 5, 0, 2, 4),
                PlacedPart(PanelPart.GAUGES, 0, 2, 4, 5), PlacedPart(PanelPart.TILES, 0, 7, 10, 3),
            ),
        ))
        for (page in 0..1) {
            ui = ui.copy(layout = small, activeTab = page)
            shoot("layout_small_$page")
        }
    }

    @Test fun aLowTileBoxKeepsItsPagesClearOfTheTiles() {
        panel()
        rule.runOnIdle {
            runtime.editor.use(PanelPreset.GAMING)
            runtime.editor.select(PanelPart.TILES)
        }
        shoot("7_low_tiles")
    }
}
