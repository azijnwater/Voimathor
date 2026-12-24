package fi.voima.thor.sleep

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

class SleepSettingsTest {
    @Test fun defaultsMatchTheSpec() {
        val d = SleepSettings()
        assertFalse(d.enabled || d.wifiOff || d.bluetoothOff || d.batterySaverOn)
        assertEquals(0L, d.delayMs)
        assertEquals(30, d.batteryBelow)
        assertEquals(23 * 60, d.fromMinute)
        assertEquals(7 * 60, d.untilMinute)
        assertFalse(d.batteryCondition || d.notChargingOnly || d.timeCondition)
        assertFalse(d.lidStayAsleep || d.lidCharge || d.syncthing || d.basicSync || d.syncAroundSleep)
        assertEquals(d, d.normalized())
        assertEquals(SleepSettings.SUGGESTED, SleepSettings.SUGGESTED.normalized())
        assertFalse(SleepSettings.SUGGESTED.enabled)
    }

    @Test fun valuesAreKeptInsideTheirSets() {
        assertEquals(0L, SleepSettings(delayMs = 7_000).normalized().delayMs)
        assertEquals(3_600_000L, SleepSettings(delayMs = 3_600_000).normalized().delayMs)
        assertEquals(95, SleepSettings(batteryBelow = 99).normalized().batteryBelow)
        assertEquals(5, SleepSettings(batteryBelow = 0).normalized().batteryBelow)
        assertEquals(35, SleepSettings(batteryBelow = 33).normalized().batteryBelow)
        assertEquals(23 * 60, SleepSettings(fromMinute = 23 * 60 + 14).normalized().fromMinute)
        assertEquals(0, SleepSettings(untilMinute = 24 * 60).normalized().untilMinute)
        assertEquals(23 * 60 + 45, SleepSettings(untilMinute = -15).normalized().untilMinute)
        assertFalse(SleepSettings(syncAroundSleep = true).normalized().syncAroundSleep)
        assertTrue(SleepSettings(basicSync = true, syncAroundSleep = true).normalized().syncAroundSleep)
    }
}

@RunWith(RobolectricTestRunner::class)
class SleepSettingsStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private fun prefs() = context.getSharedPreferences(SleepSettingsStore.FILE, Context.MODE_PRIVATE)

    @Test fun updatesPersistNormalized() {
        val store = SleepSettingsStore(prefs())
        assertEquals(SleepSettings.SUGGESTED, store.value)
        store.update { it.copy(delayMs = 60_000, batteryBelow = 97) }
        assertEquals(SleepSettings.SUGGESTED.copy(delayMs = 60_000, batteryBelow = 95), SleepSettingsStore(prefs()).value)
    }
}
