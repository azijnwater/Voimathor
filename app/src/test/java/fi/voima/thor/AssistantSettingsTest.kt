package fi.voima.thor

import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.ui.assistant.QuickToggleModel
import fi.voima.thor.ui.assistant.ToggleEdit
import fi.voima.thor.ui.assistant.stepTarget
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

    @Test fun editsApplyAndUndo() {
        val keys = listOf("wifi", "bt", "rotation", "fan")
        val edits = listOf(
            ToggleEdit.Add("dnd", Int.MAX_VALUE) to listOf("wifi", "bt", "rotation", "fan", "dnd"),
            ToggleEdit.Remove("bt") to listOf("wifi", "rotation", "fan"),
            ToggleEdit.Move("fan", 0) to listOf("fan", "wifi", "bt", "rotation"),
            ToggleEdit.Move("wifi", 99) to listOf("bt", "rotation", "fan", "wifi"),
        )
        for ((edit, expected) in edits) {
            val after = edit.applyTo(keys)
            assertEquals(edit.toString(), expected, after)
            // Undo restores the exact order, including a removed tile's old spot.
            assertEquals("undo $edit", keys, edit.inverse(keys).applyTo(after))
        }
        // Adding a tile that is already there, or moving one that is not, changes nothing.
        assertEquals(keys, ToggleEdit.Add("bt", 0).applyTo(keys))
        assertEquals(keys, ToggleEdit.Move("gone", 0).applyTo(keys))
    }

    @Test fun dpadStepsAcrossRowsAndPages() {
        // 10 tiles: page 1 holds 0-7 (two rows of four), page 2 holds 8-9.
        assertEquals(4, stepTarget(0, dx = 0, dy = 1, size = 10))
        assertEquals(8, stepTarget(4, dx = 0, dy = 1, size = 10))
        assertEquals(9, stepTarget(7, dx = 0, dy = 1, size = 10))
        assertEquals(0, stepTarget(0, dx = -1, dy = 0, size = 10))
        assertEquals(8, stepTarget(7, dx = 1, dy = 0, size = 10))
    }
}
