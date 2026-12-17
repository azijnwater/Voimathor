package fi.voima.thor

import fi.voima.thor.panel.model.TileOrderState
import fi.voima.thor.ui.assistant.TileEditorState
import org.junit.Assert.*
import org.junit.Test

class TileEditorStateTest {
    private val keys = (0..23).map(Int::toString)
    private val order = TileOrderState(keys, setOf("23"), keys.toSet())
    private val board = TileEditorState(order, order.known, 8)

    @Test fun provisionalInsertionAndUndo() {
        val adding = board.pick("23").aim(3)
        assertEquals("23", adding.preview[3])
        assertEquals("7", adding.preview[8])
        assertEquals(board, adding.cancel())
        val result = adding.committed(order.copy(order = adding.preview, disabled = emptySet()), 3)
        assertEquals(board, result.undo())
        assertEquals(3, result.pick("23").pages)
    }

    @Test fun fullPageCanGrowOnlyWhileAdding() {
        val full = board.copy(capacity = 1)
        assertEquals(24, full.pick("23").aim(30).pages)
        assertEquals(23, full.pick("23").aim(30).cancel().pages)
    }

    @Test fun movesAcrossPagesKeepOrderAndClampAfterChanges() {
        for ((key, index) in listOf("0" to 19, "21" to 2)) {
            val move = board.pick(key).aim(index)
            assertEquals(key, move.preview[index])
            assertEquals(board.keys - key, move.preview - key)
            assertEquals(index / 8, move.page)
            assertEquals(index / 3, move.sync(order, order.known, 3).page)
            assertEquals(0, move.sync(order, emptySet(), 8).page)
            assertNull(move.sync(order, order.known - key, 8).placement)
        }
    }
}
