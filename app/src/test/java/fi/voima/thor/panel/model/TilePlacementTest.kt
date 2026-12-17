package fi.voima.thor.panel.model

import org.junit.Assert.*
import org.junit.Test

class TilePlacementTest {
    @Test fun hiddenKeysSurviveBothDirections() {
        val keys = PanelTile.defaultOrder
        val state = TileOrder.normalize(null, keys[1], null)
        val supported = keys.toSet() - keys[3]
        val next = TileOrder.place(state, keys[1], 8, supported)
        assertEquals(keys[1], next.enabledKeys(supported)[8])
        assertEquals(keys - keys[1], next.order - keys[1])
        assertEquals(keys[1], TileOrder.place(next, keys[1], 0, supported).order.first())
        assertEquals(next, TileOrder.place(next, keys[3], 0, supported))
    }
}
