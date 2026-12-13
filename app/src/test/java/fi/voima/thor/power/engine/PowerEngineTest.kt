package fi.voima.thor.power.engine

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.power.device.FakeThor
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.device.Step
import fi.voima.thor.power.device.statements
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.store.FanStyle
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.PowerStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PowerEngineTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = PowerStore(context.getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE))
    private val port = FakePort()
    private val loop = FakeLoop()
    private val wake = FakeWakeLock()
    private var readings = Readings(cpuC = 50, gpuC = 45)
    private val engine = newEngine()

    private val p0 = "${FakeThor.CPUFREQ}/policy0"
    private val p7 = "${FakeThor.CPUFREQ}/policy7"
    private val gpu = "/sys/class/kgsl/kgsl-3d0"
    private val game = "com.studio.game"

    init {
        store.setManage(true)
        for (p in listOf(0, 3, 7)) port.fs.files["${FakeThor.CPUFREQ}/policy$p/scaling_governor"] = "schedutil"
        port.settings["fan_mode"] = "4"
    }

    private fun newEngine() = PowerEngine(store, port, port.fs, { readings }, loop, wake)

    private fun running(screenOn: Boolean = true) {
        engine.start(run = true, screenOn = screenOn)
        loop.runReady()
        port.up(1)
        loop.runReady()
    }

    private fun tick() = loop.advance(1_000)

    private fun change(block: () -> Unit) {
        block()
        engine.settingsChanged()
        loop.runReady()
    }

    @Test fun appliesTheModeThenSendsOnlyWhatChanged() {
        store.setMode(PowerMode.BALANCED)
        running()
        assertTrue(port.started)
        val first = port.steps()
        assertEquals(listOf("walt"), port.writes("$p0/scaling_governor"))
        assertEquals(listOf("1612800"), port.writes("$p0/scaling_max_freq"))
        assertTrue(first.any { it is Step.ExpectFile && it.path == "$p7/scaling_max_freq" })

        port.batches.clear()
        change { store.setMode(PowerMode.BATTERY_SAVER) }
        assertEquals(emptyList<String>(), port.writes("$p0/scaling_governor"))
        assertEquals(1, port.writes("$p0/scaling_max_freq").size)
        assertEquals(listOf("6"), port.writes("$gpu/max_pwrlevel"))

        port.batches.clear()
        engine.settingsChanged()
        loop.runReady()
        tick()
        assertEquals(emptyList<List<Step>>(), port.batches)
    }

    @Test fun recordsTheGovernorInTheLedgerBeforeWriting() {
        store.setMode(PowerMode.MAX)
        var ledgerAtWrite: Map<Int, String>? = null
        port.onApply = { steps -> if (steps.any { it is Step.Write && it.path.endsWith("scaling_governor") }) ledgerAtWrite = store.ledger.governors }
        running()
        assertEquals(mapOf(0 to "schedutil", 3 to "schedutil", 7 to "schedutil"), ledgerAtWrite)
        assertEquals("performance", port.fs.read("$p0/scaling_governor"))
        assertEquals(store.ledger.handBackState(), port.pushes.last())
    }

    @Test fun retriesOnceOnTheNextTickThenReportsTheCluster() {
        store.setMode(PowerMode.BALANCED)
        port.stuck += "$p7/scaling_max_freq"
        running()
        assertEquals(1, port.writes("$p7/scaling_max_freq").size)
        assertNull(engine.problem.value)

        engine.settingsChanged()
        loop.runReady()
        assertEquals(1, port.writes("$p7/scaling_max_freq").size)

        tick()
        assertEquals(2, port.writes("$p7/scaling_max_freq").size)
        assertEquals("Could not set the limits: big cores", engine.problem.value)

        tick()
        tick()
        assertEquals(2, port.writes("$p7/scaling_max_freq").size)

        port.stuck.clear()
        change { store.setMode(PowerMode.BATTERY_SAVER) }
        assertNull(engine.problem.value)
    }

    @Test fun writesAgainWhenTheVendorChangesACap() {
        store.setMode(PowerMode.BALANCED)
        running()
        tick()
        assertEquals(1, port.writes("$p0/scaling_max_freq").size)
        port.fs.files["$p0/scaling_max_freq"] = FakeThor.SMALL.last().toString()
        tick()
        assertEquals(listOf("1612800", "1612800"), port.writes("$p0/scaling_max_freq"))
        assertEquals("1612800", port.fs.read("$p0/scaling_max_freq"))
    }

    @Test fun aNewConnectionGetsTheLedgerAndTheWholeStateAgain() {
        store.setMode(PowerMode.BALANCED)
        running()
        val pushes = port.pushes.size
        port.batches.clear()
        port.status(HelperStatus.Starting)
        loop.runReady()
        port.up(2)
        loop.runReady()
        assertEquals(pushes + 1, port.pushes.size)
        assertEquals(store.ledger.handBackState(), port.pushes.last())
        assertEquals(listOf("walt"), port.writes("$p0/scaling_governor"))
        assertEquals(listOf("1612800"), port.writes("$p0/scaling_max_freq"))
    }

    @Test fun startHandsBackFirstWhenTheLedgerIsDirty() {
        store.editLedger { it.frameCap("com.old.game").governor(0, "schedutil") }
        running()
        val first = port.batches.first()
        assertTrue(first.contains(Step.Shell("cmd game reset com.old.game")))
        assertTrue(first.any { it is Step.Write && it.path == "$p0/scaling_max_freq" && it.modeAfter == "644" })
        assertFalse(store.ledger.framePackages.contains("com.old.game"))
    }

    @Test fun runOffHandsBackThenStopsTheHelper() {
        store.setMode(PowerMode.MAX)
        store.setFanMode(FanMode.SPORT)
        running()
        port.batches.clear()
        engine.setRun(false)
        loop.runReady()
        val steps = port.steps()
        assertTrue(steps.any { it is Step.Write && it.path == "$p0/scaling_governor" && it.value == "schedutil" })
        assertEquals("4", port.settings["fan_mode"])
        assertFalse(port.started)
        assertTrue(store.ledger.isEmpty)
        assertNull(engine.desired.value)
    }

    @Test fun autoFrameCapIsRecordedBeforeItIsSetAndClearedAfter() {
        running()
        var recorded = false
        port.onApply = { steps -> if (steps.any { it is Step.Shell && it.command.startsWith("cmd game set") }) recorded = game in store.ledger.framePackages }
        engine.setGame(game)
        engine.setAuto(AutoOutput(game, 5, parkBig = true, frameFps = 60))
        loop.runReady()
        assertTrue(recorded)
        assertEquals("0", port.fs.read("/sys/devices/system/cpu/cpu7/online"))
        assertEquals("5", port.fs.read("$gpu/max_pwrlevel"))
        assertEquals(setOf(7), store.ledger.offlineCores)

        port.batches.clear()
        engine.setAuto(null)
        loop.runReady()
        assertTrue(port.commands().contains("cmd game reset $game"))
        assertEquals("1", port.fs.read("/sys/devices/system/cpu/cpu7/online"))
        assertEquals("0", port.fs.read("$gpu/max_pwrlevel"))
        assertTrue(port.writes("$p7/scaling_max_freq").isNotEmpty())
        assertTrue(store.ledger.framePackages.isEmpty())
        assertTrue(store.ledger.offlineCores.isEmpty())
    }

    @Test fun stockGameHandsBackUntilItLeaves() {
        store.setPerGame(true)
        store.saveGame(GameSettings(game, mode = GameMode.Stock))
        store.setMode(PowerMode.BALANCED)
        running()
        port.batches.clear()
        engine.setGame(game)
        loop.runReady()
        assertEquals(FakeThor.SMALL.last().toString(), port.fs.read("$p0/scaling_max_freq"))
        assertEquals("schedutil", port.fs.read("$p0/scaling_governor"))
        tick()
        port.batches.clear()
        tick()
        assertEquals(emptyList<List<Step>>(), port.batches)

        engine.setGame(null)
        loop.runReady()
        assertEquals("1612800", port.fs.read("$p0/scaling_max_freq"))
    }

    @Test fun unmanagedFanIsNeverWritten() {
        running()
        tick()
        assertFalse(port.commands().any { it.contains("fan_mode") })
        assertTrue(port.fans.isEmpty())
    }

    @Test fun vendorModeRecordsTheRawFanModeFirst() {
        port.settings["fan_mode"] = "5"
        store.setFanMode(FanMode.SILENT)
        running()
        assertEquals("1", port.settings["fan_mode"])
        assertEquals(5, store.ledger.fanBefore)
        assertTrue(store.ledger.fanDriven)
        change { store.setFanMode(null) }
        assertEquals("5", port.settings["fan_mode"])
        assertFalse(store.ledger.fanDriven)
    }

    @Test fun offIsAVendorWrite() {
        store.setFanMode(FanMode.OFF)
        running()
        assertEquals("0", port.settings["fan_mode"])
    }

    @Test fun customFanFollowsTheCurveShiftAndFloors() {
        store.setFanMode(FanMode.CUSTOM)
        running()
        assertEquals("6", port.settings["fan_mode"])
        assertEquals("10000", port.fs.read(FanNodes.DUTY))
        readings = Readings(cpuC = 65, gpuC = 60)
        tick()
        assertEquals(32_500, port.fans.last())

        change { store.setFanShift(10) }
        tick()
        assertEquals(37_500, port.fans.last())

        readings = Readings(cpuC = 40, gpuC = 40, thermalStatus = 4)
        tick()
        assertEquals(50_000, port.fans.last())
        readings = Readings(cpuC = 40, gpuC = 40, thermalStatus = 3)
        tick()
        assertEquals(27_500, port.fans.last())
        val sent = port.fans.size
        tick()
        assertEquals(sent, port.fans.size)
    }

    @Test fun holdStepsOncePerTick() {
        store.setFanMode(FanMode.CUSTOM)
        store.setFanStyle(FanStyle.HOLD)
        store.setHoldTemp(78)
        readings = Readings(cpuC = 83)
        running()
        tick()
        assertEquals(FanNodes.duty(71, 50_000), port.fans.last())
        tick()
        assertEquals(FanNodes.duty(72, 50_000), port.fans.last())
    }

    @Test fun sliderRunsAFlatCurve() {
        store.setFanSlider(65)
        running()
        readings = Readings(cpuC = 30)
        tick()
        assertEquals(32_500, port.fans.last())
        readings = Readings(cpuC = 80)
        tick()
        assertEquals(32_500, port.fans.last())
        change { store.setFanMode(FanMode.CUSTOM) }
        assertEquals(65, store.value.fanSlider)
        tick()
        assertEquals(FanNodes.duty(80, 50_000), port.fans.last())
    }

    @Test fun screenOffWithCustomHandsToSmartThenSwitchesTheFanOff() {
        store.setFanMode(FanMode.CUSTOM)
        running()
        tick()
        port.fs.files[FanNodes.STATE] = "1"
        engine.setScreen(false)
        loop.runReady()
        assertNull(port.fans.last())
        assertEquals("4", port.settings["fan_mode"])
        assertTrue(wake.held)
        loop.advance(1_499)
        assertEquals("1", port.fs.read(FanNodes.STATE))
        loop.advance(1)
        assertEquals("0", port.fs.read(FanNodes.STATE))
        assertEquals("0", port.fs.read(FanNodes.DUTY))
        assertFalse(wake.held)

        engine.setScreen(true)
        loop.runReady()
        assertEquals("6", port.settings["fan_mode"])
        assertEquals("10000", port.fs.read(FanNodes.DUTY))
    }

    @Test fun screenBackOnBeforeTheDelayLeavesTheFanOn() {
        store.setFanMode(FanMode.CUSTOM)
        running()
        port.fs.files[FanNodes.STATE] = "1"
        engine.setScreen(false)
        loop.advance(500)
        engine.setScreen(true)
        loop.advance(1_500)
        assertEquals("1", port.fs.read(FanNodes.STATE))
        assertFalse(port.writes(FanNodes.STATE).contains("0"))
        assertEquals("6", port.settings["fan_mode"])
        assertFalse(wake.held)
    }

    @Test fun screenOffWithAVendorModeDoesNothing() {
        store.setFanMode(FanMode.SPORT)
        running()
        port.batches.clear()
        engine.setScreen(false)
        loop.advance(2_000)
        assertEquals(0, wake.acquired)
        assertTrue(port.batches.isEmpty())
    }

    @Test fun powerNeverWritesALightKey() {
        // lights.md section 11: power's old light setting stays in its file, unread; only lights write the sticks.
        context.getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE).edit()
            .putString("lights", "MANUAL").putInt("left_rgb", 0xFF0000).putInt("left_brightness", 50).commit()
        port.settings["joystick_light_enabled"] = "0,0"
        store.setFanMode(FanMode.CUSTOM)
        store.setLowerClocksAsleep(true)
        running()
        for (mode in PowerMode.entries) change { store.setMode(mode) }
        engine.setGame(game)
        engine.setAuto(AutoOutput(game, 5, parkBig = true, frameFps = 60))
        loop.advance(10_000)
        engine.setScreen(false)
        engine.onSleepStarted()
        loop.advance(10_000)
        engine.onRealWake()
        engine.setScreen(true)
        loop.advance(10_000)
        engine.setRun(false)
        loop.runReady()

        val touched = port.steps().flatMap { it.statements() + listOfNotNull((it as? Step.ExpectOutput)?.command) } + port.shells
        assertTrue(touched.isNotEmpty())
        assertEquals(emptyList<String>(), touched.filter { "joystick_" in it || "led_light_" in it })
        assertEquals(mapOf("joystick_light_enabled" to "0,0"), port.settings.filterKeys { it.startsWith("joystick_") || it.startsWith("led_light_") })
    }

    @Test fun sleepHooksLowerTheClocksAndLeaveTheFan() {
        store.setMode(PowerMode.MAX)
        store.setFanMode(FanMode.SPORT)
        store.setLowerClocksAsleep(true)
        running()
        engine.setScreen(false)
        loop.runReady()
        port.batches.clear()
        engine.onSleepStarted()
        loop.runReady()
        assertEquals("walt", port.fs.read("$p0/scaling_governor"))
        assertEquals("1094400", port.fs.read("$p0/scaling_max_freq"))
        assertFalse(port.commands().any { it.contains("fan_mode") })
        assertEquals(Source.ASLEEP, engine.desired.value?.source)

        engine.onRealWake()
        loop.runReady()
        assertEquals("performance", port.fs.read("$p0/scaling_governor"))
        assertEquals(FakeThor.SMALL.last().toString(), port.fs.read("$p0/scaling_max_freq"))
    }

    @Test fun aHandBackStepThatFailsKeepsItsLedgerEntry() {
        store.editLedger { it.frameCap("com.old.game").governor(0, "performance") }
        port.failing += "$p0/scaling_governor"
        port.failing += "cmd game reset com.old.game"
        running()
        tick()
        assertEquals("performance", store.ledger.governors[0])
        assertEquals(setOf("com.old.game"), store.ledger.framePackages)
        assertEquals(store.ledger.handBackState(), port.pushes.last())
        assertEquals("a failed clear isn't retried every tick", 2, port.commands().count { it == "cmd game reset com.old.game" })
    }

    @Test fun aFanGiveBackThatDoesNotTakeIsRetriedOnceThenReported() {
        port.settings["fan_mode"] = "5"
        store.setFanMode(FanMode.SILENT)
        running()
        port.failing += "settings put system fan_mode 5"
        change { store.setFanMode(null) }
        assertTrue(store.ledger.fanDriven)
        tick()
        tick()
        assertEquals(2, port.commands().count { it == "settings put system fan_mode 5" })
        assertTrue(store.ledger.fanDriven)
        assertEquals(FanDriver.PROBLEM, engine.problem.value)
    }

    @Test fun runOffHandsBackOnceSoTheOldGovernorStays() {
        for (p in listOf(0, 3, 7)) port.fs.files["${FakeThor.CPUFREQ}/policy$p/scaling_governor"] = "performance"
        store.setMode(PowerMode.BALANCED)
        running()
        assertEquals("walt", port.fs.read("$p0/scaling_governor"))
        port.batches.clear()
        engine.setRun(false)
        loop.runReady()
        assertEquals("performance", port.fs.read("$p0/scaling_governor"))
        assertEquals(listOf("performance"), port.writes("$p0/scaling_governor"))
        assertTrue(store.ledger.isEmpty)
    }

    @Test fun theHelpersLedgerCopyLeavesTheFanAloneWhileTheScreenIsOff() {
        store.setFanMode(FanMode.CUSTOM)
        running()
        tick()
        port.fs.files[FanNodes.STATE] = "1"
        engine.setScreen(false)
        loop.advance(2_000)
        assertTrue(store.ledger.fanDriven)
        assertFalse(port.pushes.last().fanDriven)

        engine.setScreen(true)
        loop.runReady()
        assertTrue(port.pushes.last().fanDriven)

        engine.setScreen(false)
        loop.advance(2_000)
        port.batches.clear()
        engine.setRun(false)
        loop.runReady()
        assertFalse(port.commands().any { "fan_mode" in it })
        assertTrue(store.ledger.fanDriven)
    }

    @Test fun recoveryWithTheScreenOffLeavesTheFanUntilTheScreenIsOn() {
        port.settings["fan_mode"] = "5"
        store.editLedger { it.fan(5) }
        running(screenOn = false)
        assertFalse(port.commands().any { "fan_mode" in it })
        assertTrue(store.ledger.fanDriven)

        engine.setScreen(true)
        loop.runReady()
        assertEquals("5", port.settings["fan_mode"])
        assertFalse(store.ledger.fanDriven)
    }

    @Test fun thermalFloorsHoldWithoutTemperatures() {
        store.setFanMode(FanMode.CUSTOM)
        running()
        readings = Readings(cpuC = null, gpuC = null, thermalStatus = 4)
        tick()
        assertEquals(50_000, port.fans.last())
        readings = Readings(thermalStatus = 0)
        tick()
        assertEquals(10_000, port.fans.last())
    }

    @Test fun sleepHookDoesNothingWhenLowerClocksIsOff() {
        store.setMode(PowerMode.MAX)
        running()
        port.batches.clear()
        engine.onSleepStarted()
        loop.runReady()
        assertTrue(port.batches.isEmpty())
    }
}
