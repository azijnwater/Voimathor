package fi.voima.thor

import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.ui.assistant.TileSpot
import fi.voima.thor.ui.assistant.tileSpot
import org.junit.Assert.assertEquals
import org.junit.Test

class AssistantSettingsTest {
    @Test fun tileSpotCountsPagesAndPositionsFromOne() {
        val all = PanelTile.entries.take(10).map { it.key }
        val pages = listOf(all.take(8), listOf(all[8]))
        val supported = all.toSet() - all[9]
        assertEquals(TileSpot.On(1, 1), tileSpot(all[0], pages, supported))
        assertEquals(TileSpot.On(2, 1), tileSpot(all[8], pages, supported))
        assertEquals(TileSpot.Unsupported, tileSpot(all[9], pages, supported))
        assertEquals(TileSpot.Off, tileSpot(all[8], pages.take(1), supported))
    }
}
