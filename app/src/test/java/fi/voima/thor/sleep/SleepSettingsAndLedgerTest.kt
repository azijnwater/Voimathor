package fi.voima.thor.sleep

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.settings.AppConfigBackup
import fi.voima.thor.core.settings.ConfigImportResult
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SleepSettingsAndLedgerTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test fun settingsMigrateExistingXmlKeysAndCleanUpRemovedOnes() {
        val prefs = app.getSharedPreferences("test_sleep_migrate", Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putInt("schema", 1)
            .putBoolean("enabled", true)
            .putBoolean("wifi_off", true)
            .putBoolean("bluetooth_off", false)
            .putBoolean("location_off", true)
            .putBoolean("battery_saver_on", false)
            .putBoolean("deep_doze", true)
            .putBoolean("pause_game", true)
            .putStringSet("paused_apps", setOf("com.example.chat"))
            .putInt("power_off_at", 5)
            .putLong("delay_ms", 300_000L)
            .putBoolean("battery_condition", true)
            .putInt("battery_below", 45)
            .putBoolean("not_charging_only", true)
            .putBoolean("time_condition", true)
            .putInt("from_minute", 1380)
            .putInt("until_minute", 420)
            .putBoolean("lid_stay_asleep", true)
            .putBoolean("lid_charge", true)
            .putBoolean("tailscale", true)
            // Removed keys from older builds must not fail load and must be removed on save.
            .putBoolean("syncthing", true)
            .putString("syncthing_package", "com.github.catfriend1.syncthingandroid")
            .putBoolean("basicsync", true)
            .putBoolean("sync_around_sleep", true)
            .putBoolean("keymapper", true)
            .commit()

        val loaded = SleepSettings.load(prefs)
        assertTrue(loaded.enabled)
        assertTrue(loaded.wifiOff)
        assertFalse(loaded.bluetoothOff)
        assertTrue(loaded.locationOff)
        assertFalse(loaded.batterySaverOn)
        assertTrue(loaded.deepDoze)
        assertTrue(loaded.pauseGame)
        assertEquals(setOf("com.example.chat"), loaded.pausedApps)
        assertEquals(5, loaded.powerOffAt)
        assertEquals(300_000L, loaded.delayMs)
        assertTrue(loaded.batteryCondition)
        assertEquals(45, loaded.batteryBelow)
        assertTrue(loaded.notChargingOnly)
        assertTrue(loaded.timeCondition)
        assertEquals(1380, loaded.fromMinute)
        assertEquals(420, loaded.untilMinute)
        assertTrue(loaded.lidStayAsleep)
        assertTrue(loaded.lidCharge)
        assertTrue(loaded.tailscale)

        SleepSettings.save(prefs, loaded)
        assertFalse(prefs.contains("syncthing"))
        assertFalse(prefs.contains("syncthing_package"))
        assertFalse(prefs.contains("basicsync"))
        assertFalse(prefs.contains("sync_around_sleep"))
        assertFalse(prefs.contains("keymapper"))
    }

    @Test fun oldBackupWithRemovedSleepKeysImportsCleanly() {
        val exported = JSONObject(AppConfigBackup.exportJson(app))
        exported.getJSONObject("sleep").apply {
            put("syncthing", true)
            put("syncthingPackage", "com.github.catfriend1.syncthingandroid")
            put("basicSync", true)
            put("syncAroundSleep", true)
            put("keyMapper", true)
            put("powerOffAt", 10)
        }
        val result = AppConfigBackup.importJson(app, exported.toString())
        assertEquals(ConfigImportResult.Success, result)
        assertEquals(10, VoimaSleep.settings(app).value.powerOffAt)
    }

    @Test fun legacyAppRecoveryResumesStoppedAppsOnceAndClearsLedger() {
        val store = MemoryStore()
        val rec = CycleRecord(store)
        rec.put(Item.LEGACY_SYNCTHING, Change("com.github.catfriend1.syncthingfork", "stopped"))
        rec.put(Item.LEGACY_BASICSYNC, Change("AUTO", "stopped"))
        rec.put(Item.LEGACY_KEYMAPPER, Change("io.github.sds100.keymapper", "paused"))

        val steps = mutableListOf<String>()
        LegacyAppRecovery.recover(app, rec, steps)
        assertTrue(rec.changes.isEmpty())
        assertEquals(listOf("Syncthing-Fork started", "BasicSync resumed", "Key Mapper resumed"), steps)

        val actions = shadowOf(app).broadcastIntents.mapNotNull { it.action }
        assertTrue("com.github.catfriend1.syncthingfork.action.START" in actions)
        assertTrue("com.chiller3.basicsync.AUTO_MODE" in actions)
        assertTrue("io.github.sds100.keymapper.ACTION_RESUME_MAPPINGS" in actions)
    }

    @Test fun settingsNormalizeOutOfRangeValues() {
        val raw = SleepSettings(
            powerOffAt = 99,
            delayMs = 12345L,
            batteryBelow = 2,
            fromMinute = -15,
            untilMinute = 25 * 60,
            pausedApps = setOf("", "  ", "com.valid.app"),
        ).normalized()
        assertEquals(0, raw.powerOffAt)
        assertEquals(0L, raw.delayMs)
        assertEquals(5, raw.batteryBelow)
        assertEquals(24 * 60 - 15, raw.fromMinute)
        assertEquals(60, raw.untilMinute)
        assertEquals(setOf("com.valid.app"), raw.pausedApps)
    }

    @Test fun cycleRecordCommitsDurablyAndEscapesValues() {
        val store = MemoryStore()
        val rec = CycleRecord(store)
        assertTrue(rec.setActive(true))
        assertTrue(rec.setSeparationHeld(true))
        assertTrue(rec.put(Item.BATTERY_SAVER_CONSTANTS, Change("a=1, b=2\n100%", "enable_night_mode=false")))
        assertTrue(rec.put(Item.WIFI, Change(Change.ON, Change.OFF)))

        val reloaded = CycleRecord(store)
        assertTrue(reloaded.active)
        assertTrue(reloaded.separationHeld)
        assertEquals(Change("a=1, b=2\n100%", "enable_night_mode=false"), reloaded.changes[Item.BATTERY_SAVER_CONSTANTS])
        assertEquals(Change(Change.ON, Change.OFF), reloaded.changes[Item.WIFI])
    }

    @Test fun cycleRecordRejectsMutationWhenStoreWriteFails() {
        val failing = object : LedgerStore {
            override fun read(): String? = null
            override fun write(data: String): Boolean = false
            override fun clear(): Boolean = false
        }
        val rec = CycleRecord(failing)
        assertFalse(rec.put(Item.WIFI, Change(Change.ON, Change.OFF)))
        assertTrue(rec.changes.isEmpty())
    }

    @Test fun journalFoldsCloseStepsAndPersists() {
        var now = 1_000_000L
        val prefs = app.getSharedPreferences("test_journal", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val log = JournalStore(prefs) { now }
        log.add(LogKind.SLEEP, "Wi-Fi turned off")
        now += 2_000L
        log.add(LogKind.SLEEP, "Bluetooth turned off")
        now += 20_000L
        log.add(LogKind.WAKE, "Wi-Fi back on")

        val reloaded = JournalStore(prefs) { now }
        val groups = reloaded.recent()
        assertEquals(2, groups.size)
        assertEquals(LogKind.WAKE, groups[0].kind)
        assertEquals(listOf("Wi-Fi back on"), groups[0].steps)
        assertEquals(LogKind.SLEEP, groups[1].kind)
        assertEquals(listOf("Wi-Fi turned off", "Bluetooth turned off"), groups[1].steps)
    }
}
