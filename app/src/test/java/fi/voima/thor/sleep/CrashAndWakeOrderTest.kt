package fi.voima.thor.sleep

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.BinderTransport
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootExec
import fi.voima.thor.core.root.RootTransport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.File
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.InetAddress
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Exhaustive crash-after-every-step, wake-order, player-off-stays-off, and edge-case tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CrashAndWakeOrderTest {
    @get:Rule val tmp = TemporaryFolder()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before fun setUp() {
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        VoimaSleep.reset(app)
    }

    @After fun tearDown() {
        VoimaSleep.reset(app)
        RootClient.shared.transport = BinderTransport
    }

    /** Simulated device state mutated by root commands so we can kill after any N-th command. */
    private class FakeDevice(
        var wifi: Boolean,
        var wifiScan: Boolean,
        var bt: Boolean,
        var bleScan: Boolean,
        var location: Int,
        var batterySaver: Boolean,
        var batterySaverConst: String? = "gps_mode=2",
        var deepDoze: Boolean = false,
        var dozeEnabled: Boolean = false,
        var idleTo: String? = null,
        var idleCompile: String = "speed-profile|2",
        var frozenUids: MutableSet<Int> = mutableSetOf(),
    ) {
        val commands = mutableListOf<String>()
        var failAfter: Int = Int.MAX_VALUE
        private var count = 0

        fun exec(): RootExec = RootExec { cmd ->
            count++
            if (count > failAfter) return@RootExec Result.failure(IllegalStateException("killed"))
            commands += cmd
            when {
                cmd == "cmd wifi set-wifi-enabled disabled" -> { wifi = false; Result.success("") }
                cmd == "cmd wifi set-wifi-enabled enabled" -> { wifi = true; Result.success("") }
                cmd == "cmd bluetooth_manager disable" -> { bt = false; Result.success("") }
                cmd == "cmd bluetooth_manager enable" -> { bt = true; Result.success("") }
                cmd.startsWith("settings put global wifi_scan_always_enabled ") -> { wifiScan = "'1'" in cmd; Result.success("") }
                cmd.startsWith("settings put global ble_scan_always_enabled ") -> { bleScan = "'1'" in cmd; Result.success("") }
                cmd.startsWith("settings put secure location_mode ") -> {
                    location = cmd.substringAfter("'").substringBefore("'").toInt()
                    Result.success("")
                }
                cmd.startsWith("settings put global low_power ") -> { batterySaver = "'1'" in cmd; Result.success("") }
                cmd.startsWith("settings put global battery_saver_constants ") -> {
                    batterySaverConst = cmd.substringAfter("'").substringBefore("'")
                    Result.success("")
                }
                cmd == "settings delete global battery_saver_constants" -> { batterySaverConst = null; Result.success("") }
                cmd.startsWith("device_config put device_idle idle_to ") -> { idleTo = cmd.substringAfterLast(' '); Result.success("") }
                cmd == "device_config delete device_idle idle_to" -> { idleTo = null; Result.success("") }
                cmd == "device_config get device_idle idle_to" -> Result.success(idleTo)
                cmd.startsWith("echo \"$(getprop pm.dexopt.bg-dexopt)") -> Result.success(idleCompile)
                cmd == "setprop dalvik.vm.dexopt.thermal-cutoff 0; setprop pm.dexopt.bg-dexopt speed" -> { idleCompile = "speed|0"; Result.success("") }
                cmd == "setprop pm.dexopt.bg-dexopt 'speed-profile'; setprop dalvik.vm.dexopt.thermal-cutoff '2'" -> {
                    idleCompile = "speed-profile|2"
                    Result.success("")
                }
                cmd == "dumpsys deviceidle enabled deep" -> Result.success(if (dozeEnabled) "1" else "0")
                cmd == "dumpsys deviceidle enable deep" -> { dozeEnabled = true; Result.success("") }
                cmd == "dumpsys deviceidle disable deep" -> { dozeEnabled = false; deepDoze = false; Result.success("") }
                cmd == "dumpsys deviceidle force-idle deep" && !dozeEnabled -> Result.success("Unable to go deep idle; not enabled")
                cmd == "dumpsys deviceidle force-idle deep" -> { deepDoze = true; Result.success("Now forced in to deep idle mode") }
                cmd == "dumpsys deviceidle unforce" -> { deepDoze = false; Result.success("") }
                "cgroup.procs" in cmd -> {
                    val uid = Regex("""uid_(\d+)""").find(cmd)?.groupValues?.get(1)?.toInt() ?: 0
                    Result.success("/sys/fs/cgroup/uid_$uid/pid_999")
                }
                "echo 1 >" in cmd -> {
                    val uid = Regex("""uid_(\d+)""").find(cmd)?.groupValues?.get(1)?.toInt() ?: 0
                    frozenUids += uid
                    Result.success("")
                }
                "echo 0 >" in cmd -> {
                    val uid = Regex("""uid_(\d+)""").find(cmd)?.groupValues?.get(1)?.toInt() ?: 0
                    frozenUids -= uid
                    Result.success("")
                }
                else -> Result.success("")
            }
        }
    }

    private fun installFakeApp(pkg: String, uid: Int) {
        shadowOf(app.packageManager).installPackage(
            PackageInfo().apply {
                packageName = pkg
                applicationInfo = ApplicationInfo().apply { packageName = pkg; this.uid = uid; enabled = true }
            },
        )
    }

    @Test fun crashAfterEveryStepOfSleepRestoresAllAndKeepsPlayerOffItemsOff() {
        installFakeApp("com.example.chat", 10201)
        val settings = SleepSettings(
            enabled = true,
            wifiOff = true,
            bluetoothOff = true,
            locationOff = true,
            batterySaverOn = true,
            deepDoze = true,
            pauseGame = false,
            pausedApps = setOf("com.example.chat"),
        )

        // Player had Wi-Fi ON, Location 3, Battery Saver OFF, Bluetooth OFF (player-off must stay OFF!).
        for (killAt in 1..30) {
            val dev = FakeDevice(
                wifi = true,
                wifiScan = true,
                bt = false, // player had BT off!
                bleScan = false, // player had BLE scan off!
                location = 3,
                batterySaver = false,
                batterySaverConst = "gps_mode=2",
            )
            @Suppress("DEPRECATION")
            app.getSystemService(WifiManager::class.java).isWifiEnabled = true
            Settings.Global.putInt(app.contentResolver, "wifi_scan_always_enabled", 1)
            Settings.Global.putInt(app.contentResolver, "ble_scan_always_enabled", 0)
            Settings.Secure.putInt(app.contentResolver, Settings.Secure.LOCATION_MODE, 3)
            Settings.Global.putInt(app.contentResolver, "low_power", 0)
            Settings.Global.putString(app.contentResolver, "battery_saver_constants", "gps_mode=2")

            val store = MemoryStore()
            dev.failAfter = killAt
            val runner1 = SleepCycleRunner(app, CycleRecord(store), DeviceControls(app, dev.exec()), ProcessFreezer(app, dev.exec()))
            runner1.enterSleep(settings)

            // Simulate process restart with fresh CycleRecord reading the durable store and root healthy again.
            dev.failAfter = Int.MAX_VALUE
            val recoveredRecord = CycleRecord(store)
            val runner2 = SleepCycleRunner(app, recoveredRecord, DeviceControls(app, dev.exec()), ProcessFreezer(app, dev.exec()))
            runner2.restoreRecorded(isRecovery = true)
            recoveredRecord.setActive(false)

            assertTrue("killAt=$killAt: Wi-Fi must be back on", dev.wifi)
            assertTrue("killAt=$killAt: Wi-Fi scan must be back on", dev.wifiScan)
            assertFalse("killAt=$killAt: player-off Bluetooth must stay off", dev.bt)
            assertFalse("killAt=$killAt: player-off BLE scan must stay off", dev.bleScan)
            assertEquals("killAt=$killAt: location must be restored", 3, dev.location)
            assertFalse("killAt=$killAt: Battery Saver must be back off", dev.batterySaver)
            assertEquals("killAt=$killAt: custom battery_saver_constants preserved", "gps_mode=2", dev.batterySaverConst)
            assertFalse("killAt=$killAt: Deep Doze must be unforced", dev.deepDoze)
            assertEquals("killAt=$killAt: Doze windows restored", null, dev.idleTo)
            assertFalse("killAt=$killAt: Doze is off again, as AYN ships it", dev.dozeEnabled)
            assertEquals("killAt=$killAt: Android compiles as before", "speed-profile|2", dev.idleCompile)
            assertTrue("killAt=$killAt: no frozen apps left", dev.frozenUids.isEmpty())
            assertTrue("killAt=$killAt: ledger must be empty after recovery", recoveredRecord.changes.isEmpty())
        }
    }

    @Test fun crashAfterEveryStepOfWakeRecoversAllRemainingItems() {
        installFakeApp("com.example.chat", 10201)
        val settings = SleepSettings(
            enabled = true,
            wifiOff = true,
            bluetoothOff = true,
            locationOff = true,
            batterySaverOn = true,
            deepDoze = true,
            pausedApps = setOf("com.example.chat"),
        )

        for (killAt in 1..20) {
            val dev = FakeDevice(
                wifi = true,
                wifiScan = true,
                bt = true,
                bleScan = true,
                location = 3,
                batterySaver = false,
            )
            @Suppress("DEPRECATION")
            app.getSystemService(WifiManager::class.java).isWifiEnabled = true
            Settings.Global.putInt(app.contentResolver, "wifi_scan_always_enabled", 1)
            Settings.Global.putInt(app.contentResolver, "ble_scan_always_enabled", 1)
            Settings.Secure.putInt(app.contentResolver, Settings.Secure.LOCATION_MODE, 3)
            Settings.Global.putInt(app.contentResolver, "low_power", 0)
            Settings.Global.putString(app.contentResolver, "battery_saver_constants", "gps_mode=2")

            val store = MemoryStore()
            val sleepRunner = SleepCycleRunner(app, CycleRecord(store), DeviceControls(app, dev.exec()), ProcessFreezer(app, dev.exec()))
            sleepRunner.enterSleep(settings)

            // Crash mid-wake after killAt commands.
            dev.failAfter = dev.commands.size + killAt
            val wakeRunner = SleepCycleRunner(app, CycleRecord(store), DeviceControls(app, dev.exec()), ProcessFreezer(app, dev.exec()))
            wakeRunner.restoreRecorded(isRecovery = false)

            // Restart and finish recovery.
            dev.failAfter = Int.MAX_VALUE
            val finalRecord = CycleRecord(store)
            val recoveryRunner = SleepCycleRunner(app, finalRecord, DeviceControls(app, dev.exec()), ProcessFreezer(app, dev.exec()))
            recoveryRunner.restoreRecorded(isRecovery = true)

            assertTrue("wake killAt=$killAt: Wi-Fi back", dev.wifi)
            assertEquals("wake killAt=$killAt: location back", 3, dev.location)
            assertFalse("wake killAt=$killAt: Battery Saver off", dev.batterySaver)
            assertFalse("wake killAt=$killAt: Deep Doze off", dev.deepDoze)
            assertTrue("wake killAt=$killAt: no frozen apps", dev.frozenUids.isEmpty())
            assertTrue("wake killAt=$killAt: ledger empty", finalRecord.changes.isEmpty())
        }
    }

    @Test fun wakeThawsGameFirstAndRequestsWifiBeforeDozeAndBluetooth() {
        val dev = FakeDevice(wifi = false, wifiScan = false, bt = false, bleScan = false, location = 0, batterySaver = true, deepDoze = true)
        val store = MemoryStore()
        val rec = CycleRecord(store)
        rec.put(Item.GAME, Change("com.example.game:10300", "frozen"))
        rec.put(Item.WIFI, Change(Change.ON, Change.OFF))
        rec.put(Item.DEEP_DOZE, Change(Change.OFF, Change.ON))
        rec.put(Item.BLUETOOTH, Change(Change.ON, Change.OFF))
        rec.put(Item.LOCATION, Change("3", "0"))
        rec.put(Item.BATTERY_SAVER, Change(Change.OFF, Change.ON))

        val runner = SleepCycleRunner(app, rec, DeviceControls(app, dev.exec()), ProcessFreezer(app, dev.exec()))
        runner.restoreRecorded(isRecovery = false)

        val thawIdx = dev.commands.indexOfFirst { "echo 0 >" in it }
        val wifiIdx = dev.commands.indexOfFirst { it == "cmd wifi set-wifi-enabled enabled" }
        val dozeIdx = dev.commands.indexOfFirst { it == "dumpsys deviceidle unforce" }
        val btIdx = dev.commands.indexOfFirst { it == "cmd bluetooth_manager enable" }

        assertTrue("game thawed first: $thawIdx < $wifiIdx", thawIdx in 0 until wifiIdx)
        assertTrue("Wi-Fi requested before Doze ends: $wifiIdx < $dozeIdx", wifiIdx < dozeIdx)
        assertTrue("Doze ends before Bluetooth: $dozeIdx < $btIdx", dozeIdx < btIdx)
    }

    @Test fun dozeIsSwitchedOnForTheSleepAndOffAgainOnAStockThor() {
        val dev = FakeDevice(wifi = false, wifiScan = false, bt = false, bleScan = false, location = 0, batterySaver = false)
        val record = CycleRecord(MemoryStore())
        val runner = SleepCycleRunner(app, record, DeviceControls(app, dev.exec()), ProcessFreezer(app, dev.exec()))

        assertTrue("Deep Doze on" in runner.enterSleep(SleepSettings(deepDoze = true, locationOff = false)))
        assertTrue(dev.deepDoze)
        assertEquals("86400000", dev.idleTo)
        assertEquals("speed|0", dev.idleCompile)

        runner.restoreRecorded(isRecovery = false)
        assertFalse(dev.deepDoze)
        assertFalse(dev.dozeEnabled)
        assertEquals(null, dev.idleTo)
        assertEquals("speed-profile|2", dev.idleCompile)
    }

    @Test fun dozeThatAnotherAppSwitchedOnStaysOn() {
        val dev = FakeDevice(
            wifi = false, wifiScan = false, bt = false, bleScan = false, location = 0, batterySaver = false,
            dozeEnabled = true, idleTo = "21600000",
        )
        val record = CycleRecord(MemoryStore())
        val runner = SleepCycleRunner(app, record, DeviceControls(app, dev.exec()), ProcessFreezer(app, dev.exec()))
        runner.enterSleep(SleepSettings(deepDoze = true, locationOff = false))
        runner.restoreRecorded(isRecovery = false)
        assertTrue(dev.dozeEnabled)
        assertEquals("21600000", dev.idleTo)
    }

    @Test fun aSecondScreenOffInTheSameSleepKeepsWhatWasThereBefore() {
        val dev = FakeDevice(
            wifi = false, wifiScan = false, bt = false, bleScan = false, location = 0, batterySaver = false, idleTo = "21600000",
        )
        val record = CycleRecord(MemoryStore())
        val runner = SleepCycleRunner(app, record, DeviceControls(app, dev.exec()), ProcessFreezer(app, dev.exec()))
        repeat(2) { runner.enterSleep(SleepSettings(deepDoze = true, locationOff = false)) }
        assertTrue(dev.deepDoze)
        runner.restoreRecorded(isRecovery = false)
        assertEquals("21600000", dev.idleTo)
        assertFalse(dev.dozeEnabled)
    }

    @Test fun aSecondScreenOffThatFailsHalfwayLeavesNoAppFrozen() {
        installFakeApp("com.example.chat", 10201)
        installFakeApp("com.example.mail", 10202)
        installFakeApp("com.example.sync", 10203)
        val settings = SleepSettings(locationOff = false, pausedApps = setOf("com.example.chat", "com.example.mail", "com.example.sync"))
        for (killAt in 0..8) {
            val dev = FakeDevice(wifi = false, wifiScan = false, bt = false, bleScan = false, location = 0, batterySaver = false)
            val store = MemoryStore()
            val runner = SleepCycleRunner(app, CycleRecord(store), DeviceControls(app, dev.exec()), ProcessFreezer(app, dev.exec()))
            runner.enterSleep(settings)
            assertEquals(setOf(10201, 10202, 10203), dev.frozenUids)

            dev.failAfter = dev.commands.size + killAt
            runner.enterSleep(settings)

            dev.failAfter = Int.MAX_VALUE
            val recovered = CycleRecord(store)
            SleepCycleRunner(app, recovered, DeviceControls(app, dev.exec()), ProcessFreezer(app, dev.exec())).restoreRecorded(isRecovery = true)
            assertEquals("killAt=$killAt", emptySet<Int>(), dev.frozenUids)
            assertTrue("killAt=$killAt", recovered.changes.isEmpty())
        }
    }

    @Test fun conditionHeldBackReChecksWhenUnpluggedWhileScreenOff() {
        val cmds = Collections.synchronizedList(mutableListOf<String>())
        val wifi = app.getSystemService(WifiManager::class.java)
        RootClient.shared.transport = RootTransport { cmd ->
            cmds += cmd
            if (cmd == "cmd wifi set-wifi-enabled disabled") {
                @Suppress("DEPRECATION")
                wifi.isWifiEnabled = false
            }
            "".toByteArray()
        }
        @Suppress("DEPRECATION")
        wifi.isWifiEnabled = true
        @Suppress("DEPRECATION")
        app.sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED)
                .putExtra(BatteryManager.EXTRA_LEVEL, 50)
                .putExtra(BatteryManager.EXTRA_SCALE, 100)
                .putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_AC),
        )
        VoimaSleep.replaceSettings(app, SleepSettings(enabled = true, wifiOff = true, locationOff = false, notChargingOnly = true))
        drainSleepThreads()

        // Screen off while plugged in -> skipped.
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(false)
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
        drainSleepThreads()
        assertFalse("sleep held back while charging", VoimaSleep.host(app).record.active)

        // Unplug while screen is still off -> re-checks and enters sleep.
        @Suppress("DEPRECATION")
        app.sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED)
                .putExtra(BatteryManager.EXTRA_LEVEL, 50)
                .putExtra(BatteryManager.EXTRA_SCALE, 100)
                .putExtra(BatteryManager.EXTRA_PLUGGED, 0),
        )
        app.sendBroadcast(Intent(Intent.ACTION_POWER_DISCONNECTED))
        shadowOf(Looper.getMainLooper()).idle()
        drainSleepThreads()
        assertTrue("sleep entered after unplug", VoimaSleep.host(app).record.active)
        assertFalse(wifi.isWifiEnabled)
    }

    @Test fun forgetWirelessDebuggingClearsPendingRestore() {
        val host = VoimaSleep.host(app)
        host.record.put(Item.WIRELESS_DEBUGGING, Change(Change.ON, Change.OFF))
        VoimaSleep.forgetWirelessDebugging(app)
        assertFalse(Item.WIRELESS_DEBUGGING in host.record.changes)
    }

    private fun attachWifiIpv4() {
        val cm = shadowOf(app.getSystemService(ConnectivityManager::class.java))
        val net = ShadowNetwork.newInstance(88)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        cm.addNetwork(net, null)
        cm.setNetworkCapabilities(net, caps)
        val link = LinkAddress::class.java.getDeclaredConstructor(InetAddress::class.java, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.newInstance(InetAddress.getByName("192.168.1.42"), 24)
        cm.setLinkProperties(net, LinkProperties().apply { setLinkAddresses(listOf(link)) })
    }

    @Test fun wirelessDebuggingRetriesOnUnreadableXmlAndRestoresOnTrustedOrSameNetwork() {
        attachWifiIpv4()
        val homeBssid = "aa:bb:cc:dd:ee:01"
        val otherBssid = "aa:bb:cc:dd:ee:99"
        var currentBssid = homeBssid
        var xmlReply: String? = null // First try: empty/unreadable!
        var portReply = "37891"

        val root = RootExec { cmd ->
            when {
                "cmd wifi status" in cmd -> Result.success("BSSID: $currentBssid")
                "abx2xml" in cmd || "adb_temp_keys.xml" in cmd -> Result.success(xmlReply)
                "settings put global adb_wifi_enabled '1'" in cmd -> {
                    Settings.Global.putInt(app.contentResolver, "adb_wifi_enabled", 1)
                    Result.success("")
                }
                "getprop service.adb.tls.port" in cmd -> Result.success(portReply)
                else -> Result.success("")
            }
        }
        val controls = DeviceControls(app, root)
        val store = MemoryStore()
        val rec = CycleRecord(store)
        val runner = SleepCycleRunner(app, rec, controls, ProcessFreezer(app, root))

        // 1. Unreadable XML must NEVER drop WIRELESS_DEBUGGING from the ledger.
        Settings.Global.putInt(app.contentResolver, "adb_wifi_enabled", 0)
        rec.put(Item.WIRELESS_DEBUGGING, Change(Change.ON, Change.OFF))
        val step1 = runner.restoreRecorded(isRecovery = true)
        assertTrue("unreadable XML keeps item for retry", Item.WIRELESS_DEBUGGING in rec.changes)
        assertEquals(listOf("Wireless debugging waits for Wi-Fi"), step1)

        // 2. Readable XML with matching BSSID restores wireless debugging and verifies port.
        xmlReply = "<?xml version='1.0'?><keyStore version=\"1\"><wifiAP bssid=\"AA:BB:CC:DD:EE:01\" /></keyStore>"
        val step2 = runner.restoreRecorded(isRecovery = true)
        assertFalse("restored item cleared", Item.WIRELESS_DEBUGGING in rec.changes)
        assertEquals(listOf("Wireless debugging back on"), step2)
        assertEquals(1, Settings.Global.getInt(app.contentResolver, "adb_wifi_enabled", 0))
        assertTrue("no BSSID leaked in log", step2.none { homeBssid in it.lowercase() })

        // 3. Valid XML without BSSID, but SAME network as recorded at sleep -> still restores.
        Settings.Global.putInt(app.contentResolver, "adb_wifi_enabled", 0)
        xmlReply = "<?xml version='1.0'?><keyStore version=\"1\"></keyStore>"
        rec.put(Item.WIRELESS_DEBUGGING, Change(homeBssid, Change.OFF))
        val step3 = runner.restoreRecorded(isRecovery = true)
        assertFalse(Item.WIRELESS_DEBUGGING in rec.changes)
        assertEquals(listOf("Wireless debugging back on"), step3)

        // 4. Valid XML without BSSID on a DIFFERENT network -> stays off and clears ledger.
        Settings.Global.putInt(app.contentResolver, "adb_wifi_enabled", 0)
        currentBssid = otherBssid
        rec.put(Item.WIRELESS_DEBUGGING, Change(homeBssid, Change.OFF))
        val step4 = runner.restoreRecorded(isRecovery = true)
        assertFalse(Item.WIRELESS_DEBUGGING in rec.changes)
        assertEquals(listOf("Wireless debugging stays off"), step4)
        assertEquals(0, Settings.Global.getInt(app.contentResolver, "adb_wifi_enabled", 0))
    }

    @Test fun lidChargeThroughEventStreamSurvivesAppKillAndRestoresDirectPower() {
        val store = MemoryStore()
        var directPower = true
        val sepSwitch = object : Switch {
            override fun read() = directPower
            override fun set(on: Boolean): Boolean { directPower = on; return true }
        }
        val settings = SleepSettings(enabled = true, lidCharge = true)

        // Process 1: feed SW_LID=1 (closed) through LidEventMonitor -> LidGuard.
        val out1 = PipedOutputStream()
        val in1 = PipedInputStream(out1)
        val guard1 = LidGuard({ settings }, CycleRecord(store), sepSwitch, SleepKey { true }, FakeClock(), SleepLog { _, _ -> }, {})
        guard1.start(closed = false, docked = false, awake = true)
        val closedLatch = CountDownLatch(1)
        val mon1 = LidEventMonitor(
            devicePath = { "/dev/input/event3" },
            fifoFile = File(tmp.root, "lid1.fifo"),
            openStream = {
                object : LidEventMonitor.LidStream {
                    override val input: InputStream = in1
                    override fun close() { runCatching { in1.close() } }
                }
            },
            readCurrentState = { false },
            onLidState = { closed ->
                guard1.lidChanged(closed)
                if (closed) closedLatch.countDown()
            },
        )
        mon1.start()
        try {
            out1.write(LidEventMonitor.encodeEvent(LidEventMonitor.EV_SW, LidEventMonitor.SW_LID, 1))
            out1.flush()
            assertTrue(closedLatch.await(3, TimeUnit.SECONDS))
        } finally {
            mon1.stop()
            runCatching { out1.close() }
        }
        assertFalse("Direct Power Supply turned off while lid closed", directPower)
        assertTrue(Item.CHARGING_SEPARATION in CycleRecord(store).changes)

        // Simulate app kill + restart: fresh CycleRecord & LidGuard, feed SW_LID=0 (open).
        val out2 = PipedOutputStream()
        val in2 = PipedInputStream(out2)
        val guard2 = LidGuard({ settings }, CycleRecord(store), sepSwitch, SleepKey { true }, FakeClock(), SleepLog { _, _ -> }, {})
        guard2.start(closed = true, docked = false, awake = false)
        val openLatch = CountDownLatch(1)
        val mon2 = LidEventMonitor(
            devicePath = { "/dev/input/event3" },
            fifoFile = File(tmp.root, "lid2.fifo"),
            openStream = {
                object : LidEventMonitor.LidStream {
                    override val input: InputStream = in2
                    override fun close() { runCatching { in2.close() } }
                }
            },
            readCurrentState = { true },
            onLidState = { closed ->
                guard2.lidChanged(closed)
                if (!closed) openLatch.countDown()
            },
        )
        mon2.start()
        try {
            out2.write(LidEventMonitor.encodeEvent(LidEventMonitor.EV_SW, LidEventMonitor.SW_LID, 0))
            out2.flush()
            assertTrue(openLatch.await(3, TimeUnit.SECONDS))
        } finally {
            mon2.stop()
            runCatching { out2.close() }
        }
        assertTrue("Direct Power Supply restored after kill + lid open", directPower)
        assertFalse(Item.CHARGING_SEPARATION in CycleRecord(store).changes)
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
