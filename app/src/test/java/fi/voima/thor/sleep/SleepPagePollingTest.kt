package fi.voima.thor.sleep

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.PowerManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.RootExec
import fi.voima.thor.core.settings.VoimaSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileFilter
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

private class CountingDir(path: String) : File(path) {
    val listCalls = AtomicInteger()
    override fun listFiles(filter: FileFilter?): Array<File>? {
        listCalls.incrementAndGet()
        return super.listFiles(filter)
    }
}

private class CountingShell : RootExec {
    @Volatile var rootWorks = true
    val commands: MutableList<String> = Collections.synchronizedList(mutableListOf())

    override fun exec(command: String): Result<String?> {
        commands += command
        if (!rootWorks) return Result.failure(RuntimeException("no root"))
        return when {
            command == "echo 1" -> Result.success("1")
            command == "settings get global low_power" -> Result.success("0")
            command.contains("ble_scan_always_enabled") -> Result.success("=0")
            command == "settings get global bluetooth_on" -> Result.success("0")
            command.startsWith("dumpsys activity services") -> Result.success("0")
            else -> Result.success(null)
        }
    }

    fun count(predicate: (String) -> Boolean): Int = synchronized(commands) { commands.count(predicate) }
}

private class CountingSessionStore(private val delegate: SessionStore) : SessionStore {
    val loadOpenCalls = AtomicInteger()
    val loadHistoryCalls = AtomicInteger()

    override fun loadOpen(): OpenSession? {
        loadOpenCalls.incrementAndGet()
        return delegate.loadOpen()
    }

    override fun saveOpen(session: OpenSession?) = delegate.saveOpen(session)

    override fun loadHistory(): List<SleepSession> {
        loadHistoryCalls.incrementAndGet()
        return delegate.loadHistory()
    }

    override fun saveHistory(sessions: List<SleepSession>) = delegate.saveHistory(sessions)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SleepPagePollingTest {
    @get:Rule val tmp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var host: SleepHost

    @Before fun setUp() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.ACCESS_WIFI_STATE, Manifest.permission.CHANGE_WIFI_STATE)
        shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        sendBattery(level = 80, plugged = 0)
        Settings.System.putInt(context.contentResolver, "is_charging_separation", 1)
        VoimaSettings.resetForTest()
        VoimaSettings.get(context).update { it.copy(onboardingDone = true) }
    }

    @After fun tearDown() {
        if (::host.isInitialized) host.shutdown()
        VoimaSettings.resetForTest()
    }

    @Suppress("DEPRECATION")
    private fun sendBattery(level: Int, plugged: Int) {
        context.sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED)
                .putExtra(BatteryManager.EXTRA_LEVEL, level)
                .putExtra(BatteryManager.EXTRA_SCALE, 100)
                .putExtra(BatteryManager.EXTRA_PLUGGED, plugged),
        )
    }

    private fun makeInputFixture(): Pair<CountingDir, File> {
        val sysDir = tmp.newFolder("sys")
        val devDir = tmp.newFolder("dev")
        File(sysDir, "event0/device").mkdirs()
        File(sysDir, "event0/device/name").writeText("pmic_pwrkey\n")
        File(sysDir, "event3/device").mkdirs()
        File(sysDir, "event3/device/name").writeText("hall_switch\n")
        File(devDir, "event3").createNewFile()
        return CountingDir(sysDir.path) to devDir
    }

    @Test fun topLevelTenPollsCacheCapabilitiesAndSkipUnusedSwitches() {
        val (countingSys, devDir) = makeInputFixture()
        val shell = CountingShell()
        host = SleepHost(context, shell, InputDevices(countingSys, devDir.path))
        host.pageShown()
        assertEquals("pageShown reconcile probes lid once", 1, countingSys.listCalls.get())

        shell.commands.clear()
        countingSys.listCalls.set(0)

        val statuses = (1..10).map { i ->
            if (i == 6) Settings.System.putInt(context.contentResolver, "is_charging_separation", 0)
            host.status()
        }

        // Before: 30 root calls (10 echo 1 + 10 low_power + 10 ble_scan_always_enabled), 20 /sys/class/input scans.
        // After: 2 root calls on poll 1 only (0 ble_scan_always_enabled), 1 /sys/class/input scan for powerButton.
        assertEquals(2, shell.commands.size)
        assertEquals(1, shell.count { it == "echo 1" })
        assertEquals(1, shell.count { it == "settings get global low_power" })
        assertEquals(0, shell.count { "ble_scan_always_enabled" in it })
        assertEquals(1, countingSys.listCalls.get())

        // Unused switches are not polled; chargingSeparation stays live.
        assertEquals(true, statuses[0].switches.chargingSeparation)
        assertEquals(false, statuses[5].switches.chargingSeparation)
        assertNull(statuses[0].switches.wifi)
        assertNull(statuses[0].switches.bluetooth)
        assertNull(statuses[0].switches.batterySaver)
        assertNull(statuses[0].switches.bluetoothScan)

        // Subsequent reconcile() calls reuse cached input nodes with 0 directory scans.
        countingSys.listCalls.set(0)
        host.control.setWifiOff(false)
        host.control.setBluetoothOff(false)
        assertEquals(0, countingSys.listCalls.get())
    }

    @Test fun pageShownInvalidatesCapabilitiesCacheAndDiagnosticsReadsFresh() {
        val (countingSys, devDir) = makeInputFixture()
        val shell = CountingShell()
        host = SleepHost(context, shell, InputDevices(countingSys, devDir.path))
        host.pageShown()
        shell.commands.clear()

        assertTrue(host.status().capabilities.root)
        assertEquals(2, shell.commands.size)

        // While staying on the page, capabilities stay cached even if root state changes underneath.
        shell.rootWorks = false
        shell.commands.clear()
        assertTrue(host.status().capabilities.root)
        assertEquals(0, shell.commands.size)

        // diagnostics() bypasses the page cache and reads both capabilities and full switchStates fresh.
        val diag = host.diagnostics()
        assertTrue("diagnostics reflects fresh root=no:\n$diag", "Root: no" in diag)
        assertTrue(shell.count { it == "echo 1" } == 1)
        assertTrue(shell.count { "ble_scan_always_enabled" in it } == 1)

        // Returning to the page (pageShown) invalidates the cache so the next poll picks up the change.
        shell.commands.clear()
        host.pageShown()
        assertFalse(host.status().capabilities.root)
        assertEquals(2, shell.commands.size)

        // Once the page is hidden, status() reads fresh rather than holding onto a closed visit's cache.
        shell.rootWorks = true
        host.pageHidden()
        shell.commands.clear()
        assertTrue(host.status().capabilities.root)
        assertEquals(2, shell.commands.size)
    }

    @Test fun rootThatAnswersAfterThePageOpenedIsSeenAtTheNextPoll() {
        val (countingSys, devDir) = makeInputFixture()
        val shell = CountingShell().apply { rootWorks = false }
        host = SleepHost(context, shell, InputDevices(countingSys, devDir.path))
        host.pageShown()
        assertFalse(host.status().capabilities.root)
        shell.rootWorks = true
        assertTrue(host.status().capabilities.root)
    }

    @Test fun inputDevicesCachesFoundNodesAndReprobesWhenMissing() {
        val sysDir = tmp.newFolder("sys-reprobe")
        val countingSys = CountingDir(sysDir.path)
        val devices = InputDevices(countingSys, "/dev/input")

        // Missing nodes are re-probed until found.
        assertNull(devices.lid())
        assertNull(devices.lid())
        assertEquals(2, countingSys.listCalls.get())

        // Thor Lite fallback name (qpnp_pon) scans once per probe, then caches once found.
        File(sysDir, "event0/device").mkdirs()
        File(sysDir, "event0/device/name").writeText("qpnp_pon\n")
        File(sysDir, "event2/device").mkdirs()
        File(sysDir, "event2/device/name").writeText("hall_switch\n")

        countingSys.listCalls.set(0)
        assertEquals(InputNode("/dev/input/event2", FoundBy.NAME), devices.lid())
        assertEquals(InputNode("/dev/input/event0", FoundBy.NAME), devices.powerButton())
        assertEquals(2, countingSys.listCalls.get())

        repeat(10) {
            assertEquals(InputNode("/dev/input/event2", FoundBy.NAME), devices.lid())
            assertEquals(InputNode("/dev/input/event0", FoundBy.NAME), devices.powerButton())
        }
        assertEquals(2, countingSys.listCalls.get())
    }

    @Test fun batterySessionsCachesOpenAndHistoryAcrossTenPollsAndUpdatesOnMutations() {
        val prefsStore = PrefsSessionStore.open(context)
        val now = System.currentTimeMillis()
        val hour = SleepSession.HOUR_MS
        val sessions100 = (1..100).map { i ->
            SleepSession(now - i * hour - 3 * hour, now - i * hour, 80, 79, 3 * hour, false, 0)
        }
        prefsStore.saveHistory(sessions100)

        val countingStore = CountingSessionStore(prefsStore)
        var wall = now
        var elapsed = 1_000_000L
        var uptime = 500_000L
        var batteryNow = BatteryNow(80, false, 4_000_000, 5_000_000, 5_000_000)
        val source = object : BatterySource {
            override fun read() = batteryNow
            override fun wall() = wall
            override fun elapsed() = elapsed
            override fun uptime() = uptime
        }

        val sessions = BatterySessions(countingStore, source)
        // Before: 10 loadHistory() calls (1,000 JSONObject parses). After: 1 loadHistory() call.
        repeat(10) {
            val view = sessions.view()
            assertEquals(80, view.percent)
            assertNotNull(view.averages)
            assertNotNull(view.last)
        }
        assertEquals(1, countingStore.loadHistoryCalls.get())

        // Mutations update the cache and write through to the store without re-parsing JSON.
        sessions.screenOff()
        assertNotNull(sessions.open())
        assertTrue(sessions.falseWake())
        wall += 4 * hour
        elapsed += 4 * hour
        batteryNow = BatteryNow(78, false, 3_900_000, 5_000_000, 5_000_000)
        val endedAt = sessions.realWake()!!
        sessions.wokenBy(endedAt, WokenBy(WakeCause.POWER_BUTTON))
        assertEquals(WokenBy(WakeCause.POWER_BUTTON), sessions.history().first().wokenBy)
        assertEquals(1, countingStore.loadOpenCalls.get())
        assertEquals(1, countingStore.loadHistoryCalls.get())

        // Persisted store matches memory cache.
        assertEquals(WokenBy(WakeCause.POWER_BUTTON), prefsStore.loadHistory().first().wokenBy)

        sessions.screenOff()
        assertNotNull(sessions.open())
        sessions.clear()
        assertTrue(sessions.history().isEmpty())
        assertNotNull(sessions.open())

        sessions.reset()
        assertNull(sessions.open())
        assertTrue(sessions.history().isEmpty())
        assertNull(prefsStore.loadOpen())
        assertTrue(prefsStore.loadHistory().isEmpty())
    }

    @Test fun androidBatteryCachesDesignCapacityWhileKeepingLiveReadingsFresh() {
        val powerDir = tmp.newFolder("power")
        val fullFile = File(powerDir, "charge_full").apply { writeText("5000000\n") }
        val designFile = File(powerDir, "charge_full_design").apply { writeText("5200000\n") }
        val battery = AndroidBattery(context, powerDir)

        val first = battery.read()
        assertEquals(80, first.percent)
        assertFalse(first.charging)
        assertEquals(5_000_000L, first.fullUah)
        assertEquals(5_200_000L, first.designRawUah)

        // Mutate sysfs files and battery broadcast: design stays cached, live values update.
        designFile.writeText("9999999\n")
        fullFile.writeText("4900000\n")
        sendBattery(level = 75, plugged = BatteryManager.BATTERY_PLUGGED_AC)

        repeat(9) {
            val reading = battery.read()
            assertEquals(75, reading.percent)
            assertTrue(reading.charging)
            assertEquals(4_900_000L, reading.fullUah)
            assertEquals("hardware constant design capacity stays cached", 5_200_000L, reading.designRawUah)
        }
    }

    @Test fun keyMapperStatusQueriesPackageManagerOncePerPoll() {
        val finds = AtomicInteger()
        val installed = mapOf("io.github.sds100.keymapper" to PackageFacts("Key Mapper", "4.7.3", 1))
        val vpn = VpnAndKeys(
            packages = { pkg -> finds.incrementAndGet(); installed[pkg] },
            broadcaster = { _, _ -> true },
            tailscale = { false },
            keyMapperStates = KeyMapperStates(),
            now = { 0L },
            pause = {},
        )

        // Before: 20 lookups (keyMapperPackage + packages.find). After: 10 lookups.
        repeat(10) {
            val status = vpn.keyMapperStatus()
            assertTrue(status.installed)
            assertEquals("4.7.3", status.version)
            assertTrue(status.usable)
        }
        assertEquals(10, finds.get())

        finds.set(0)
        assertNull(vpn.keyMapperBlocker())
        assertEquals(1, finds.get())
    }

    @Test fun batteryAndActivitySubPagePollsRunZeroRootInputSwitchOrAppProbes() {
        val (countingSys, devDir) = makeInputFixture()
        val shell = CountingShell()
        host = SleepHost(context, shell, InputDevices(countingSys, devDir.path))
        host.pageShown()
        shell.commands.clear()
        countingSys.listCalls.set(0)

        // 10 Battery sub-page polls: 0 root calls, 0 /sys/class/input scans, while battery readings stay live.
        val percents = (1..10).map { i ->
            if (i == 5) sendBattery(level = 64, plugged = BatteryManager.BATTERY_PLUGGED_USB)
            host.batteryView().percent
        }
        assertEquals(80, percents[0])
        assertEquals(64, percents[4])
        assertEquals(0, shell.commands.size)
        assertEquals(0, countingSys.listCalls.get())

        // 10 Activity sub-page polls: 0 root calls, 0 /sys/class/input scans, live log updates visible.
        val logSizes = (1..10).map { i ->
            if (i == 5) host.log.write(LogKind.SYSTEM, listOf("Test entry"))
            host.activityLog().size
        }
        assertEquals(0, logSizes[0])
        assertEquals(1, logSizes[4])
        assertEquals(0, shell.commands.size)
        assertEquals(0, countingSys.listCalls.get())
    }
}
