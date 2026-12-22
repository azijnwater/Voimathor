package fi.voima.thor.panel.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PanelGridTest {
    private val settings = PanelLayout().parts[PanelGrid.SETTINGS_PAGE]

    private fun PartPage.at(part: PanelPart) = first { it.part == part }

    private fun check(page: PartPage, before: PartPage, what: String) {
        assertEquals("$what keeps every part", before.map { it.part }.toSet(), page.map { it.part }.toSet())
        assertEquals(before.size, page.size)
        assertTrue("$what: no overlap in $page", PanelGrid.isClear(page))
        page.forEach {
            assertTrue("$what: $it on the page", it.x >= 0 && it.y >= 0 && it.right <= PanelGrid.COLUMNS && it.bottom <= PanelGrid.ROWS)
            assertTrue("$what: $it large enough", it.fits)
        }
    }

    @Test fun theFpsCardMovesToTheOtherSideFromAnywhereNearIt() {
        val fps = settings.at(PanelPart.FPS)
        for (x in 4..6) for (y in 0..1) {
            val page = PanelGrid.place(settings, fps.copy(x = x, y = y), fps)!!
            assertEquals("dropped at $x,$y", PlacedPart(PanelPart.FPS, 6, 0, 4, 7), page.at(PanelPart.FPS))
            assertEquals(PlacedPart(PanelPart.TILES, 0, 0, 6, 7), page.at(PanelPart.TILES))
            assertEquals("the readings stay", settings.takeLast(3).toSet(), page.filter { it.y == 7 }.toSet())
        }
    }

    @Test fun pullingAnEdgeMovesTheNeighbourAlongBothWays() {
        val fps = settings.at(PanelPart.FPS)
        val wide = PanelGrid.pulled(fps, PartEdge.RIGHT, 2, 0)
        val page = PanelGrid.stretch(settings, fps, wide, PartEdge.RIGHT)!!
        assertEquals(PlacedPart(PanelPart.TILES, 6, 0, 4, 7), page.at(PanelPart.TILES))
        val back = PanelGrid.stretch(page, wide, fps, PartEdge.RIGHT)!!
        assertEquals(settings.toSet(), back.toSet())
    }

    @Test fun everyMoveAndResizeLeavesAValidPage() {
        val random = Random(7)
        val rounds = 3000
        for (preset in PanelPreset.entries) {
            var pages = preset.layout.parts
            repeat(rounds) { n ->
                if (n % 9 == 0) pages = preset.layout.parts
                val i = random.nextInt(2)
                val page = pages[i]
                val p = page.random(random)
                val next = if (n % 3 > 0) {
                    val to = p.copy(x = random.nextInt(11 - p.w), y = random.nextInt(11 - p.h))
                    PanelGrid.place(page, to, p)
                } else {
                    val edge = PartEdge.entries.random(random)
                    PanelGrid.stretch(page, p, PanelGrid.pulled(p, edge, random.nextInt(-4, 5), random.nextInt(-4, 5)), edge)
                }
                // Pulling an edge stops where no neighbour can give way. A drop always finds a place.
                if (next == null) assertTrue("$preset: no place for $p in $page", n % 3 == 0) else {
                    check(next, page, "$preset $n")
                    pages = pages.toMutableList().also { it[i] = next }
                }
            }
        }
    }

    @Test fun aPartComesBackIntoAFullPageAndGapsClose() {
        val without = settings.filter { it.part != PanelPart.FPS }
        assertTrue(PanelGrid.hasGaps(without))
        val filled = PanelGrid.fillGaps(without)
        check(filled, without, "filling")
        assertTrue(!PanelGrid.hasGaps(filled))
        check(PanelGrid.add(filled, PanelPart.FPS)!!, settings, "adding")
        assertEquals(settings.toSet(), PanelGrid.add(without, PanelPart.FPS)!!.toSet())
    }

    @Test fun pagesSurviveSavingAndBadOnesAreCleaned() {
        for (preset in PanelPreset.entries) assertEquals(preset.layout.parts, PanelGrid.decode(PanelGrid.encode(preset.layout.parts)))
        assertNull(PanelGrid.decode(null))
        assertNull(PanelGrid.decode("fps,0,0,4,7"))
        assertEquals(listOf(emptyList<PlacedPart>(), emptyList()), PanelGrid.decode("|"))
        val cleaned = PanelGrid.decode("gone,0,0,2,2;fps,0,0,4,7;temp,3,6,2,2;fan,9,0,2,2|fps,0,0,4,7;tiles,0,0,1,1;line,0,9,10,1;x")
        assertEquals(listOf(listOf(PanelPart.FPS), listOf(PanelPart.LINE)), cleaned?.map { p -> p.map { it.part } })
    }

    @Test fun olderLayoutsKeepTheirPartsAndTileGrid() {
        for (fps in listOf(true, false)) for (readouts in Readouts.entries) for (names in listOf(true, false)) for (cols in 3..7) {
            val old = PanelLayout(columns = cols, rows = 4, toggleNames = names, fpsCard = fps, readouts = readouts)
            assertTrue(old.parts.all(PanelGrid::isClear))
            val moved = old.withPages(old.parts)
            assertEquals("$old", old.shownColumns to old.namesShown, moved.shownColumns to moved.namesShown)
            assertTrue("$old rows ${old.shownRows} to ${moved.shownRows}", moved.shownRows >= old.shownRows)
            assertEquals("what an older version reads", old.copy(toggleNames = old.namesShown), moved.copy(pages = null))
        }
        assertTrue(!PanelLayout(displayModes = false, brightness = false, volume = false).modePageShown)
    }

    @Test fun aWiderTileBoxHoldsMoreTilesOfTheSameSize() {
        val l = PanelLayout()
        val wide = l.withPages(listOf(l.parts[0], listOf(PlacedPart(PanelPart.TILES, 0, 0, 10, 7))))
        assertEquals(6 to 2, wide.shownColumns to wide.shownRows)
        val small = l.withPages(listOf(l.parts[0], listOf(PlacedPart(PanelPart.TILES, 0, 0, 3, 3))))
        assertEquals(2 to 1, small.shownColumns to small.shownRows)
        assertNotNull(small.placed(PanelPart.TILES))
        assertTrue(!small.fpsCard)
    }
}
