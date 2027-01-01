package fi.voima.thor.panel.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import fi.voima.thor.panel.controls.TelemetrySnapshot
import fi.voima.thor.panel.edit.PanelEditState
import fi.voima.thor.panel.model.PanelGrid
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemes
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The parts of the panel at the smallest size the editor allows, at the bottom screen's 1240 x 1080 px. With VOIMA_SHOTS
 * the pictures are kept too.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w620dp-h540dp-land-xhdpi")
class PanelSmallestPartsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var state by mutableStateOf(ThorPanelUiState())
    private var open = false
    private var turns = 0L

    private fun show(
        parts: String, style: PanelStyle = PanelStyle.AYN, font: PanelFont = PanelFont.STYLE, fps: Int = 120, badge: String? = null,
        watts: Float = 12.5f,
    ) {
        state = ThorPanelUiState(
            activeTab = PanelGrid.SETTINGS_PAGE,
            layout = PanelLayout().withPages(checkNotNull(PanelGrid.decode("|$parts"))),
            quickTiles = PanelTile.entries.take(12).map { QuickToggleTileUi(it) },
            showSwapScreensButton = true,
            style = style,
            font = font,
            fpsBadge = badge,
            telemetry = TelemetrySnapshot(
                cpuTempC = 43f, fanPercent = 100, cpuCurFreqMhz = 3187f, cpuMaxFreqMhz = 3187f, gpuCurFreqMhz = 1000f,
                gpuMaxFreqMhz = 1000f, powerWatts = watts, ramUsedGb = 11.9f, ramTotalGb = 16f, fps = fps,
            ),
        )
        if (!open) {
            rule.mainClock.autoAdvance = false
            rule.setContent { ThorPanelScreen(state) }
            open = true
        }
        rule.mainClock.advanceTimeBy(1_500)
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(500)
    }

    private fun picture(name: String): Bitmap {
        val root = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { root.draw(Canvas(bmp)) }
        System.getenv("VOIMA_SHOTS")?.let { dir ->
            val out = File(dir, "panel").also { it.mkdirs() }
            File(out, "smallest_$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return bmp
    }

    private val SemanticsNode.place: Rect get() = Rect(positionInWindow, Size(size.width.toFloat(), size.height.toFloat()))

    private fun card(part: PanelPart): Rect = rule.onNodeWithTag("part_" + part.key).fetchSemanticsNode().place

    private fun texts(part: PanelPart): List<Pair<TextLayoutResult, Rect>> = rule.onAllNodes(
        SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and hasAnyAncestor(hasTestTag("part_" + part.key)),
        useUnmergedTree = true,
    ).fetchSemanticsNodes().map { node ->
        val found = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(found)
        found.single() to node.place
    }

    /** Whether a text drawn at [at] misses a part. Its own overflow flags are also set when it only had room to spare. */
    private fun TextLayoutResult.isCut(at: Rect): Boolean = multiParagraph.didExceedMaxLines || multiParagraph.height > at.height + 1 ||
        (0 until lineCount).any { isLineEllipsized(it) || multiParagraph.getLineWidth(it) > at.width + 1 }

    /** The texts of [part] that are cut off or reach past its card. */
    private fun cut(part: PanelPart): List<String> {
        val card = card(part)
        return texts(part).filter { (text, at) ->
            text.isCut(at) || at.left < card.left || at.right > card.right || at.top < card.top || at.bottom > card.bottom
        }.map { "${part.key}: ${it.first.layoutInput.text}" }
    }

    /** The counter is drawn, not a text. It is whole when the card's sides show only the card. */
    private fun counterReachesSides(bmp: Bitmap): Boolean {
        val card = card(PanelPart.FPS)
        val empty = bmp.getPixel(card.center.x.toInt(), card.top.toInt() + 6)
        val rows = (card.top + card.height * 0.3f).toInt()..(card.top + card.height * 0.7f).toInt()
        val left = card.left.toInt()
        val right = card.right.toInt()
        return ((left + 3..left + 8) + (right - 8..right - 3)).any { x -> rows.any { bmp.getPixel(x, it) != empty } }
    }

    @Test fun everyPartIsWholeAtItsSmallest() {
        for (style in PanelStyle.entries) {
            show(ALL, style)
            picture("all_${style.name.lowercase()}")
            assertEquals("$style", emptyList<String>(), PanelPart.entries.flatMap(::cut))
        }
    }

    @Test fun theCounterFitsTwoCells() {
        val out = mutableListOf<String>()
        for (height in listOf(2, 4, 7, 10)) for (style in PanelStyle.entries) for (fps in listOf(60, 120)) for (badge in listOf(null, "FG 2x")) {
            show("fps,4,0,2,$height", style, fps = fps, badge = badge)
            val name = "fps_2x${height}_${style.name.lowercase()}_$fps" + if (badge != null) "_fg" else ""
            if (counterReachesSides(picture(name))) out += name
        }
        assertEquals(emptyList<String>(), out)
    }

    @Test fun theCounterFitsTwoCellsInEveryFont() {
        val out = PanelFont.entries.filter {
            show("fps,4,0,2,7", PanelStyle.VOIMA, it)
            counterReachesSides(picture("fps_font_${it.name.lowercase()}"))
        }
        assertEquals(emptyList<PanelFont>(), out)
    }

    @Test fun noFontBreaksAWordBesideASlider() {
        val broken = PanelFont.entries.flatMap { font ->
            PanelStyle.entries.flatMap { style ->
                show("brightness,0,0,5,6;volume,5,0,5,6", style, font)
                val labels = (texts(PanelPart.BRIGHTNESS) + texts(PanelPart.VOLUME)).map { it.first }
                assertEquals("$font $style", 2, labels.count { it.layoutInput.text.startsWith("Bottom") })
                labels.filter { text ->
                    val shown = text.layoutInput.text
                    (1 until text.lineCount).any { shown[text.getLineStart(it) - 1].isLetter() }
                }.map { "$font $style: ${it.layoutInput.text}" }
            }
        }
        assertEquals(emptyList<String>(), broken.distinct())
    }

    @Test fun thePixelFontBreaksNoLabelThatRobotoKeepsWhole() {
        for (parts in listOf("fps,0,0,4,7;tiles,4,0,6,7", "fps,0,0,4,5;tiles,4,0,6,5;temp,0,5,2,2;fan,2,5,2,2;gauges,4,5,6,2")) {
            for (style in PanelStyle.entries) {
                fun broken(font: PanelFont): Set<String> {
                    show(parts, style, font, watts = 2.55f)
                    picture("${font.name.lowercase()}_${style.name.lowercase()}_${parts.count { it == ';' }}")
                    return PanelPart.entries.filter { it.key + "," in parts }.flatMap(::texts).map { it.first }.filter { text ->
                        val shown = text.layoutInput.text
                        text.multiParagraph.didExceedMaxLines || (0 until text.lineCount).any { text.isLineEllipsized(it) } ||
                            (1 until text.lineCount).any { shown[text.getLineStart(it) - 1].isLetter() }
                    }.map { it.layoutInput.text.text }.toSet()
                }
                assertEquals("$style, $parts", emptySet<String>(), broken(PanelFont.PIXELIFY) - broken(PanelFont.ROBOTO))
            }
        }
    }

    @Test fun theOneLineReadingsKeepRoomBetweenThem() {
        for (width in listOf(6, 8, 10)) for (style in PanelStyle.entries) for (watts in listOf(12.5f, -25.5f)) {
            show("line,0,0,$width,1", style, watts = watts)
            val name = "line_${width}_${style.name.lowercase()}" + if (watts < 0) "_charging" else ""
            picture(name)
            assertEquals(name, emptyList<String>(), cut(PanelPart.LINE))
            val at = texts(PanelPart.LINE).map { it.second }.sortedBy { it.left }
            assertEquals(12, at.size)
            // A reading is a name and its value; the next one starts clearly further away than its own value.
            for (i in 1 until at.size - 1 step 2) {
                val between = at[i + 1].left - at[i].right
                val inside = at[i].left - at[i - 1].right
                assertTrue("$name: $between between readings, $inside inside one", between >= 1.5f * inside && between >= MIN_GAP_PX)
            }
        }
    }

    /** The two layouts from the report. */
    @Test fun theReportedLayouts() {
        for ((i, parts) in listOf(
            "gauges,2,0,8,7;tiles,0,7,10,3;fps,0,0,2,7",
            "brightness,0,1,8,6;tiles,3,7,7,3;volume,0,7,3,3;fps,8,0,2,7;line,0,0,8,1",
        ).withIndex()) for (fps in listOf(60, 120)) {
            show(parts, fps = fps)
            assertTrue("layout $i, $fps", !counterReachesSides(picture("reported_${i + 1}_$fps")))
            if (i == 1) assertEquals(emptyList<String>(), cut(PanelPart.LINE))
        }
    }

    /** Turns the tiles, one to a page, to [page]. */
    private fun turnTo(page: Int, pages: Int, editing: Boolean): Bitmap {
        val tiles = PanelTile.entries.take(pages).map { listOf(it.key) }
        state = state.copy(
            quickTiles = PanelTile.entries.take(pages).map { QuickToggleTileUi(it) },
            tilePages = tiles,
            pageRequest = QuickTogglePageRequest(page, ++turns),
            edit = PanelEditState(active = editing, tilePages = tiles, tilePage = page),
        )
        rule.mainClock.advanceTimeBy(1_500)
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(500)
        return picture("dots_${pages}_${if (editing) "edit" else "panel"}_${page + 1}")
    }

    /**
     * How many pixels the lit dot covers and the middle of it from the card's left. In its strip only that dot has the full
     * accent; the outline of a part in Edit panel has a third of it.
     */
    private fun litDot(bmp: Bitmap): Pair<Int, Float> {
        val card = card(PanelPart.TILES)
        val accent = PanelThemes.STOCK_DARK.accent.toArgb()
        var area = 0
        var across = 0f
        for (y in (card.bottom - card.height * 0.08f).toInt() until card.bottom.toInt()) for (x in card.left.toInt() until card.right.toInt()) {
            val c = bmp.getPixel(x, y)
            if ((Color.blue(c) - Color.green(c)) * 2 <= Color.blue(accent) - Color.green(accent)) continue
            area++
            across += x + 0.5f - card.left
        }
        return area to across / area
    }

    @Test fun theLitPageDotIsWholeOnEveryPage() {
        show("tiles,0,0,2,3")
        val out = mutableListOf<String>()
        for (editing in listOf(false, true)) for (pages in listOf(10, 12)) for (page in 0 until pages) {
            val (area, _) = litDot(turnTo(page, pages, editing))
            if (area !in DOT_AREA) out += "page ${page + 1} of $pages, editing $editing: $area"
        }
        assertEquals(emptyList<String>(), out)
    }

    @Test fun pageDotsThatAllFitStayInPlace() {
        for ((width, pages) in listOf(2 to 5, 3 to 8)) {
            show("tiles,0,0,$width,3")
            for (editing in listOf(false, true)) for (page in 0 until pages) {
                val (area, middle) = litDot(turnTo(page, pages, editing))
                val name = "page ${page + 1} of $pages, editing $editing"
                assertTrue("$name: $area", area in DOT_AREA)
                assertEquals(name, card(PanelPart.TILES).width / 2 + (page - (pages - 1) / 2f) * DOT_STEP_PX, middle, 1.5f)
            }
        }
    }

    private companion object {
        /** A whole dot is 14 px wide, which is 154 pixels, and the next one starts 32 px further. */
        val DOT_AREA = 146..162
        const val DOT_STEP_PX = 32f

        /** Every part at its smallest size, on one page. */
        const val ALL = "fps,0,0,2,2;temp,2,0,2,2;fan,4,0,2,2;brightness,6,0,2,2;volume,8,0,2,2;screens,0,2,5,3;gauges,5,2,3,2;" +
            "tiles,8,2,2,3;line,0,5,6,1"
        const val MIN_GAP_PX = 10f
    }
}
