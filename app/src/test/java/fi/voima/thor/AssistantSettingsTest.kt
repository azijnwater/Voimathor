package fi.voima.thor

import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.ui.assistant.QuickToggleModel
import fi.voima.thor.ui.assistant.TileSpot
import fi.voima.thor.ui.assistant.tileSpot
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AssistantSettingsTest {
    @Test fun activeKeysFollowPanelRules() {
        val all = PanelTile.entries
        val (a, b, c) = Triple(all[0], all[1], all[2])
        val keys = QuickToggleModel.activeKeys(
            order = listOf(c.key, a.key, b.key, "gone"),
            disabled = setOf(b.key),
            supported = setOf(a.key, b.key, c.key),
        )
        // Disabled, unsupported and unknown keys drop out; order is preserved.
        assertEquals(listOf(c.key, a.key), keys)
    }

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
