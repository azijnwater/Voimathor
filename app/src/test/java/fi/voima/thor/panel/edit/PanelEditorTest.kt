package fi.voima.thor.panel.edit

import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.panel.model.PanelPreset
import fi.voima.thor.panel.model.PartEdge
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.PlacedPart
import fi.voima.thor.panel.model.TileOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelEditorTest {
    private val store = FakeStore()
    private val editor = PanelEditor(store).apply { open() }
    private val state get() = editor.state.value

    private class FakeStore : PanelEditStore {
        override var layout = PanelLayout()
        var tiles = TileOrder.normalize(null, null, null)
        val visible get() = TileOrder.visibleTiles(tiles, dualScreenMode = true)
        override fun tilePages(layout: PanelLayout) = TileOrder.pages(tiles, visible, layout.perPage)
        override fun saveTilePages(pages: List<List<String>>) {
            tiles = TileOrder.withPages(tiles, pages, visible.toSet(), layout.perPage)
        }
        override fun snapshot() = PanelEditSnapshot(layout, tiles, emptyList())
        override fun restore(snapshot: PanelEditSnapshot) {
            layout = snapshot.layout
            tiles = snapshot.tiles
        }
    }

    @Test fun aMoveShowsWhileHeldAndIsSavedOnDrop() {
        editor.startMove(PanelPart.FPS)
        editor.moveTo(1, 6, 0)
        assertEquals(6, state.layout?.placed(PanelPart.FPS)?.x)
        assertEquals("not saved yet", 0, store.layout.placed(PanelPart.FPS)?.x)
        editor.drop()
        assertEquals(6, store.layout.placed(PanelPart.FPS)?.x)
        assertEquals(PanelPart.FPS, state.selected)
        assertFalse(state.busy)
        editor.undo()
        assertEquals(PanelLayout(), store.layout)
        assertFalse(state.canUndo)
    }

    @Test fun aPartGoesToTheOtherPageAndOverTheBarItLeaves() {
        editor.startMove(PanelPart.TEMP)
        editor.moveTo(0, 0, 0)
        editor.drop()
        assertEquals(0, store.layout.pageOf(PanelPart.TEMP))
        editor.startMove(PanelPart.TEMP)
        editor.overBar(true)
        assertFalse(PanelPart.TEMP in state.layout!!)
        editor.overBar(false)
        editor.moveTo(0, 0, 0)
        assertTrue(PanelPart.TEMP in state.layout!!)
        editor.overBar(true)
        editor.drop()
        assertFalse(PanelPart.TEMP in store.layout)
        assertEquals(null, state.selected)
        editor.undo()
        assertEquals(0, store.layout.pageOf(PanelPart.TEMP))
    }

    @Test fun closingWhileAPartIsResizedLeavesTheNextDragAlone() {
        editor.startStretch(PanelPart.FPS)
        editor.stretch(PartEdge.RIGHT, 3, 0)
        editor.close()
        assertEquals(PanelLayout(), store.layout)
        editor.open()
        editor.startMove(PanelPart.FPS)
        assertEquals(PanelPart.FPS, state.moving)
    }

    @Test fun resizingTheTileBoxLaysTheTilesOutAgain() {
        val tiles = store.visible
        editor.select(PanelPart.FPS)
        editor.startStretch(PanelPart.FPS)
        editor.stretch(PartEdge.RIGHT, 3, 0)
        editor.drop()
        assertEquals(PlacedPart(PanelPart.TILES, 7, 0, 3, 7), store.layout.placed(PanelPart.TILES))
        assertTrue(state.tilePages.all { it.size <= store.layout.perPage })
        assertEquals(tiles, state.tilePages.flatten())
    }

    @Test fun tilesFillPagesThePlayerMakes() {
        val first = state.tilePages.first()
        assertEquals(8, first.size)
        editor.addTilePage()
        val blank = state.tilePage
        assertTrue(state.tilePages[blank].isEmpty())
        editor.addTile("swap_screens")
        assertEquals(listOf("swap_screens"), state.tilePages[blank])
        assertEquals("the new page is kept", listOf("swap_screens"), store.tilePages().last())
        assertEquals("the first page is untouched", first, store.tilePages().first())

        editor.showTilePage(0)
        editor.startTile(first[2])
        editor.tileToPage(state.tilePage + 1)
        editor.tileTo(0)
        editor.drop()
        assertEquals(first[2], store.tilePages()[1].first())
        assertEquals(first - first[2], store.tilePages()[0])
    }

    @Test fun aTilePushedOffAFullPageMovesToTheNext() {
        val pages = state.tilePages
        val moved = pages[1].first()
        editor.showTilePage(1)
        editor.startTile(moved)
        editor.tileToPage(state.tilePage - 1)
        editor.tileTo(0)
        editor.drop()
        assertEquals(listOf(moved) + pages[0].dropLast(1), store.tilePages()[0])
        assertEquals(pages[0].last(), store.tilePages()[1].first())
    }

    @Test fun aHeldTilePastTheLastPageGetsANewOneAndTheLastTileStays() {
        val tile = state.tilePages[0][0]
        val count = state.tilePages.size
        editor.showTilePage(count - 1)
        editor.startTile(tile)
        editor.tileToPage(state.tilePage + 1)
        assertEquals(listOf(tile), state.tilePages[count])
        editor.drop()
        assertEquals(listOf(tile), store.tilePages().last())

        store.saveTilePages(listOf(listOf(tile)))
        editor.open()
        editor.startTile(tile)
        editor.overBar(true)
        editor.drop()
        assertEquals("one tile always stays", listOf(listOf(tile)), store.tilePages())
        assertEquals(listOf(listOf(tile)), state.tilePages)
    }

    @Test fun carryingATileOverOtherPagesLeavesThemAlone() {
        val pages = state.tilePages
        val tile = pages[0][1]
        editor.startTile(tile)
        editor.tileToPage(1)
        editor.tileTo(0)
        editor.tileToPage(state.tilePages.size)
        editor.tileToPage(0)
        editor.tileTo(1)
        editor.drop()
        assertEquals("the page made on the way is gone too", pages, state.tilePages)
        assertFalse(state.canUndo)
    }

    @Test fun onAFullPageTheLastTileTakesTheFreePlace() {
        store.saveTilePages(listOf(PanelTile.entries.take(8).map { it.key }, PanelTile.entries.drop(8).take(8).map { it.key }))
        editor.open()
        val pages = state.tilePages
        editor.startTile(pages[0][2])
        editor.tileToPage(1)
        editor.drop()
        assertEquals(pages[1].dropLast(1) + pages[0][2], state.tilePages[1])
        assertEquals("the others keep their places", pages[0].toMutableList().also { it[2] = pages[1].last() }, state.tilePages[0])
    }

    @Test fun aChosenTileMovesByPageNumberAndIsRemoved() {
        val tile = state.tilePages[0][3]
        editor.chooseTile(tile)
        assertEquals(tile, state.chosenTile)
        editor.moveTile(tile, 1)
        assertEquals(tile, state.tilePages[1].last())
        assertEquals(1, state.tilePage)
        assertEquals("it stays chosen", tile, state.chosenTile)
        val count = state.tilePages.size
        editor.moveTile(tile, count)
        assertEquals(listOf(tile), store.tilePages().last())
        editor.moveTile(tile, state.tilePages.size)
        assertEquals("alone on the last page is already a new page", count + 1, state.tilePages.size)
        editor.removeTile(tile)
        assertFalse(tile in store.visible)
        assertEquals(null, state.chosenTile)
        editor.undo()
        assertTrue(tile in store.visible)
    }

    @Test fun presetsKeepTheTilesAndCanBeUndone() {
        val tiles = store.visible
        for (preset in PanelPreset.entries) {
            editor.use(preset)
            assertEquals(preset.layout.parts, store.layout.parts)
            assertEquals(tiles, state.tilePages.flatten())
        }
        repeat(PanelPreset.entries.size) { editor.undo() }
        assertEquals(PanelLayout(), store.layout)
    }

    @Test fun cancellingPutsEverythingBack() {
        val tiles = state.tilePages
        editor.startTile(tiles[0][0])
        editor.tileToPage(state.tilePage + 1)
        editor.cancel()
        assertEquals(tiles, state.tilePages)
        editor.startMove(PanelPart.FPS)
        editor.moveTo(1, 6, 0)
        editor.close()
        assertEquals(PanelLayout(), store.layout)
        assertFalse(state.active)
    }

    @Test fun cancellingATileOnANewPageLeavesNoPageThatIsGone() {
        val tiles = state.tilePages
        editor.showTilePage(tiles.lastIndex)
        editor.startTile(tiles[0][0])
        editor.tileToPage(tiles.size)
        assertEquals(tiles.size, state.tilePage)
        editor.cancel()
        assertEquals(tiles, state.tilePages)
        assertEquals(tiles.lastIndex, state.tilePage)
    }
}
