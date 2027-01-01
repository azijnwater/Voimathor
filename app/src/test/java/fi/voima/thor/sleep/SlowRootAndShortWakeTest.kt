package fi.voima.thor.sleep

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import org.robolectric.shadows.ShadowDisplayManager
import java.time.Duration
import java.util.Calendar
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Root that fails or is slow just when the Thor falls asleep or wakes, and a Thor that is only awake for a moment. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SlowRootAndShortWakeTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val cmds: MutableList<String> = Collections.synchronizedList(mutableListOf())
    @Volatile private var failNext: (String) -> Boolean = { false }
    private val resolver get() = app.contentResolver

    /** Root that really writes Android's settings, so what is read later is what was written. */
    private fun answer(cmd: String): String {
        cmds += cmd
        if (failNext(cmd)) error("root failed")
        Regex("""settings put (\w+) (\w+) '(.*)'""").matchEntire(cmd)?.destructured?.let { (space, key, value) ->
            when (space) {
                "global" -> Settings.Global.putString(resolver, key, value)
                "secure" -> Settings.Secure.putString(resolver, key, value)
                else -> Settings.System.putString(resolver, key, value)
            }
        }
        if (cmd.startsWith("settings delete global ")) Settings.Global.putString(resolver, cmd.substringAfterLast(' '), null)
        return when {
            cmd == "echo 1" -> "1"
            "cgroup.procs" in cmd -> "${Regex("/sys/fs/cgroup/uid_\\d+/pid_").find(cmd)!!.value}9"
            else -> ""
        }
    }

    @Before fun setUp() {
        ShadowBuild.setModel("AYN Thor")
        ShadowBuild.setSystemOnChipModel("QCS8550")
        RootClient.shared.transport = RootTransport { answer(it).toByteArray() }
        interactive(true)
        VoimaSleep.reset(app)
        cmds.clear()
    }

    @After fun tearDown() {
        failNext = { false }
        interactive(true)
        VoimaSleep.reset(app)
        RootClient.shared.transport = BinderTransport
    }

    private fun interactive(on: Boolean) = shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(on)

    private fun screen(on: Boolean) {
        interactive(on)
        app.sendBroadcast(Intent(if (on) Intent.ACTION_SCREEN_ON else Intent.ACTION_SCREEN_OFF))
        settle()
    }

    private fun settle() {
        shadowOf(Looper.getMainLooper()).idle()
        val host = VoimaSleep.host(app)
        repeat(2) {
            val done = CountDownLatch(1)
            Handler(host.lidLooper).post { Handler(host.cycleLooper).post { done.countDown() } }
            assertTrue(done.await(5, TimeUnit.SECONDS))
        }
    }

    /** Sleep turned on with [s], without the parts that are on by themselves. */
    private fun host(s: SleepSettings = SleepSettings()): SleepHost {
        VoimaSleep.replaceSettings(app, s.copy(enabled = true, locationOff = false))
        settle()
        return VoimaSleep.host(app)
    }

    private fun install(pkg: String, uid: Int) = shadowOf(app.packageManager).installPackage(
        PackageInfo().apply {
            packageName = pkg
            applicationInfo = ApplicationInfo().apply { packageName = pkg; this.uid = uid; enabled = true }
        },
    )

    private fun runner(record: CycleRecord, root: RootExec = RootExec { cmd -> runCatching { answer(cmd) } }) =
        SleepCycleRunner(app, record, DeviceControls(app, root), ProcessFreezer(app, root))

    private fun failOnce(part: String) {
        failNext = { cmd -> (part in cmd).also { if (it) failNext = { false } } }
    }

    @Test fun oneFailedRootCallAtWakingLeavesNoAppPaused() {
        install("com.example.chat", 10201)
        install("com.example.mail", 10202)
        val host = host(SleepSettings(pausedApps = setOf("com.example.chat", "com.example.mail")))
        screen(on = false)
        assertTrue(Item.PAUSED_APPS in host.record.changes)
        cmds.clear()
        failOnce("echo 0 >")
        screen(on = true)
        assertTrue("the other app isn't kept waiting", cmds.any { "uid_10202" in it && "echo 0 >" in it })
        shadowOf(host.cycleLooper).idleFor(Duration.ofMinutes(1))
        settle()
        assertEquals("still paused a minute after waking", emptyMap<Item, Change>(), host.record.changes)
        assertEquals(2, cmds.count { "uid_10201" in it && "echo 0 >" in it })
    }

    private val saver = SleepSettings(locationOff = false, batterySaverOn = true)

    private fun saverState() = listOf("low_power", "low_power_sticky", "battery_saver_constants").map { Settings.Global.getString(resolver, it) }

    private fun setSaver(constants: String?) {
        Settings.Global.putString(resolver, "low_power", "0")
        Settings.Global.putString(resolver, "low_power_sticky", "0")
        Settings.Global.putString(resolver, "battery_saver_constants", constants)
    }

    /** The charger goes in with the lid closed: Android ends Battery Saver, the Thor wakes and is sent back to sleep. */
    @Test fun aChargerDuringASleepKeepsThePlayersBatterySaverConstants() {
        for (own in listOf("gps_mode=2", null)) for (rootFails in listOf(false, true)) {
            setSaver(own)
            val runner = runner(CycleRecord(MemoryStore()))
            runner.enterSleep(saver)
            assertEquals("1", saverState().first())
            Settings.Global.putString(resolver, "low_power", "0")
            if (rootFails) failOnce("low_power '1'")
            runner.enterSleep(saver)
            runner.restoreRecorded(isRecovery = false)
            assertEquals("own $own, root fails $rootFails", listOf("0", "0", own), saverState())
        }
    }

    @Test fun oneFailedRootCallAtWakingLosesNothingOfBatterySaver() {
        for (part in listOf("low_power '0'", "low_power_sticky", "battery_saver_constants")) {
            setSaver("gps_mode=2")
            val record = CycleRecord(MemoryStore())
            val runner = runner(record)
            runner.enterSleep(saver)
            Settings.Global.putString(resolver, "low_power_sticky", "1")
            failOnce(part)
            repeat(2) { runner.restoreRecorded(isRecovery = false) }
            assertEquals(part, listOf("0", "0", "gps_mode=2"), saverState())
            assertEquals(part, emptyMap<Item, Change>(), record.changes)
        }
    }

    /** Slow for one command: that call and all after it fail until [finish], but the command still does its work. */
    private inner class SlowRoot(private val part: String) : RootExec {
        private var running: String? = null
        private var wasSlow = false

        override fun exec(command: String): Result<String?> {
            if (!wasSlow && part in command) {
                wasSlow = true
                running = command
            }
            return if (running != null) Result.failure(IllegalStateException("slow")) else runCatching { answer(command) }
        }

        fun finish() {
            assertTrue("$part was never sent", wasSlow)
            running?.let(::answer)
            running = null
        }
    }

    @Test fun whatASlowRootCallTurnedOffComesBack() {
        install("com.example.chat", 10201)
        val all = SleepSettings(
            wifiOff = true, bluetoothOff = true, locationOff = true, batterySaverOn = true, deepDoze = true,
            pausedApps = setOf("com.example.chat"),
        )
        // The slow command, and the one that must have come last once the Thor is awake.
        val undoneBy = listOf(
            Triple("cmd wifi set-wifi-enabled disabled", "set-wifi-enabled", "cmd wifi set-wifi-enabled enabled"),
            Triple("cmd bluetooth_manager disable", "bluetooth_manager", "cmd bluetooth_manager enable"),
            Triple("wifi_scan_always_enabled '0'", "wifi_scan_always_enabled", "wifi_scan_always_enabled '1'"),
            Triple("ble_scan_always_enabled '0'", "ble_scan_always_enabled", "ble_scan_always_enabled '1'"),
            Triple("location_mode '0'", "location_mode", "location_mode '3'"),
            Triple("low_power '1'", "low_power '", "low_power '0'"),
            Triple("put device_idle idle_to", "device_idle idle_to", "delete device_idle idle_to"),
            Triple("echo 1 >", "cgroup.freeze", "echo 0 >"),
        )
        for ((slow, about, undo) in undoneBy) {
            setSaver(null)
            for (key in listOf("wifi_on", "bluetooth_on", "wifi_scan_always_enabled", "ble_scan_always_enabled")) Settings.Global.putInt(resolver, key, 1)
            Settings.Secure.putInt(resolver, Settings.Secure.LOCATION_MODE, 3)
            cmds.clear()
            val root = SlowRoot(slow)
            val record = CycleRecord(MemoryStore())
            val runner = runner(record, root)
            runner.enterSleep(all)
            root.finish()
            runner.restoreRecorded(isRecovery = false)
            assertTrue("$slow: ${cmds.last { about in it }}", undo in cmds.last { about in it })
            assertEquals(slow, emptyMap<Item, Change>(), record.changes)
        }
    }

    @Test fun aDozeWindowThatCouldNotBeReadIsLeftAlone() {
        val root = SlowRoot("device_config get device_idle idle_to")
        val runner = runner(CycleRecord(MemoryStore()), root)
        runner.enterSleep(SleepSettings(locationOff = false, deepDoze = true))
        root.finish()
        runner.restoreRecorded(isRecovery = false)
        assertEquals(listOf("device_config get device_idle idle_to"), cmds.filter { "device_config" in it })
    }

    @Test fun tailscaleThatIsStillConnectingIsDisconnectedAgain() {
        install(Tailscale.PACKAGE, 10300)
        val record = CycleRecord(MemoryStore())
        record.put(Item.TAILSCALE, Change(Tailscale.CONNECTED, Tailscale.DISCONNECTED))
        val runner = runner(record)
        runner.restoreRecorded(isRecovery = false)
        assertTrue("not connected yet", Item.TAILSCALE in record.changes)
        repeat(2) { runner.enterSleep(SleepSettings(locationOff = false, tailscale = true)) }
        val sent = shadowOf(app).broadcastIntents.mapNotNull { it.action }.filter { it.startsWith(Tailscale.PACKAGE) }
        assertEquals("once in a sleep", listOf(Tailscale.CONNECT, Tailscale.DISCONNECT), sent)
        assertTrue("and back on waking", Item.TAILSCALE in record.changes)
    }

    private fun later() {
        val host = VoimaSleep.host(app)
        shadowOf(host.lidLooper).idleFor(Duration.ofSeconds(50))
        shadowOf(host.cycleLooper).idleFor(Duration.ofSeconds(50))
        settle()
    }

    /** The charger of a dock wakes the closed Thor right after the last sleep key, and the TV is found a moment later. */
    @Test fun aClosedThorDockedRightAfterItWokeIsInUse() {
        val host = host(SleepSettings(lidStayAsleep = true))
        later()
        host.lidGuard.lidChanged(true)
        screen(on = false)
        assertTrue(host.record.active)
        screen(on = true)
        assertTrue("taken for a wake to undo", host.record.active)
        ShadowDisplayManager.addDisplay("w1920dp-h1080dp")
        settle()
        assertTrue(host.lidGuard.isDocked)
        later()
        assertFalse("still asleep in use", host.record.active)
        assertEquals(1, cmds.count { it == "input keyevent 223" })
    }

    @Suppress("DEPRECATION")
    private fun battery(level: Int, plugged: Boolean) {
        app.sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, level).putExtra(BatteryManager.EXTRA_SCALE, 100)
                .putExtra(BatteryManager.EXTRA_PLUGGED, if (plugged) BatteryManager.BATTERY_PLUGGED_AC else 0),
        )
        settle()
    }

    @Test fun aNearlyEmptyThorTurnsOffAlsoAfterAWakeOutsideTheHours() {
        battery(50, plugged = false)
        val s = SleepSettings(powerOffAt = 5)
        val host = host(s)
        screen(on = false)
        assertTrue(host.record.active)
        // Stands in for the clock: from now on it is outside the hours the player picked.
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY) * 60
        host(s.copy(timeCondition = true, fromMinute = (hour + 180) % 1440, untilMinute = (hour + 240) % 1440))
        // After a wake with the lid closed that was sent back to sleep.
        screen(on = false)
        assertTrue("the same sleep goes on", host.record.active)
        battery(6, plugged = false)
        assertFalse(cmds.any { it == "svc power shutdown" })
        battery(4, plugged = false)
        assertTrue(cmds.any { it == "svc power shutdown" })
    }

    @Test fun forgettingPendingChangesLeavesDirectPowerToTheLid() {
        val host = VoimaSleep.host(app)
        host.record.put(Item.CHARGING_SEPARATION, Change(Change.ON, Change.OFF))
        host.record.put(Item.WIFI, Change(Change.ON, Change.OFF))
        host.record.put(Item.LOCATION, Change("3", "0"))
        VoimaSleep.forgetPendingRestore(app)
        assertEquals(setOf(Item.CHARGING_SEPARATION), host.record.changes.keys)
    }

    @Test fun sleepHeldBackForLongIsNamedOnceInActivity() {
        battery(50, plugged = true)
        val host = host(SleepSettings(notChargingOnly = true))
        repeat(2) {
            screen(on = false)
            for (level in 50..55) battery(level, plugged = true)
            screen(on = true)
        }
        assertEquals("once for each time the screen went off", 2, host.journal.recent().count { "Sleep skipped" in it.steps })
    }

    @Test fun wirelessDebuggingAwayFromWifiIsNamedOnceAWake() {
        val host = host()
        host.record.put(Item.WIRELESS_DEBUGGING, Change(Change.ON, Change.OFF))
        repeat(2) {
            screen(on = false)
            screen(on = true)
            later()
        }
        assertTrue("it still waits", Item.WIRELESS_DEBUGGING in host.record.changes)
        assertEquals(2, host.journal.recent().count { g -> g.steps.any { "waits for Wi-Fi" in it } })
    }

    @Suppress("DEPRECATION")
    private fun radiosTurnedOff(wifiOn: Int, bluetoothOn: Int): List<String> {
        // What Android says of a radio that is off, and also of one that is still starting.
        app.getSystemService(WifiManager::class.java).isWifiEnabled = false
        Settings.Global.putInt(resolver, "wifi_on", wifiOn)
        Settings.Global.putInt(resolver, "bluetooth_on", bluetoothOn)
        cmds.clear()
        val record = CycleRecord(MemoryStore())
        runner(record).enterSleep(SleepSettings(locationOff = false, wifiOff = true, bluetoothOff = true))
        assertEquals("only what was turned off comes back", cmds.isNotEmpty(), record.changes.isNotEmpty())
        return cmds.toList()
    }

    @Test fun radiosThatAreStillStartingGoOffAgain() =
        assertEquals(listOf("cmd wifi set-wifi-enabled disabled", "cmd bluetooth_manager disable"), radiosTurnedOff(1, 1))

    @Test fun radiosThatAreOffStayOffAlsoInAirplaneMode() {
        assertEquals(emptyList<String>(), radiosTurnedOff(0, 0))
        assertEquals(emptyList<String>(), radiosTurnedOff(3, 2))
    }
}
