package fi.voima.thor

import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.ui.assistant.QuickToggleModel
import fi.voima.thor.ui.assistant.ToggleEdit
import fi.voima.thor.ui.assistant.TileSpot
import fi.voima.thor.ui.assistant.modeSummary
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

    @Test fun placementsApplyByKey() {
        val keys = listOf("wifi", "bt", "rotation", "fan")
        val edits = listOf(
            ToggleEdit.Add("dnd", Int.MAX_VALUE) to listOf("wifi", "bt", "rotation", "fan", "dnd"),
            ToggleEdit.Add("dnd", 1) to listOf("wifi", "dnd", "bt", "rotation", "fan"),
            ToggleEdit.Move("fan", 0) to listOf("fan", "wifi", "bt", "rotation"),
            ToggleEdit.Move("wifi", 99) to listOf("bt", "rotation", "fan", "wifi"),
        )
        for ((edit, expected) in edits) assertEquals(edit.toString(), expected, edit.applyTo(keys))
        // Adding a tile that is already there, or moving one that is not, changes nothing.
        assertEquals(keys, ToggleEdit.Add("bt", 0).applyTo(keys))
        assertEquals(keys, ToggleEdit.Move("gone", 0).applyTo(keys))
    }

    @Test fun tileSpotCountsPagesAndPositionsFromOne() {
        val all = PanelTile.entries.take(10).map { it.key }
        val active = all.take(9)
        val supported = all.toSet() - all[9]
        assertEquals(TileSpot.On(1, 1), tileSpot(all[0], active, supported, 8))
        assertEquals(TileSpot.On(2, 1), tileSpot(all[8], active, supported, 8))
        assertEquals(TileSpot.Unsupported, tileSpot(all[9], active, supported, 8))
        assertEquals(TileSpot.Off, tileSpot(all[8], active.take(8), supported, 8))
    }

    @Test fun hubSummariesNameTheirState() {
        val layout = fi.voima.thor.panel.model.PanelLayout()
        assertEquals("3 controls", modeSummary(layout))
        assertEquals("1 control", modeSummary(layout.copy(displayModes = false, brightness = false)))
        assertEquals("Hidden", modeSummary(layout.copy(displayModes = false, brightness = false, volume = false)))
    }
}
