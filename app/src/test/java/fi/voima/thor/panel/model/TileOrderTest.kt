package fi.voima.thor.panel.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TileOrderTest {
    @Test
    fun registryContainsAll34ThorTilesWithUniqueKeys() {
        val expectedKeys = listOf(
            "focus_lock",
            "performance_mode",
            "fan_control",
            "clear_memory",
            "controller_style",
            "charging_separation",
            "vibration",
            "ambient_light",
            "force_landscape",
            "theme_mode",
            "refresh_rate",
            "wifi",
            "bluetooth",
            "do_not_disturb",
            "airplane_mode",
            "screen_cast",
            "mute",
            "night_light",
            "touch_lock",
            "screenshot",
            "screen_record",
            "instant_replay",
            "perf_overlay",
            "close_game",
            "fps_target",
            "wireless_debugging",
            "swap_screens",
            "trigger_mode",
            "charge_limit_80",
            "gamepad_mouse_mode",
            "key_mapper",
            "keep_screen_on",
            "prevent_accidental_home",
            "clear_all_tasks",
            "sleep",
            "displays_off",
            "mic_mute",
            "keyboard",
            "ultra_black",
        )
        assertEquals(39, PanelTile.entries.size)
        assertEquals(expectedKeys, PanelTile.defaultOrder)
        assertEquals(39, PanelTile.allKeys.size)

        for (key in expectedKeys) {
            assertNotNull("Expected tile for key $key", PanelTile.fromKey(key))
        }
        assertNull(PanelTile.fromKey("unknown_tile"))
    }

    @Test
    fun defaultOnFlagsMatchThorSpec() {
        val expectedDefaultOn = setOf(
            "focus_lock",
            "performance_mode",
            "fan_control",
            "clear_memory",
            "controller_style",
            "charging_separation",
            "vibration",
            "ambient_light",
            "force_landscape",
            "theme_mode",
            "instant_replay",
            "sleep",
            "displays_off",
            "mic_mute",
        )
        assertEquals(expectedDefaultOn, PanelTile.defaultEnabledKeys)
        assertTrue(PanelTile.FOCUS_LOCK.dualScreenOnly)
        assertTrue(PanelTile.INSTANT_REPLAY.isHostTile)
        assertTrue(PanelTile.SLEEP.isHostTile)
        assertTrue(PanelTile.AMBIENT_LIGHT.supportsLongPress)
        assertTrue(PanelTile.SCREENSHOT.supportsLongPress)
        assertTrue(PanelTile.INSTANT_REPLAY.supportsLongPress)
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
