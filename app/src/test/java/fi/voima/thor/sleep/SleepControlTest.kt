package fi.voima.thor.sleep

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private class FakeChecks : SleepChecks {
    var onboarding = true
    var standalone = false
    var lidSensor = true
    var exactAlarms = true
    var syncthing: String? = null
    var basicSync: String? = null
    var syncNeedsVersion = false
    override fun onboardingDone() = onboarding
    override fun standaloneInstalled() = standalone
    override fun lidSensorFound() = lidSensor
    override fun exactAlarmsAllowed() = exactAlarms
    override fun syncthingBlocker() = syncthing
    override fun basicSyncBlocker() = basicSync
    override fun syncBlocker(s: SleepSettings) = if (s.basicSync && !syncNeedsVersion) null else SleepApps.SYNC_NEEDS
}

private class FakeRuntime : SleepRuntime {
    val changes = mutableListOf<Pair<SleepSettings, SleepSettings>>()
    var pending = emptyList<Item>()
    override fun settingsChanged(before: SleepSettings, after: SleepSettings) { changes += before to after }
    override fun pendingRestore() = pending
}

@RunWith(RobolectricTestRunner::class)
class SleepControlTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = SleepSettingsStore.open(context)
    private val checks = FakeChecks()
    private val runtime = FakeRuntime()
    private val control = SleepControl(store, checks, runtime)

    @Test fun aSetterStoresAndHandsTheChangeToTheRuntime() {
        assertNull(control.setEnabled(true))
        control.setWifiOff(true)
        assertEquals(SleepSettings(enabled = true, wifiOff = true), store.value)
        assertEquals(
            listOf(SleepSettings() to SleepSettings(enabled = true), SleepSettings(enabled = true) to SleepSettings(enabled = true, wifiOff = true)),
            runtime.changes,
        )
        // Manage sleep off goes to the runtime too, which gives everything back.
        control.setEnabled(false)
        assertEquals(SleepSettings(wifiOff = true), runtime.changes.last().second)
    }

    @Test fun setupAppliesOneChangeAndKeepsOptionsOutsideTheWizard() {
        val pick = SleepSettings(enabled = true, deepDoze = true, batterySaverOn = true, wifiOff = true)
        val before = SleepSettings(delayMs = 5_000, lidStayAsleep = true)
        store.update { before }
        checks.lidSensor = false
        assertEquals(SleepControl.LID_SENSOR_MISSING, control.applySetup(pick))
        assertEquals(before, store.value)
        checks.lidSensor = true
        assertNull(control.applySetup(pick))
        val after = pick.copy(delayMs = 5_000, lidStayAsleep = true)
        assertEquals(listOf(before to after), runtime.changes)
        assertNull(control.applySetup(SleepSettings()))
        assertEquals(after.copy(enabled = false), store.value)
    }

    @Test fun anUnchangedValueDoesNothing() {
        control.setWifiOff(false)
        control.setDelay(7_000) // not offered: reads as 0, the default
        assertTrue(runtime.changes.isEmpty())
    }

    @Test fun beforeOnboardingOrWithTheStandaloneAppTheSwitchesOnlyStore() {
        checks.onboarding = false
        control.setEnabled(true)
        control.setBluetoothOff(true)
        checks.onboarding = true
        checks.standalone = true
        control.setWifiOff(true)
        assertEquals(SleepSettings(enabled = true, wifiOff = true, bluetoothOff = true), store.value)
        assertTrue(runtime.changes.isEmpty())
    }

    @Test fun manageSleepWithLidProtectionAndNoSensorIsRefused() {
        store.update { it.copy(lidStayAsleep = true) }
        checks.lidSensor = false
        assertEquals("Lid sensor not found. Turn off the lid option or Force SELinux.", control.setEnabled(true))
        assertFalse(store.value.enabled)
        assertTrue(runtime.changes.isEmpty())
        // Turning it off is always allowed, and without the lid option the sensor doesn't matter.
        store.update { it.copy(lidStayAsleep = false) }
        assertNull(control.setEnabled(true))
    }

    @Test fun lidProtectionNeedsTheSensor() {
        checks.lidSensor = false
        assertEquals(LidChange.NO_SENSOR, control.setLidProtection(true))
        assertFalse(store.value.lidStayAsleep)
        checks.lidSensor = true
        assertEquals(LidChange.DONE, control.setLidProtection(true))
        assertTrue(store.value.lidStayAsleep)
        checks.lidSensor = false
        assertEquals(LidChange.DONE, control.setLidProtection(false))
    }

    @Test fun aLongDelayNeedsTheExactAlarmPermission() {
        checks.exactAlarms = false
        assertTrue(control.setDelay(10_000))
        assertEquals(10_000L, store.value.delayMs)
        assertFalse(control.setDelay(60_000))
        assertEquals(10_000L, store.value.delayMs)
        checks.exactAlarms = true
        assertTrue(control.setDelay(60_000))
        assertEquals(60_000L, store.value.delayMs)
    }

    @Test fun appSettersReturnTheBlocker() {
        checks.syncthing = "Syncthing-Fork is not installed."
        assertEquals("Syncthing-Fork is not installed.", control.setSyncthing(true))
        assertFalse(store.value.syncthing)
        checks.basicSync = SleepApps.REMOTE_CONTROL
        assertEquals(SleepApps.REMOTE_CONTROL, control.setBasicSync(true))
        assertFalse(store.value.basicSync)
        checks.basicSync = null
        assertNull(control.setBasicSync(true))
        assertTrue(store.value.basicSync)
    }

    @Test fun syncOptionNeedsBasicSyncThreeNineteenAndGoesWithIt() {
        assertEquals(SleepApps.SYNC_NEEDS, control.setSyncAroundSleep(true))
        control.setBasicSync(true)
        checks.syncNeedsVersion = true
        assertEquals(SleepApps.SYNC_NEEDS, control.setSyncAroundSleep(true))
        checks.syncNeedsVersion = false
        assertNull(control.setSyncAroundSleep(true))
        assertTrue(store.value.syncAroundSleep)
        // Turning BasicSync off turns the sync option off too, in one change the runtime sees.
        control.setBasicSync(false)
        assertFalse(store.value.syncAroundSleep)
        assertEquals(
            SleepSettings(basicSync = true, syncAroundSleep = true) to SleepSettings(),
            runtime.changes.last(),
        )
    }

    @Test fun summaryForHome() {
        assertEquals("Off", control.summary())
        control.setEnabled(true)
        assertEquals("On", control.summary())
        runtime.pending = listOf(Item.WIFI)
        assertEquals("On, restore pending", control.summary())
        checks.standalone = true
        assertEquals("Off: another sleep app is installed", control.summary())
    }
}
