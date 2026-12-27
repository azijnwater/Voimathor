package fi.voima.thor.sleep

import fi.voima.thor.core.root.RootExec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class Died : RuntimeException()

/**
 * A Thor on a fake clock behind the root shell. Bluetooth takes as long to come on as measured on a Thor, and so does
 * Wi-Fi. A root call costs [rootMs]. Every change must be in the record first.
 */
private class FakeThor(var settings: SleepSettings) : SleepDevice {
    val store = MemoryStore()
    var now = 0L
    var rootMs = 50L
    var bluetoothMs = 2_550L
    var wifiMs = 1_100L

    var screen = true
    var falseWake = false
    var saver = false
    var themeFollows = true
    var location = true
    var wifiScan = true
    var bluetoothScan = true
    var deep = false
    var forced = false
    val windows = mutableMapOf<String, String>()
    private var wifiAt: Long? = 0
    private var bluetoothAt: Long? = 0
    val wifi get() = wifiAt?.let { now >= it } ?: false
    val bluetooth get() = bluetoothAt?.let { now >= it } ?: false

    /** Commands that fail, by how they start. */
    val failing = mutableSetOf<String>()
    /** The next command that starts like this hangs until the root client gives up; root answers again [hangMs] later. */
    var hangsOn: String? = null
    var hangMs = 2_000L
    private var hungUntil = 0L
    /** Called before each root call and wait. */
    var onStep: (String) -> Unit = {}
    /** The process ends at this step, counted from 1. */
    var diesAt = Int.MAX_VALUE
    var steps = 0
    private var dead = false

    val commands = mutableListOf<Pair<Long, String>>()
    val log = mutableListOf<Pair<LogKind, List<String>>>()
    var dozeReleasedAt = 0L
    var appsAt = 0L
    lateinit var cycle: SleepCycle

    override fun screenOn() = screen
    override fun pluggedIn() = false

    fun setRadios(wifi: Boolean, bluetooth: Boolean) {
        wifiAt = 0L.takeIf { wifi }
        bluetoothAt = 0L.takeIf { bluetooth }
    }

    private fun step(what: String) {
        if (dead) throw Died()
        onStep(what)
        if (++steps >= diesAt) {
            dead = true
            store.allowSave = false
            throw Died()
        }
    }

    private val pause = Pause { step("wait"); now += it }

    private val shell = RootExec { command ->
        step(command)
        if (now < hungUntil) return@RootExec Result.failure(IllegalStateException("hung"))
        if (hangsOn?.let(command::startsWith) == true) {
            hangsOn = null
            now += 8_000
            hungUntil = now + hangMs
            return@RootExec Result.failure(IllegalStateException("timeout"))
        }
        now += rootMs
        commands += now to command
        if (failing.any(command::startsWith)) Result.failure(IllegalStateException("failed")) else Result.success(run(command))
    }

    private fun recorded(item: Item) = assertTrue("$item changed before it was recorded", item in store.state.changes)

    private fun run(c: String): String? {
        when {
            c.startsWith("cmd bluetooth_manager") -> {
                recorded(Item.BLUETOOTH)
                bluetoothAt = if (c.endsWith("enable")) bluetoothAt ?: (now + bluetoothMs) else null
            }
            c.startsWith("cmd wifi set-wifi-enabled") -> {
                recorded(Item.WIFI)
                wifiAt = if (c.endsWith("enabled")) wifiAt ?: (now + wifiMs) else null
            }
            c.startsWith("cmd wifi set-scan") -> wifiScan = c.endsWith("enabled")
            c.startsWith("cmd power set-mode") -> saver = c.endsWith("1")
            c == "settings get global low_power" -> return if (saver) "1" else "0"
            c.startsWith("theme get") -> return if (themeFollows) "1" else "0"
            c.startsWith("theme put") -> themeFollows = c.endsWith("1")
            c.startsWith("cmd location") -> location = c.endsWith("true")
            c.startsWith("blescan get") -> return if (bluetoothScan) "1" else "0"
            c.startsWith("blescan put") -> bluetoothScan = c.endsWith("1")
            c == RootDoze.FORCE -> { recorded(Item.DEEP_DOZE); now += 1_000; forced = deep }
            c == "dumpsys deviceidle enable deep" -> { recorded(Item.DEEP_DOZE); deep = true }
            c == "dumpsys deviceidle disable deep" -> { deep = false; forced = false }
            c == "dumpsys deviceidle unforce" -> { forced = false; dozeReleasedAt = now }
            c.startsWith("dumpsys deviceidle |") -> return "mDeepEnabled=$deep mForceIdle=$forced"
            c.startsWith("echo =\$(device_config get") -> return "=" + (windows[c.dropLast(1).substringAfterLast(' ')] ?: "null")
            c.startsWith("device_config put") -> { recorded(Item.DOZE_WINDOWS); c.split(' ').let { windows[it[3]] = it[4] } }
            c.startsWith("device_config delete") -> windows.remove(c.substringAfterLast(' '))
            else -> error("unexpected command: $c")
        }
        return null
    }

    init { startProcess() }

    /** A new process over the same record and the same Thor. */
    fun startProcess() {
        dead = false
        diesAt = Int.MAX_VALUE
        steps = 0
        store.allowSave = true
        val switches = SleepSwitches(
            wifi = RootSwitch(shell, { wifi }, { "cmd wifi set-wifi-enabled ${if (it) "enabled" else "disabled"}" }, pause),
            bluetooth = RootSwitch(shell, { bluetooth }, { "cmd bluetooth_manager ${if (it) "enable" else "disable"}" }, pause),
            batterySaver = RootSwitch(shell, { saver }, { "cmd power set-mode ${if (it) 1 else 0}" }, pause, { shell.readFlag("settings get global low_power") }),
            location = RootSwitch(shell, { location }, { "cmd location set-location-enabled $it" }, pause),
            wifiScan = RootSwitch(shell, { wifiScan }, { "cmd wifi set-scan-always-available ${if (it) "enabled" else "disabled"}" }, pause),
            bluetoothScan = RootSwitch(shell, { shell.readFlag("blescan get") }, { "blescan put ${if (it) 1 else 0}" }, pause),
            saverTheme = RootSwitch(shell, { shell.readFlag("theme get") }, { "theme put ${if (it) 1 else 0}" }, pause),
        )
        val parts = object : SleepSteps {
            override fun isFalseWake() = falseWake
            override fun giveBack(record: CycleRecord, log: MutableList<String>) {
                step("apps")
                appsAt = now
                log += "Apps back"
            }
        }
        cycle = SleepCycle(
            { settings }, this, switches, CycleRecord(store),
            object : DelayTimer {
                override fun schedule(ms: Long, kind: DelayKind) {}
                override fun cancel() {}
            },
            { kind, lines -> log += kind to lines }, pause, parts, DeepDoze(RootDoze(shell)),
        )
    }

    fun sleep() {
        now = maxOf(now, hungUntil)
        screen = false
        cycle.screenOff()
    }

    /** Wakes with the clock at 0, so every time after it is a time since the screen came on. */
    fun wake() {
        commands.clear()
        now = 0
        hungUntil = 0
        screen = true
        cycle.screenOn()
    }

    fun sentAt(command: String) = commands.first { it.second.startsWith(command) }.first
    fun lastLines() = log.last().second

    /** Everything as it was before the sleep, and nothing left to give back. */
    fun assertAllBack(why: String = "", wifi: Boolean = true, bluetooth: Boolean = true) {
        assertEquals("$why Wi-Fi", wifi, this.wifi)
        assertEquals("$why Bluetooth", bluetooth, this.bluetooth)
        assertTrue("$why the rest", !saver && themeFollows && location && wifiScan && bluetoothScan)
        assertFalse("$why Doze", deep || forced)
        assertTrue("$why windows", windows.isEmpty())
        assertEquals(why, CycleState(), store.state)
    }

    fun assertAsleep() {
        assertTrue(!wifi && !bluetooth && saver && !location && forced)
        assertEquals(Change(Change.ON, Change.OFF), store.state.changes[Item.WIFI])
        assertEquals(Change(Change.ON, Change.OFF), store.state.changes[Item.BLUETOOTH])
    }
}

private const val BT_ON = "cmd bluetooth_manager enable"
private const val WIFI_ON = "cmd wifi set-wifi-enabled enabled"

/** Giving back after a wake: what is waited for, how long it takes, and that nothing is lost when it goes wrong. */
class WakeOrderTest {
    private val suggested = SleepSettings.SUGGESTED.copy(enabled = true)

    private fun asleep(settings: SleepSettings = suggested, prepare: FakeThor.() -> Unit = {}): FakeThor =
        FakeThor(settings).apply { prepare(); cycle.start(); sleep() }

    @Test fun dozeAndWifiDontWaitForBluetooth() {
        val t = asleep()
        t.assertAsleep()
        t.wake()
        println(
            "WAKE doze ${t.dozeReleasedAt}, bluetooth sent ${t.sentAt(BT_ON)}, wifi sent ${t.sentAt(WIFI_ON)}, " +
                "apps ${t.appsAt}, all ${t.now}, root calls ${t.commands.size}",
        )
        t.assertAllBack()
        val bluetoothOn = t.sentAt(BT_ON) + t.bluetoothMs
        assertEquals("Doze ends right after the radios are asked for", t.sentAt(WIFI_ON) + 2 * t.rootMs, t.dozeReleasedAt)
        assertEquals("Wi-Fi's command follows Bluetooth's", t.sentAt(BT_ON) + t.rootMs, t.sentAt(WIFI_ON))
        assertTrue("apps come back while Bluetooth is still coming on", t.appsAt < bluetoothOn)
        assertTrue("Bluetooth is the only thing left to wait for", t.now <= bluetoothOn + RootSwitch.POLL_MS)
        assertEquals("one command each", 2, t.commands.count { it.second == BT_ON || it.second == WIFI_ON })
        assertEquals(
            listOf(
                "Battery Saver back off", "Dark theme with Battery Saver back on", "Bluetooth back on", "Wi-Fi back on",
                "Location back on", "Deep Doze off", "Doze windows back", "Apps back",
            ),
            t.lastLines(),
        )
    }

    @Test fun bluetoothThatNeverComesOnHoldsNothingBack() {
        val t = asleep()
        t.bluetoothMs = Long.MAX_VALUE / 2
        t.wake()
        println("WAKE bluetooth never: wifi sent ${t.sentAt(WIFI_ON)}, apps ${t.appsAt}, all ${t.now}")
        assertTrue(t.wifi && !t.forced && t.location)
        assertTrue(t.appsAt < 4_000)
        assertEquals(SleepCycle.RESTORE_TRIES, t.commands.count { it.second == BT_ON })
        assertEquals(listOf(Item.BLUETOOTH), t.cycle.state.pending)
        assertEquals("Not given back: Bluetooth", t.lastLines().last())
        assertTrue("the wake lock of a step outlasts it", t.now < SleepHost.STEP_LOCK_MS)

        t.setRadios(wifi = true, bluetooth = false)
        t.bluetoothMs = 2_550
        t.sleep()
        t.wake()
        t.assertAllBack("next wake")
    }

    @Test fun aCommandThatFailsLeavesOnlyItsOwnThingPending() {
        val commands = mapOf(
            BT_ON to Item.BLUETOOTH, WIFI_ON to Item.WIFI, "cmd power set-mode 0" to Item.BATTERY_SAVER, "theme put 1" to Item.SAVER_THEME,
            "cmd location" to Item.LOCATION, "cmd wifi set-scan" to Item.WIFI_SCAN, "blescan put 1" to Item.BLUETOOTH_SCAN,
            "dumpsys deviceidle unforce" to Item.DEEP_DOZE, "dumpsys deviceidle |" to Item.DEEP_DOZE, "device_config delete" to Item.DOZE_WINDOWS,
        )
        for ((command, item) in commands) {
            val t = asleep()
            t.failing += command
            t.wake()
            assertEquals(command, listOf(item), t.cycle.state.pending)
            t.failing.clear()
            t.sleep()
            t.wake()
            t.assertAllBack("$command, next wake")
        }
    }

    @Test fun slowRootGivesEverythingBack() {
        val t = asleep()
        t.rootMs = 1_000
        t.wake()
        t.assertAllBack()
    }

    @Test fun aHungRootCallLosesNothing() {
        for (ms in listOf(2_000L, 60_000L)) {
            for (command in listOf("dumpsys deviceidle |", "dumpsys deviceidle unforce", BT_ON, WIFI_ON, "cmd location", "device_config")) {
                val t = asleep()
                t.hangsOn = command
                t.hangMs = ms
                t.wake()
                println("WAKE hung on $command for $ms: pending ${t.cycle.state.pending}, all ${t.now}")
                if (t.cycle.state.exists) {
                    t.sleep()
                    t.wake()
                }
                t.assertAllBack("$command, $ms:")
            }
        }
    }

    @Test fun aShortHangLeavesNothingForTheNextWake() {
        for (command in listOf("dumpsys deviceidle |", "dumpsys deviceidle unforce", BT_ON, WIFI_ON, "cmd location")) {
            val t = asleep()
            t.hangsOn = command
            t.wake()
            t.assertAllBack("$command:")
        }
    }

    @Test fun dozeThatHangsDoesntKeepTheRadiosOff() {
        for (command in listOf("dumpsys deviceidle |", "dumpsys deviceidle unforce")) {
            val t = asleep()
            t.hangsOn = command
            t.hangMs = 60_000
            t.wake()
            assertTrue("$command:", t.wifi && t.bluetooth)
            assertTrue(Item.DEEP_DOZE in t.cycle.state.pending)
        }
    }

    @Test fun aProcessThatDiesAtAnyStepGivesTheRestBackWhenItStarts() {
        val all = asleep().run { steps = 0; wake(); steps }
        assertTrue(all > 20)
        for (step in 1..all) {
            val t = asleep()
            t.steps = 0
            t.diesAt = step
            runCatching { t.wake() }
            t.startProcess()
            t.cycle.start()
            t.assertAllBack("died at step $step of $all:")
        }
    }

    @Test fun aLidClosedHalfwayStartsANewSleepWithTheSameStateToGiveBack() {
        val steps = asleep().run { steps = 0; wake(); steps }
        for (at in 1..steps) {
            val t = asleep()
            var n = 0
            t.onStep = { if (++n == at) { t.falseWake = true; t.screen = false } }
            t.wake()
            t.onStep = {}
            t.assertAsleep()
            t.falseWake = false
            t.wake()
            t.assertAllBack("lid closed at step $at:")
        }
    }

    @Test fun aWakeWhileFallingAsleepGivesBackWhatHadChanged() {
        val steps = asleep().steps
        for (at in 1..steps) {
            val t = FakeThor(suggested)
            t.cycle.start()
            var n = 0
            t.onStep = { if (++n == at) t.screen = true }
            t.sleep()
            t.onStep = {}
            assertTrue(t.screen)
            t.cycle.screenOn()
            t.assertAllBack("woke at step $at:")
        }
    }

    @Test fun aRadioThatWasOffStaysOff() {
        for ((wifi, bluetooth) in listOf(false to true, true to false, false to false)) {
            val t = asleep { setRadios(wifi, bluetooth) }
            t.wake()
            t.assertAllBack("Wi-Fi $wifi, Bluetooth $bluetooth:", wifi, bluetooth)
            assertEquals(bluetooth, t.commands.any { it.second == BT_ON })
            assertEquals(wifi, t.commands.any { it.second == WIFI_ON })
        }
    }

    @Test fun onlyOneRadioManaged() {
        val wifiOnly = asleep(suggested.copy(bluetoothOff = false))
        assertTrue(wifiOnly.bluetooth)
        wifiOnly.wake()
        wifiOnly.assertAllBack()
        assertFalse(wifiOnly.commands.any { it.second.startsWith("cmd bluetooth_manager") })

        val bluetoothOnly = asleep(suggested.copy(wifiOff = false))
        assertTrue(bluetoothOnly.wifi)
        bluetoothOnly.wake()
        println("WAKE bluetooth only: doze ${bluetoothOnly.dozeReleasedAt}, apps ${bluetoothOnly.appsAt}, all ${bluetoothOnly.now}")
        bluetoothOnly.assertAllBack()
        assertFalse(bluetoothOnly.commands.any { it.second.startsWith("cmd wifi set-wifi-enabled") })
    }

    @Test fun withDeepDozeOffTheRadiosStillGoTogether() {
        val t = asleep(suggested.copy(deepDoze = false))
        t.wake()
        println("WAKE no doze: bluetooth sent ${t.sentAt(BT_ON)}, wifi sent ${t.sentAt(WIFI_ON)}, apps ${t.appsAt}, all ${t.now}")
        t.assertAllBack()
        assertFalse(t.commands.any { "deviceidle" in it.second || "device_config" in it.second })
        assertEquals(t.sentAt(BT_ON) + t.rootMs, t.sentAt(WIFI_ON))
    }
}
