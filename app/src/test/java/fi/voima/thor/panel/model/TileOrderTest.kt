package fi.voima.thor.panel.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TileOrderTest {
    @Test
    fun registryHasUniqueKeysAndResolvesEveryTile() {
        assertEquals(PanelTile.entries.size, PanelTile.allKeys.size)
        assertEquals(PanelTile.entries.map { it.key }, PanelTile.defaultOrder)
        for (tile in PanelTile.entries) {
            assertEquals("Expected tile for key ${tile.key}", tile, PanelTile.fromKey(tile.key))
        }
        assertNull(PanelTile.fromKey("unknown_tile"))
    }

    @Test
    fun freshNormalizeUsesDefaultOrderAndDefaultDisabled() {
        val state = TileOrder.normalize(
            orderCsv = null,
            disabledCsv = null,
            knownCsv = null,
        )
        assertEquals(PanelTile.defaultOrder, state.order)
        assertEquals(PanelTile.defaultDisabledKeys, state.enabledKeys().toSet().let { PanelTile.allKeys - it })
        assertEquals(PanelTile.allKeys, state.known)
    }

    @Test
    fun normalizeDeduplicatesDropsUnknownAndAppendsMissing() {
        val state = TileOrder.normalize(
            orderCsv = "wifi, wifi, unknown_key, focus_lock, , sleep",
            disabledCsv = "bluetooth, bluetooth",
            knownCsv = PanelTile.allKeys.joinToString(","),
        )
        assertEquals("wifi", state.order[0])
        assertEquals("focus_lock", state.order[1])
        assertEquals("sleep", state.order[2])
        assertEquals(PanelTile.entries.size, state.order.size)
        assertFalse("unknown_key" in state.order)
    }

    @Test
    fun upgradeMigrationDisablesNewlyAddedDefaultOffTilesOnly() {
        // Simulate an older version that did not yet know about `clear_all_tasks` (defaultOff) or `sleep` (defaultOn)
        val oldKnown = (PanelTile.allKeys - setOf("clear_all_tasks", "sleep")).joinToString(",")
        val state = TileOrder.normalize(
            orderCsv = PanelTile.defaultOrder.joinToString(","),
            disabledCsv = "wifi,bluetooth",
            knownCsv = oldKnown,
        )
        assertTrue("Newly added default-off tile should be auto-disabled", "clear_all_tasks" in state.disabled)
        assertFalse("Newly added default-on tile should stay enabled", "sleep" in state.disabled)
        assertTrue("clear_all_tasks" in state.known)
        assertTrue("sleep" in state.known)
    }

    @Test
    fun normalizeEnforcesAtLeastOneSupportedTileEnabled() {
        val allDisabled = PanelTile.allKeys.joinToString(",")
        val state = TileOrder.normalize(
            orderCsv = PanelTile.defaultOrder.joinToString(","),
            disabledCsv = allDisabled,
            knownCsv = PanelTile.allKeys.joinToString(","),
        )
        assertEquals(1, state.enabledKeys().size)
        assertEquals("focus_lock", state.enabledKeys().single())

        // With restricted supportedKeys, ensures one of the supported tiles is enabled
        val supported = setOf("wifi", "bluetooth")
        val restricted = TileOrder.normalize(
            orderCsv = PanelTile.defaultOrder.joinToString(","),
            disabledCsv = allDisabled,
            knownCsv = PanelTile.allKeys.joinToString(","),
            supportedKeys = supported,
        )
        assertEquals(listOf("wifi"), restricted.enabledKeys(supported))
    }

    @Test
    fun toggleEnabledRefusesToDisableLastRemainingSupportedTile() {
        val initial = TileOrderState(
            order = listOf("wifi", "bluetooth"),
            disabled = setOf("bluetooth"),
            known = setOf("wifi", "bluetooth"),
        )
        val supported = setOf("wifi", "bluetooth")
        val unchanged = TileOrder.toggleEnabled(initial, "wifi", enabled = false, supportedKeys = supported)
        assertEquals(initial, unchanged)

        val bothEnabled = TileOrder.toggleEnabled(initial, "bluetooth", enabled = true, supportedKeys = supported)
        assertEquals(emptySet<String>(), bothEnabled.disabled)

        val onlyBluetooth = TileOrder.toggleEnabled(bothEnabled, "wifi", enabled = false, supportedKeys = supported)
        assertEquals(setOf("wifi"), onlyBluetooth.disabled)
    }

    @Test
    fun visibleTilesHidesFocusLockInSingleScreenAndPaginationClamps() {
        val state = TileOrder.normalize(null, null, null)
        val dualVisible = TileOrder.visibleTiles(state, dualScreenMode = true)
        val singleVisible = TileOrder.visibleTiles(state, dualScreenMode = false)

        assertTrue("focus_lock" in dualVisible)
        assertFalse("focus_lock" in singleVisible)
        assertEquals(dualVisible.size - 1, singleVisible.size)

        assertEquals(1, TileOrder.pageCount(0, 8))
        assertEquals(1, TileOrder.pageCount(8, 8))
        assertEquals(2, TileOrder.pageCount(9, 8))
        assertEquals(0, TileOrder.clampPage(3, 1))
        assertEquals(1, TileOrder.clampPage(5, 2))
        assertEquals(0, TileOrder.clampPage(-1, 3))
    }
}
