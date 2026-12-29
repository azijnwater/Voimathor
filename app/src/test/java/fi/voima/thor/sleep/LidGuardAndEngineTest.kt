package fi.voima.thor.sleep

import android.app.Application
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.BinderTransport
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LidGuardAndEngineTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val rootCmds: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val power get() = shadowOf(app.getSystemService(PowerManager::class.java))
    private val wifi get() = app.getSystemService(WifiManager::class.java)

    @Before fun setUp() {
        rootCmds.clear()
        RootClient.shared.transport = RootTransport { cmd ->
            rootCmds += cmd
            when {
                cmd == "echo 1" -> "1".toByteArray()
                cmd == "cmd wifi set-wifi-enabled disabled" -> {
                    @Suppress("DEPRECATION")
                    wifi.isWifiEnabled = false
                    "".toByteArray()
                }
                cmd == "cmd wifi set-wifi-enabled enabled" -> {
                    @Suppress("DEPRECATION")
                    wifi.isWifiEnabled = true
                    "".toByteArray()
                }
                cmd.startsWith("settings put ") -> "".toByteArray()
                cmd.startsWith("settings delete ") -> "".toByteArray()
                cmd.startsWith("settings get global low_power") -> "0".toByteArray()
                cmd.startsWith("dumpsys deviceidle force-idle deep") -> "Now forced in to deep idle mode".toByteArray()
                cmd.startsWith("dumpsys deviceidle") -> "".toByteArray()
                cmd.startsWith("cmd package bg-dexopt-job") -> "".toByteArray()
                cmd.startsWith("cmd bluetooth_manager") -> "".toByteArray()
                else -> "".toByteArray()
            }
        }
        power.setIsInteractive(true)
        VoimaSleep.reset(app)
    }

    @After fun tearDown() {
        VoimaSleep.onSleepStarted = null
        VoimaSleep.onRealWake = null
        VoimaSleep.reset(app)
        RootClient.shared.transport = BinderTransport
    }

    @Test fun lidGuardSendsSleepKeyOnFalseWakeAndRespectsDock() {
        val store = MemoryStore()
        val record = CycleRecord(store)
        val clock = FakeClock()
        var sleepKeys = 0
        var falseWakes = 0
        var realLidOpens = 0
        var sep = true
        val guard = LidGuard(
            settings = { SleepSettings(enabled = true, lidStayAsleep = true, lidCharge = true) },
            record = record,
            separation = object : Switch {
                override fun read() = sep
                override fun set(on: Boolean): Boolean { sep = on; return true }
            },
            sleepKey = SleepKey { sleepKeys++; true },
            clock = clock,
            log = SleepLog { _, _ -> },
            onFalseWake = { falseWakes++ },
            onRealLidOpen = { realLidOpens++ },
        )

        guard.start(closed = false, docked = false, awake = true)
        guard.lidChanged(true)
        assertFalse("lidCharge pauses Direct Power Supply", sep)
        assertTrue(Item.CHARGING_SEPARATION in record.changes)
        assertEquals(1, sleepKeys)

        // Screen off, then false wake with lid closed -> sleep key sent and falseWake counted.
        guard.onScreenOff()
        clock.advance(5_000L)
        assertTrue(guard.onScreenOn())
        assertEquals(2, sleepKeys)
        assertEquals(1, falseWakes)

        // Docked while closed -> screen on is allowed (no sleep key).
        guard.onScreenOff()
        guard.dockChanged(true)
        clock.advance(5_000L)
        assertFalse(guard.onScreenOn())
        assertEquals(2, sleepKeys)

        // Opening lid restores Direct Power Supply and triggers onRealLidOpen.
        guard.lidChanged(false)
        assertTrue(sep)
        assertFalse(Item.CHARGING_SEPARATION in record.changes)
        assertEquals(1, realLidOpens)
    }

    @Test fun conditionsCheckBatteryChargingAndMidnightSchedule() {
        val host = VoimaSleep.host(app)
        val s = SleepSettings(
            enabled = true,
            notChargingOnly = true,
            batteryCondition = true,
            batteryBelow = 30,
            timeCondition = true,
            fromMinute = 23 * 60,
            untilMinute = 7 * 60,
        )
        assertEquals("Charging", host.checkConditions(s, BatterySnapshot(20, true, null, null, null)))
        assertEquals("Battery is 50% (needs below 30%)", host.checkConditions(s, BatterySnapshot(50, false, null, null, null)))
        assertEquals("Battery level unknown (needs below 30%)", host.checkConditions(s, BatterySnapshot(null, false, null, null, null)))

        val noon = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0) }
        assertEquals("Outside 23:00 to 07:00", host.checkConditions(s, BatterySnapshot(20, false, null, null, null), noon))

        val night = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 2); set(Calendar.MINUTE, 30) }
        assertNull(host.checkConditions(s, BatterySnapshot(20, false, null, null, null), night))
    }

    @Test fun fullSleepAndWakeCycleRestoresOnlyWhatSleepChanged() {
        var sleepStartedCount = 0
        var realWakeCount = 0
        VoimaSleep.onSleepStarted = { sleepStartedCount++ }
        VoimaSleep.onRealWake = { realWakeCount++ }

        @Suppress("DEPRECATION")
        wifi.isWifiEnabled = true
        Settings.Global.putInt(app.contentResolver, "low_power", 0)
        Settings.Secure.putInt(app.contentResolver, Settings.Secure.LOCATION_MODE, 3)

        VoimaSleep.replaceSettings(
            app,
            SleepSettings(
                enabled = true,
                wifiOff = true,
                bluetoothOff = false,
                locationOff = true,
                batterySaverOn = true,
                deepDoze = true,
                pauseGame = false,
            ),
        )
        drainSleepThreads()

        // Go to sleep
        power.setIsInteractive(false)
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
        drainSleepThreads()

        val host = VoimaSleep.host(app)
        assertTrue(host.record.active)
        assertFalse(wifi.isWifiEnabled)
        assertTrue(Item.WIFI in host.record.changes)
        assertTrue(Item.LOCATION in host.record.changes)
        assertTrue(Item.BATTERY_SAVER in host.record.changes)
        assertTrue(Item.DEEP_DOZE in host.record.changes)
        assertFalse("Bluetooth was disabled in settings", Item.BLUETOOTH in host.record.changes)
        assertEquals(1, sleepStartedCount)

        // Wake up
        power.setIsInteractive(true)
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        shadowOf(Looper.getMainLooper()).idle()
        drainSleepThreads()

        assertFalse(host.record.active)
        assertTrue(wifi.isWifiEnabled)
        assertTrue("all items restored", host.record.changes.isEmpty())
        assertEquals(1, realWakeCount)
        assertTrue("sticky battery saver cleared", rootCmds.any { "low_power_sticky '0'" in it })
        assertTrue("deep doze unforced", rootCmds.any { "dumpsys deviceidle unforce" in it })
    }

    @Test fun diagnosticsScrubsPausedAppsWhenRequested() {
        VoimaSleep.replaceSettings(app, SleepSettings(enabled = true, pausedApps = setOf("com.secret.app")))
        val host = VoimaSleep.host(app)
        host.journal.add(LogKind.SLEEP, "Game paused (com.secret.game)")

        val publicDiag = VoimaSleep.diagnostics(app, nameOnlyPickedApps = true)
        assertFalse(publicDiag, "com.secret.app" in publicDiag)
        assertFalse(publicDiag, "com.secret.game" in publicDiag)
        assertTrue(publicDiag, "1 selected" in publicDiag)
    }

    private fun drainSleepThreads() {
        val host = VoimaSleep.host(app)
        repeat(2) {
            val done = CountDownLatch(1)
            Handler(host.lidLooper).post { Handler(host.cycleLooper).post { done.countDown() } }
            assertTrue(done.await(5, TimeUnit.SECONDS))
        }
    }
}
