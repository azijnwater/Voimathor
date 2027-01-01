package fi.voima.thor.power.engine

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.power.device.FakeThor
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.device.ProcStat
import fi.voima.thor.power.device.Step
import fi.voima.thor.power.device.statements
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.facade.BatteryNow
import fi.voima.thor.power.facade.BatteryThermal
import fi.voima.thor.power.facade.SamplePaths
import fi.voima.thor.power.facade.SampleTimer
import fi.voima.thor.power.facade.Sampler
import fi.voima.thor.power.facade.UsbInput
import fi.voima.thor.power.store.FanStyle
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.PowerStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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

    private fun newEngine() = PowerEngine(
        store, port, port.fs, { readings }, loop, wake,
        vendorFanMode = { port.settings["fan_mode"]?.toIntOrNull() },
        vendorPerfMode = { port.settings["performance_mode"]?.toIntOrNull() }, now = { loop.now },
    )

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

    @Test fun setGameInsideTickUpdatesInlineBeforeLaterTickListeners() {
        store.setMode(PowerMode.AUTO)
        running()
        val seenBySecondListener = mutableListOf<String?>()
        engine.addTickListener { engine.setGame(game) }
        engine.addTickListener { seenBySecondListener += engine.gameInFront }
        loop.runReady()

        tick()
        assertEquals(listOf<String?>(game), seenBySecondListener)
        assertEquals(game, engine.gameInFront)
    }

    @Test fun aFailingTickListenerNeitherStopsTheTicksNorTheOthers() {
        running()
        var ticks = 0
        engine.addTickListener { error("a game that went away") }
        engine.addTickListener { ticks++ }
        loop.runReady()

        repeat(3) { tick() }
        assertEquals(3, ticks)
    }

    @Test fun ticksGoOnAfterTheReadingsFail() {
        var fail = false
        val failing = PowerEngine(
            store, port, port.fs, { if (fail) error("no readings") else readings }, loop, wake,
            vendorFanMode = { port.settings["fan_mode"]?.toIntOrNull() }, now = { loop.now },
        )
        failing.start(run = true, screenOn = true)
        loop.runReady()
        port.up(1)
        loop.runReady()
        var ticks = 0
        failing.addTickListener { ticks++ }
        loop.runReady()

        fail = true
        tick()
        fail = false
        tick()
        assertEquals(1, ticks)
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

    @Test fun aCapTheKernelHoldsLowerIsNotAProblem() {
        // The mid cluster's boost step (2803 MHz) reads back as 2707 MHz on the Thor: the write lands, the kernel caps it.
        val p3 = "${FakeThor.CPUFREQ}/policy3/scaling_max_freq"
        store.setMode(PowerMode.MAX)
        port.ceiling[p3] = FakeThor.MID[FakeThor.MID.size - 2]
        running()
        repeat(40) { tick() }
        assertNull(engine.problem.value)
        assertEquals(listOf(FakeThor.MID.last().toString()), port.writes(p3))

        // A heat clamp lowers it further: written once more, still no problem.
        port.fs.files[p3] = FakeThor.MID[3].toString()
        port.ceiling[p3] = FakeThor.MID[3]
        repeat(40) { tick() }
        assertNull(engine.problem.value)
        assertEquals(2, port.writes(p3).size)

        // The clamp lifts and the file reads the cap: nothing more to write.
        port.ceiling.clear()
        port.fs.files[p3] = FakeThor.MID.last().toString()
        repeat(5) { tick() }
        assertEquals(2, port.writes(p3).size)
        assertNull(engine.problem.value)
    }

    @Test fun aCapThatReadsHigherStillReports() {
        store.setMode(PowerMode.BALANCED)
        port.stuck += "$p7/scaling_max_freq"
        port.fs.files["$p7/scaling_max_freq"] = FakeThor.BIG.last().toString()
        running()
        tick()
        assertEquals("Could not set the limits: big cores", engine.problem.value)
    }

    @Test fun aGivenUpLimitReportsWhatWasReadBack() {
        store.setMode(PowerMode.BALANCED)
        port.stuck += "$p7/scaling_max_freq"
        port.fs.files["$p7/scaling_min_freq"] = FakeThor.BIG.first().toString()
        port.fs.files["$p7/scaling_max_freq"] = FakeThor.BIG.last().toString()
        running()
        tick()
        val asked = port.writes("$p7/scaling_max_freq").last()
        val read = FakeThor.BIG.last()
        val min = FakeThor.BIG.first()
        assertEquals("Could not set the limits: big cores", engine.problem.value)
        assertEquals("policy7 max: asked $asked, read $read, min $min", engine.problemDetail.value)
    }

    @Test fun aGivenUpLimitClearsOnceTheFileReadsIt() {
        store.setMode(PowerMode.BALANCED)
        port.stuck += "$p7/scaling_max_freq"
        running()
        tick()
        assertEquals("Could not set the limits: big cores", engine.problem.value)
        val writes = port.writes("$p7/scaling_max_freq")
        port.fs.files["$p7/scaling_max_freq"] = writes.last()
        tick()
        assertNull(engine.problem.value)
        assertNull(engine.problemDetail.value)
        assertEquals("no write was needed", writes.size, port.writes("$p7/scaling_max_freq").size)
    }

    @Test fun aGivenUpLimitIsTriedAgainAfterABackoff() {
        store.setMode(PowerMode.BALANCED)
        port.stuck += "$p7/scaling_max_freq"
        running()
        tick()
        assertEquals(2, port.writes("$p7/scaling_max_freq").size)
        repeat(28) { tick() }
        assertEquals(2, port.writes("$p7/scaling_max_freq").size)
        port.stuck.clear()
        tick()
        tick()
        assertEquals(3, port.writes("$p7/scaling_max_freq").size)
        assertNull(engine.problem.value)
    }

    @Test fun failedReadBacksRightAfterAPerfModeChangeDoNotReport() {
        // The vendor daemon reacts to performance_mode for a few seconds; a cap that doesn't take meanwhile isn't an error.
        port.settings["performance_mode"] = "2"
        store.setMode(PowerMode.BALANCED)
        port.stuck += "$p7/scaling_max_freq"
        running()
        repeat(4) { tick() }
        assertNull(engine.problem.value)
        assertTrue(port.writes("$p7/scaling_max_freq").size >= 4)
        port.stuck.clear()
        tick()
        assertNull(engine.problem.value)
        assertEquals(port.writes("$p7/scaling_max_freq").last(), port.fs.read("$p7/scaling_max_freq")!!.trim())
    }

    @Test fun limitsThatStillFailAfterThePerfModeSettlesReport() {
        port.settings["performance_mode"] = "2"
        store.setMode(PowerMode.BALANCED)
        port.stuck += "$p7/scaling_max_freq"
        running()
        repeat(8) { tick() }
        assertEquals("Could not set the limits: big cores", engine.problem.value)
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

    @Test fun takingOverFromHighPerformanceUnpinsTheMins() {
        // AYN's High Performance leaves every cluster's min at its top.
        for (p in listOf(0, 3, 7)) {
            val d = "${FakeThor.CPUFREQ}/policy$p"
            port.fs.files["$d/scaling_min_freq"] = port.fs.read("$d/cpuinfo_max_freq")!!.trim()
        }
        store.setMode(PowerMode.MAX)
        running()
        for (p in listOf(0, 3, 7)) {
            val d = "${FakeThor.CPUFREQ}/policy$p"
            assertEquals(port.fs.read("$d/cpuinfo_min_freq")!!.trim(), port.fs.read("$d/scaling_min_freq")!!.trim())
        }
    }

    @Test fun unpinsAMinTheVendorRaisesLater() {
        port.fs.files["$p7/scaling_min_freq"] = FakeThor.BIG.first().toString()
        store.setMode(PowerMode.MAX)
        running()
        tick()
        assertTrue(port.writes("$p7/scaling_min_freq").isEmpty())
        port.fs.files["$p7/scaling_min_freq"] = FakeThor.BIG.last().toString()
        tick()
        tick()
        assertEquals(FakeThor.BIG.first().toString(), port.fs.read("$p7/scaling_min_freq")!!.trim())
    }

    @Test fun holdsAynStandardWhileManagingAndPutsHighPerformanceBack() {
        port.settings["performance_mode"] = "2"
        var recorded = false
        port.onApply = { steps -> if (Step.Shell("settings put system performance_mode 0") in steps) recorded = store.ledger.perfModeBefore == 2 }
        store.setMode(PowerMode.BALANCED)
        running()
        assertTrue("the old mode is recorded before it changes", recorded)
        assertEquals("0", port.settings["performance_mode"])
        assertEquals(2, port.pushes.last().perfModeBefore)
        engine.setRun(false)
        loop.runReady()
        assertEquals("2", port.settings["performance_mode"])
        assertNull(store.ledger.perfModeBefore)
    }

    @Test fun takesStandardBackWithoutLosingTheOriginalMode() {
        port.settings["performance_mode"] = "2"
        running()
        port.settings["performance_mode"] = "1"
        tick()
        assertEquals("0", port.settings["performance_mode"])
        assertEquals(2, store.ledger.perfModeBefore)
    }

    @Test fun leavesStandardAloneAndRecordsIt() {
        port.settings["performance_mode"] = "0"
        running()
        tick()
        assertTrue(port.commands().none { "performance_mode" in it })
        assertEquals(0, store.ledger.perfModeBefore)
    }

    /** The owner's Thor: Standard when power took over, High Performance set by the vendor later. Off goes to Standard. */
    @Test fun aModeTheVendorSetsWhileManagingIsNotPutBack() {
        port.settings["performance_mode"] = "0"
        running()
        port.settings["performance_mode"] = "2"
        tick()
        assertEquals("0", port.settings["performance_mode"])
        assertEquals(0, store.ledger.perfModeBefore)
        engine.setRun(false)
        loop.runReady()
        assertEquals("0", port.settings["performance_mode"])
        assertNull(store.ledger.perfModeBefore)
    }

    @Test fun aStockGamePutsTheAynModeBack() {
        port.settings["performance_mode"] = "2"
        running()
        assertEquals("0", port.settings["performance_mode"])
        store.setPerGame(true)
        store.saveGame(GameSettings(game, mode = GameMode.Stock))
        engine.setGame(game)
        loop.runReady()
        assertEquals("2", port.settings["performance_mode"])
        assertNull(store.ledger.perfModeBefore)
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

    @Test fun aRestartThatTunesKeepsAynStandardAndItsLedgerEntry() {
        store.editLedger { it.perfMode(2).governor(0, "schedutil") }
        port.settings["performance_mode"] = "0"
        store.setMode(PowerMode.BALANCED)
        running()
        tick()
        assertTrue(port.commands().none { it == "settings put system performance_mode 2" })
        assertEquals("0", port.settings["performance_mode"])
        assertEquals(2, store.ledger.perfModeBefore)
        assertEquals(2, port.pushes.last().perfModeBefore)
        assertNull(engine.problem.value)
        engine.setRun(false)
        loop.runReady()
        assertEquals("letting go still puts it back", "2", port.settings["performance_mode"])
    }

    @Test fun aRestartIntoStockPutsTheAynModeBack() {
        store.editLedger { it.perfMode(2) }
        port.settings["performance_mode"] = "0"
        store.setPerGame(true)
        store.saveGame(GameSettings(game, mode = GameMode.Stock))
        engine.setGame(game)
        running()
        assertEquals("2", port.settings["performance_mode"])
        assertNull(store.ledger.perfModeBefore)
    }

    /** Voimathor was disabled: the helper handed back by itself, and the owner picked High Performance since. */
    @Test fun aModePickedWhilePowerWasGoneReplacesTheOldRecord() {
        store.editLedger { it.perfMode(0).governor(0, "schedutil") }
        port.settings["performance_mode"] = "2"
        store.setMode(PowerMode.BALANCED)
        running()
        assertEquals("0", port.settings["performance_mode"])
        assertEquals(2, store.ledger.perfModeBefore)
        assertEquals("the helper hands back the new mode if power dies again", 2, port.pushes.last().perfModeBefore)
        engine.setRun(false)
        loop.runReady()
        assertEquals("2", port.settings["performance_mode"])
    }

    @Test fun aRestartIntoStockKeepsTheModePickedWhilePowerWasGone() {
        store.editLedger { it.perfMode(0) }
        port.settings["performance_mode"] = "2"
        store.setPerGame(true)
        store.saveGame(GameSettings(game, mode = GameMode.Stock))
        engine.setGame(game)
        running()
        assertEquals("2", port.settings["performance_mode"])
        assertNull(store.ledger.perfModeBefore)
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
        store.setFanMode(FanMode.PERFORMANCE)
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

    @Test fun aFrameCapAndroidRefusesIsNotAskedForOnEveryTick() {
        running()
        fun asked() = port.commands().count { it == "cmd game set --mode 2 --fps 60 $game" }
        port.failing += "cmd game set --mode 2 --fps 60 $game"
        engine.setGame(game)
        engine.setAuto(AutoOutput(game, 5, parkBig = true, frameFps = 60))
        repeat(20) { tick() }
        assertEquals(Reconciler.MAX_FRAME_TRIES, asked())

        // Opening the game again tries again.
        engine.setAuto(null)
        tick()
        engine.setAuto(AutoOutput(game, 5, parkBig = true, frameFps = 60))
        repeat(20) { tick() }
        assertEquals(2 * Reconciler.MAX_FRAME_TRIES, asked())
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

    private fun gpuRange() = port.fs.read("$gpu/max_pwrlevel") to port.fs.read("$gpu/min_pwrlevel")

    /** AYN's service writes the slowest level as root too, through a read-only file. */
    @Test fun maxHoldsTheGpuAt615AndEveryOtherModeLetsItGo() {
        port.fs.files["$gpu/gpu_available_frequencies"] = listOf(680, 615, 550, 475, 401, 348, 295, 220, 125).joinToString(" ") { "${it}000000" }
        store.setMode(PowerMode.MAX)
        running()
        assertEquals("1" to "1", gpuRange())
        port.fs.files["$gpu/min_pwrlevel"] = "4"
        repeat(2) { tick() }
        assertEquals("1" to "1", gpuRange())
        port.batches.clear()
        repeat(3) { tick() }
        assertEquals("nothing to write while it holds", emptyList<List<Step>>(), port.batches)

        change { store.setMaxGpuTop(true) }
        assertEquals("0" to "0", gpuRange())
        change { store.setMaxGpuTop(false) }
        change { store.setMode(PowerMode.AUTO) }
        assertEquals("0" to "7", gpuRange())
        change { store.setMode(PowerMode.MAX) }
        assertEquals("1" to "1", gpuRange())
        change { store.setMode(PowerMode.BATTERY_SAVER) }
        assertEquals("6" to "7", gpuRange())
        change { store.setMode(PowerMode.MAX) }
        engine.setRun(false)
        loop.runReady()
        assertEquals("the Thor's own range again", "0" to "8", gpuRange())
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
        store.setFanMode(FanMode.STOCK)
        running()
        assertEquals("4", port.settings["fan_mode"])
        assertEquals(5, store.ledger.fanBefore)
        assertTrue(store.ledger.fanDriven)
        change { store.setFanMode(null) }
        assertEquals("5", port.settings["fan_mode"])
        assertFalse(store.ledger.fanDriven)
    }

    @Test fun manageOffPutsTheAynFanModeBack() {
        port.settings["fan_mode"] = "5"
        store.setFanMode(FanMode.QUIET)
        running()
        assertEquals("6", port.settings["fan_mode"])
        engine.setRun(false)
        loop.runReady()
        assertEquals("5", port.settings["fan_mode"])
        assertFalse(store.ledger.fanDriven)
    }

    /** The app was killed and the helper handed back: the next start must not forget what AYN's mode was. */
    @Test fun anAynFanModePickedWhileVoimathorWasOffIsTheOnePutBack() {
        store.setFanMode(FanMode.QUIET)
        store.editLedger { it.fan(4) }
        port.settings["fan_mode"] = "1"
        running()
        assertEquals("6", port.settings["fan_mode"])
        assertEquals(1, store.ledger.fanBefore)
        assertFalse("taken over at once, not handed back first", port.commands().any { it == "settings put system fan_mode 1" })
        engine.setRun(false)
        loop.runReady()
        assertEquals("1", port.settings["fan_mode"])
    }

    /** After a restart of the Thor nobody handed back: passthrough, and Smart under Thor's own, are power's doing. */
    @Test fun aFanModePowerLeftBehindDoesNotReplaceTheRecordedOne() {
        for ((mode, left) in listOf(FanMode.QUIET to "6", FanMode.STOCK to "4")) {
            store.setFanMode(mode)
            store.editLedger { it.fanRestored().fan(5) }
            port.settings["fan_mode"] = left
            running()
            assertEquals("$mode", 5, store.ledger.fanBefore)
            engine.setRun(false)
            loop.runReady()
            assertEquals("$mode", "5", port.settings["fan_mode"])
        }
    }

    @Test fun offStaysOffWhileCoolAndRunsUntilTheThorCools() {
        store.setFanMode(FanMode.OFF)
        readings = Readings(cpuC = 60, gpuC = 55, batteryC = 32.0, skinC = 50.0)
        running()
        assertEquals("6", port.settings["fan_mode"])
        tick()
        assertEquals(0, port.fans.last())
        // A hot SoC under the 98 C floor leaves it off.
        readings = readings.copy(cpuC = 97)
        repeat(5) { tick() }
        assertEquals(0, port.fans.last())
        // The 98 C floor runs it at 80 %, and it stays on at 20 % until the SoC is 2 C under the floor.
        readings = readings.copy(cpuC = 98)
        tick()
        assertEquals(FanNodes.duty(FanSpeed.WARM_FLOOR_PCT, 50_000), port.fans.last())
        readings = readings.copy(cpuC = 97)
        tick()
        assertEquals(FanNodes.duty(FanSpeed.MIN, 50_000), port.fans.last())
        readings = readings.copy(cpuC = 95)
        tick()
        assertEquals(0, port.fans.last())
        // A hot board (74 C) runs the board guard; at 69 C it holds 20 %; once cooled under 68 C it stops.
        readings = readings.copy(cpuC = 80, skinC = 74.0)
        repeat(30) { tick() }
        assertEquals(FanNodes.duty(75, 50_000), port.fans.last())
        readings = readings.copy(skinC = 69.0)
        repeat(30) { tick() }
        assertEquals(FanNodes.duty(FanSpeed.MIN, 50_000), port.fans.last())
        readings = readings.copy(skinC = 60.0)
        repeat(30) { tick() }
        assertEquals(0, port.fans.last())
        // A warm battery runs the battery guard.
        readings = readings.copy(batteryC = 41.0)
        repeat(30) { tick() }
        assertTrue("battery guard: ${port.fans.last()}", port.fans.last()!! >= FanNodes.duty(35, 50_000))
    }

    @Test fun customFanFollowsTheCurveShiftAndFloors() {
        store.setFanMode(FanMode.CUSTOM)
        running()
        assertEquals("6", port.settings["fan_mode"])
        assertEquals("10000", port.fs.read(FanNodes.DUTY))
        // Default Balanced curve: 52->20%, 68->30% => 68 C = 30% -> 15_000
        readings = Readings(cpuC = 68, gpuC = 60)
        tick()
        assertEquals(FanNodes.duty(30, 50_000), port.fans.last())

        change { store.setFanShift(10) }
        tick()
        assertEquals(FanNodes.duty(40, 50_000), port.fans.last())

        readings = Readings(cpuC = 40, gpuC = 40, thermalStatus = 4)
        tick()
        assertEquals(50_000, port.fans.last())
        readings = Readings(cpuC = 40, gpuC = 40, thermalStatus = 3)
        tick()
        assertEquals(FanNodes.duty(70, 50_000), port.fans.last())
        val sent = port.fans.size
        tick()
        assertEquals(sent, port.fans.size)
    }

    @Test fun quietStopsTheFanWhenCoolAndStartsItAt58() {
        store.setFanMode(FanMode.QUIET)
        readings = Readings(cpuC = 40, gpuC = 38)
        running()
        assertEquals("6", port.settings["fan_mode"])
        tick()
        assertEquals(0, port.fans.last())
        // Warming to 55 C: inside the 52..58 band, still off.
        readings = Readings(cpuC = 55, gpuC = 48)
        repeat(10) { tick() }
        assertEquals(0, port.fans.last())
        readings = Readings(cpuC = 60, gpuC = 55)
        repeat(10) { tick() }
        assertEquals(FanNodes.duty(FanSpeed.curve(FanProfiles.QUIET_CURVE, 60.0, 0), 50_000), port.fans.last())
        // A warm battery spins it even when the SoC is cool: the battery guard is on in Quiet.
        readings = Readings(cpuC = 40, gpuC = 38, batteryC = 40.5)
        repeat(30) { tick() }
        assertTrue("battery guard: ${port.fans.last()}", port.fans.last()!! >= FanNodes.duty(35, 50_000))
    }

    @Test fun autoRunsQuietWhenIdleAndPerformanceUnderSustainedHeavyLoad() {
        store.setFanMode(FanMode.AUTO)
        readings = Readings(cpuC = 42, gpuC = 40, drawW = 2.2, gpuBusy = 5)
        running()
        tick()
        assertEquals(AutoTier.QUIET, engine.autoFan.value)
        assertEquals(0, port.fans.last())

        // A heavy docked-class load: ~13.5 W, GPU 95%, SoC at 62 C. Auto needs RISE_S seconds before it changes curve.
        readings = Readings(cpuC = 62, gpuC = 60, drawW = 13.5, gpuBusy = 95)
        tick()
        assertEquals(AutoTier.QUIET, engine.autoFan.value)
        repeat(AutoTierPicker.RISE_S + 3) { tick() }
        assertEquals(AutoTier.PERFORMANCE, engine.autoFan.value)
        repeat(10) { tick() }
        assertEquals(FanNodes.duty(FanSpeed.curve(FanProfiles.PERFORMANCE_CURVE, 62.0, 0), 50_000), port.fans.last())

        // Back to the menu: Auto holds Performance for half a minute before it falls back to Quiet.
        readings = Readings(cpuC = 45, gpuC = 42, drawW = 2.0, gpuBusy = 3)
        repeat(10) { tick() }
        assertEquals(AutoTier.PERFORMANCE, engine.autoFan.value)
        repeat(AutoTierPicker.FALL_S) { tick() }
        assertEquals(AutoTier.QUIET, engine.autoFan.value)

        // Leaving Auto clears the published tier.
        change { store.setFanMode(FanMode.BALANCED) }
        tick()
        assertEquals(null, engine.autoFan.value)
    }

    /** The battery gives 3.2 W here and the charger the rest, so the game's real draw isn't known to be light. */
    @Test fun autoRunsAGameOnAWeakChargerBalanced() {
        store.setFanMode(FanMode.AUTO)
        val sampler = Sampler(
            paths = { SamplePaths(emptyList(), null, emptyList(), emptyList()) },
            helper = { req -> req.map { "" } },
            direct = { req -> req.map { "" } },
            battery = { BatteryNow(80, -800_000, 4_000, plugged = true) },
            thermal = { 0 },
            fps = { null },
            now = { loop.now },
        )
        val e = PowerEngine(
            store, port, port.fs, { sampler.read().copy(cpuC = 55, gpuC = 50, gpuBusy = 30) }, loop, wake,
            vendorFanMode = { port.settings["fan_mode"]?.toIntOrNull() }, now = { loop.now },
        )
        e.start(run = true, screenOn = true)
        loop.runReady()
        port.up(1)
        loop.runReady()
        e.setGame(game)
        repeat(AutoTierPicker.RISE_S + 2) { tick() }
        assertEquals(AutoTier.BALANCED, e.autoFan.value)
    }

    @Test fun autoRunsPerformanceWhileDocked() {
        store.setFanMode(FanMode.AUTO)
        readings = Readings(cpuC = 45, gpuC = 42, drawW = null, docked = true)
        running()
        tick()
        assertEquals(AutoTier.PERFORMANCE, engine.autoFan.value)
    }

    @Test fun holdStepsOncePerTick() {
        store.setFanMode(FanMode.CUSTOM)
        store.setFanStyle(FanStyle.HOLD)
        store.setHoldTemp(78)
        readings = Readings(cpuC = 83)
        running()
        tick()
        val first = port.fans.last()!!
        assertTrue("rises above default base 35%: $first", first > FanNodes.duty(35, 50_000))
        tick()
        assertTrue("continues rising with integral: ${port.fans.last()} >= $first", port.fans.last()!! >= first)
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
        assertTrue("custom curve at ~80C ramps up from 30C: ${port.fans.last()}", port.fans.last()!! >= FanNodes.duty(25, 50_000))
    }

    @Test fun previewFanTemporarilyOverridesDutyAndClearsCleanly() {
        store.setFanMode(FanMode.BALANCED)
        readings = Readings(cpuC = 40)
        running()
        tick()
        assertEquals(FanNodes.duty(20, 50_000), port.fans.last())

        engine.previewFan(75)
        loop.runReady()
        assertEquals(FanNodes.duty(75, 50_000), port.fans.last())

        engine.previewFan(null)
        loop.runReady()
        assertEquals(FanNodes.duty(20, 50_000), port.fans.last())
    }

    @Test fun screenOffWithCustomRampsDownGraduallyThenSwitchesOff() {
        store.setFanMode(FanMode.CUSTOM)
        running()
        tick()
        port.fs.files[FanNodes.STATE] = "1"
        port.fs.files[FanNodes.DUTY] = "30000"
        port.batches.clear()

        engine.setScreen(false)
        loop.runReady()
        assertNull(port.fans.last())
        // Stays in Custom (6) during ramp — no fan_mode write that would fight the ramp.
        assertEquals("6", port.settings["fan_mode"])
        assertTrue(wake.held)
        // Initial t=0 hold asserts state=1 and current duty immediately without an unguarded gap.
        assertEquals("1", port.fs.read(FanNodes.STATE))
        assertEquals("30000", port.fs.read(FanNodes.DUTY))

        // Advance to ~0.6 s and simulate the vendor's switch-off mid-ramp; recovery happens within 50 ms.
        loop.advance(600)
        port.fs.files[FanNodes.STATE] = "0"
        port.fs.files[FanNodes.DUTY] = "0"
        loop.advance(FanDriver.RAMP_STEP_MS)
        assertEquals("1", port.fs.read(FanNodes.STATE))
        assertTrue(port.fs.read(FanNodes.DUTY)!!.toInt() > 0)

        // Just before the end of the 3.0 s ramp, fan is still spinning down smoothly.
        loop.advance(2_300)
        assertEquals("1", port.fs.read(FanNodes.STATE))
        assertTrue(wake.held)

        // At 3.0 s, final step switches duty 0 and state 0 and releases the wake lock.
        loop.advance(FanDriver.RAMP_STEP_MS)
        assertEquals("0", port.fs.read(FanNodes.STATE))
        assertEquals("0", port.fs.read(FanNodes.DUTY))
        assertFalse(wake.held)

        val dutyWrites = port.writes(FanNodes.DUTY).map { it.toInt() }
        assertEquals(FanDriver.RAMP_STEPS + 1, dutyWrites.size)
        assertEquals(30_000, dutyWrites.first())
        assertEquals(0, dutyWrites.last())
        assertTrue("ramp must strictly decrease: $dutyWrites", dutyWrites.zipWithNext().all { (a, b) -> b < a })

        engine.setScreen(true)
        loop.runReady()
        assertEquals("6", port.settings["fan_mode"])
        assertEquals("10000", port.fs.read(FanNodes.DUTY))
    }

    @Test fun screenOffHandsOffSeamlesslyEvenIfVendorZeroedDutyJustBeforeBroadcast() {
        store.setFanMode(FanMode.CUSTOM)
        running()
        readings = Readings(cpuC = 80, gpuC = 80)
        tick()
        val trackedDuty = port.fans.last()!!
        assertTrue(trackedDuty > 0)
        // Simulate vendor zeroing state & duty milliseconds before ACTION_SCREEN_OFF arrives.
        port.fs.files[FanNodes.STATE] = "0"
        port.fs.files[FanNodes.DUTY] = "0"
        port.batches.clear()

        engine.setScreen(false)
        loop.runReady()

        assertNull(port.fans.last())
        assertTrue(wake.held)
        assertEquals("1", port.fs.read(FanNodes.STATE))
        assertEquals(trackedDuty.toString(), port.fs.read(FanNodes.DUTY))

        loop.advance(FanDriver.RAMP_DURATION_MS)
        assertEquals("0", port.fs.read(FanNodes.STATE))
        assertEquals("0", port.fs.read(FanNodes.DUTY))
        assertFalse(wake.held)
    }

    @Test fun screenBackOnMidRampCancelsCleanlyAndReEntersCustom() {
        store.setFanMode(FanMode.CUSTOM)
        running()
        port.fs.files[FanNodes.STATE] = "1"
        port.fs.files[FanNodes.DUTY] = "30000"
        engine.setScreen(false)
        loop.advance(600)
        assertTrue(wake.held)

        engine.setScreen(true)
        loop.runReady()
        assertFalse(wake.held)
        assertEquals("6", port.settings["fan_mode"])

        // Advancing past the original 3 s ramp must never switch the fan off.
        loop.advance(4_000)
        assertEquals("1", port.fs.read(FanNodes.STATE))
        assertFalse(port.writes(FanNodes.STATE).contains("0"))
        assertFalse(wake.held)
    }

    @Test fun helperDisconnectMidRampCancelsRampAndReleasesWakeLock() {
        store.setFanMode(FanMode.CUSTOM)
        running()
        port.fs.files[FanNodes.STATE] = "1"
        port.fs.files[FanNodes.DUTY] = "30000"
        engine.setScreen(false)
        loop.advance(400)
        assertTrue(wake.held)

        // Helper drops mid-ramp: fan.forget() cancels the ramp and releases the wake lock.
        port.status(HelperStatus.Starting)
        loop.runReady()
        assertFalse(wake.held)
        val batchesAtDisconnect = port.batches.size
        loop.advance(5_000)
        assertEquals(batchesAtDisconnect, port.batches.size)
        assertFalse(wake.held)
    }

    @Test fun screenOffWithAVendorModeDoesNothing() {
        store.setFanMode(FanMode.STOCK)
        running()
        port.batches.clear()
        engine.setScreen(false)
        loop.advance(2_000)
        assertEquals(0, wake.acquired)
        assertTrue(port.batches.isEmpty())
    }

    @Test fun nonTickSyncDoesNotReadSensors() {
        var reads = 0
        val e = PowerEngine(
            store, port, port.fs, { reads++; readings }, loop, wake,
            vendorPerfMode = { port.settings["performance_mode"]?.toIntOrNull() }, now = { loop.now },
        )
        store.setFanMode(FanMode.QUIET)
        store.setLowerClocksAsleep(true)
        e.start(run = true, screenOn = true)
        loop.runReady()
        port.up(1)
        loop.runReady()
        assertEquals("connect sync(fromTick=false) must not read sensors", 0, reads)

        store.setMode(PowerMode.BALANCED)
        e.settingsChanged()
        loop.runReady()
        assertEquals("settingsChanged sync(fromTick=false) must not read sensors", 0, reads)

        e.setScreen(false)
        e.onSleepStarted()
        loop.runReady()
        assertEquals("only the fan's guard reads at screen off", 1, reads)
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
        store.setFanMode(FanMode.STOCK)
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
        store.setFanMode(FanMode.STOCK)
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

    @Test fun changingSettingsRetriesHelperAfterGiveUp() {
        running()
        val startsBefore = port.startCount
        port.status(HelperStatus.NotRunning("root helper not running"))
        loop.runReady()
        assertEquals("root helper not running", engine.problem.value)

        store.setMode(PowerMode.BALANCED)
        engine.settingsChanged()
        loop.runReady()
        assertEquals(startsBefore + 1, port.startCount)
    }

    @Test fun fanPreviewClearsOnScreenOffAndPowerStop() {
        store.setFanMode(FanMode.QUIET)
        running()
        val normalFan = engine.desired.value?.fan
        engine.previewFan(90)
        loop.runReady()
        val previewFan = engine.desired.value?.fan as FanWant.Custom
        assertEquals(listOf(fi.voima.thor.power.store.FanPoint(30, 90), fi.voima.thor.power.store.FanPoint(95, 90)), previewFan.curve)

        // Screen off clears preview so waking does not resume a stale fan audition.
        engine.setScreen(false)
        loop.runReady()
        engine.setScreen(true)
        loop.runReady()
        assertEquals("preview must be cleared after screen-off", normalFan, engine.desired.value?.fan)

        // Stopping power also clears preview so restarting does not resume it.
        engine.previewFan(85)
        loop.runReady()
        assertEquals(listOf(fi.voima.thor.power.store.FanPoint(30, 85), fi.voima.thor.power.store.FanPoint(95, 85)), (engine.desired.value?.fan as FanWant.Custom).curve)
        engine.setRun(false)
        loop.runReady()
        engine.setRun(true)
        loop.runReady()
        port.up(2)
        loop.runReady()
        assertEquals("preview must be cleared after power stop", normalFan, engine.desired.value?.fan)
    }

    @Test fun lateFanPreviewWhileScreenOffOrStoppedIsIgnoredAndStopClearsAutoFan() {
        store.setFanMode(FanMode.AUTO)
        running()
        val normalFan = engine.desired.value?.fan
        // Tick once so Auto fan picks a tier.
        loop.advance(1_000)
        assertEquals(AutoTier.QUIET, engine.autoFan.value)

        // A late previewFan posted after screen-off must not stick and apply on wake.
        engine.setScreen(false)
        loop.runReady()
        engine.previewFan(90)
        loop.runReady()
        engine.setScreen(true)
        loop.runReady()
        assertEquals("late preview while screen off must be ignored", normalFan, engine.desired.value?.fan)

        // Stopping power clears autoFan immediately instead of leaving the stale tier in state.
        engine.setRun(false)
        loop.runReady()
        assertEquals(null, engine.autoFan.value)

        // A late previewFan posted while stopped must not stick when power starts again.
        engine.previewFan(80)
        loop.runReady()
        engine.setRun(true)
        loop.runReady()
        port.up(2)
        loop.runReady()
        assertEquals("late preview while stopped must be ignored", normalFan, engine.desired.value?.fan)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun sampleTimerIsSuppressedWhileEngineTicksAndRestartsWhenEngineStops() = runTest {
        var timerWakeups = 0
        val countingLoop = object : PowerLoop {
            override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit =
                loop.schedule(delayMs) {
                    if (delayMs > 0) timerWakeups++
                    task()
                }
        }
        val paths = SamplePaths.resolve(port.fs)
        var helperReads = 0
        val sampler = Sampler(
            paths = { paths },
            helper = { req -> helperReads++; req.map { port.fs.read(it).orEmpty() } },
            direct = { req -> req.map { "" } },
            battery = { BatteryNow(80, -1_500_000, 4_000, plugged = false) },
            thermal = { 0 },
            fps = { 60.0 },
            now = { loop.now },
        )
        val e = PowerEngine(
            store, port, port.fs, sampler, countingLoop, wake,
            vendorFanMode = { port.settings["fan_mode"]?.toIntOrNull() },
            vendorPerfMode = { port.settings["performance_mode"]?.toIntOrNull() },
            now = { loop.now },
        )
        val sampleTimer = SampleTimer(countingLoop, sampler, engineTicking = { e.ticking.value })
        val screenOn = MutableStateFlow(true)
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val timerJob = backgroundScope.launch(dispatcher) {
            sampler.needsTimer(screenOn, e.ticking).collect { want -> countingLoop.post { sampleTimer.setRunning(want) } }
        }
        val overlayJob = backgroundScope.launch(dispatcher) { sampler.sample.collect {} }

        try {
            // Start engine with helper connected: engine.ticking becomes true and suppresses sampleTimer.
            e.start(run = true, screenOn = true)
            loop.runReady()
            port.up(1)
            loop.runReady()
            runCurrent()
            loop.runReady()
            assertTrue(e.ticking.value)

            timerWakeups = 0
            helperReads = 0
            loop.advance(30_000)
            assertEquals("only PowerEngine.tick() should fire over 30 s (not duplicate sampleTimer)", 30, timerWakeups)
            assertEquals(30, helperReads)

            // Helper drops: engine stops ticking and sampleTimer immediately takes over.
            port.status(HelperStatus.NotRunning("down"))
            loop.runReady()
            runCurrent()
            loop.runReady()
            assertFalse(e.ticking.value)

            timerWakeups = 0
            helperReads = 0
            loop.advance(5_000)
            assertEquals("sampleTimer must keep 1 Hz readings running while helper is down", 5, timerWakeups)
            assertEquals(5, helperReads)

            // Helper returns: engine resumes ticking and sampleTimer stops again.
            port.up(2)
            loop.runReady()
            runCurrent()
            loop.runReady()
            assertTrue(e.ticking.value)

            timerWakeups = 0
            loop.advance(5_000)
            assertEquals("sampleTimer must yield back to PowerEngine.tick()", 5, timerWakeups)

            // Manage power off: engine stops ticking and sampleTimer restarts immediately.
            e.setRun(false)
            loop.runReady()
            runCurrent()
            loop.runReady()
            assertFalse(e.ticking.value)

            timerWakeups = 0
            loop.advance(5_000)
            assertEquals("sampleTimer must run when Manage power is off", 5, timerWakeups)

            // Screen off stops sampleTimer as well.
            screenOn.value = false
            e.setScreen(false)
            runCurrent()
            loop.runReady()

            timerWakeups = 0
            loop.advance(5_000)
            assertEquals(0, timerWakeups)
        } finally {
            overlayJob.cancel()
            timerJob.cancel()
        }
    }

    @Test fun powerEngineCallsReadThermalWhileScreenOffAndReadWhileScreenOn() {
        var fullReads = 0
        var thermalReads = 0
        val countingSensors = object : Sensors {
            override fun read(): Readings {
                fullReads++
                return readings
            }
            override fun readThermal(): Readings {
                thermalReads++
                return readings
            }
        }
        val e = PowerEngine(
            store, port, port.fs, countingSensors, loop, wake,
            vendorFanMode = { port.settings["fan_mode"]?.toIntOrNull() }, now = { loop.now },
        )
        store.setFanMode(FanMode.QUIET)
        e.start(run = true, screenOn = true)
        loop.runReady()
        port.up(1)
        loop.runReady()

        repeat(3) { tick() }
        assertEquals(3, fullReads)
        assertEquals(0, thermalReads)

        e.setScreen(false)
        loop.runReady()
        assertEquals(3, fullReads)
        assertEquals(1, thermalReads)

        repeat(5) { loop.advance(PowerEngine.CHECK_MS) }
        e.checkFan()
        loop.runReady()
        assertEquals(3, fullReads)
        assertEquals(7, thermalReads)

        e.setScreen(true)
        loop.runReady()
        tick()
        assertEquals(4, fullReads)
        assertEquals(7, thermalReads)
    }

    @Test fun screenOffChecksOnBypassPowerUseThermalOnlyReadsAndPreserveSafetyGuard() {
        port.fs.files["/sys/class/thermal/thermal_zone0/type"] = "cpu-0-0"
        port.fs.files["/sys/class/thermal/thermal_zone1/type"] = "gpuss-0"
        port.fs.files["/sys/class/thermal/thermal_zone2/type"] = "battery"
        port.fs.files["/sys/class/thermal/thermal_zone3/type"] = "xo-therm"
        port.fs.files["/sys/class/thermal/thermal_zone0/temp"] = "42000"
        port.fs.files["/sys/class/thermal/thermal_zone1/temp"] = "40000"
        port.fs.files["/sys/class/thermal/thermal_zone2/temp"] = "29000"
        port.fs.files["/sys/class/thermal/thermal_zone3/temp"] = "38000"
        port.fs.files["$gpu/gpu_busy_percentage"] = "25 %"
        port.fs.files[FanNodes.DUTY] = "15000"
        port.fs.files[ProcStat.PATH] = "cpu  100 0 50 850 0 0 0 0\ncpu0 50 0 25 425 0 0 0 0\n"
        port.fs.files[UsbInput.CURRENT] = "1500000"
        port.fs.files[UsbInput.VOLTAGE] = "5000000"

        val samplePaths = SamplePaths.resolve(port.fs)
        val guardLock = FakeWakeLock()
        val alarmDelays = mutableListOf<Long>()
        val alarm = object : CheckAlarm {
            override fun set(delayMs: Long) { alarmDelays += delayMs }
            override fun cancel() = Unit
        }

        var helperRoundTrips = 0
        var procStatReads = 0
        var gpuBusyReads = 0
        var fanDutyReads = 0
        var usbInputRoundTrips = 0
        var batteryCurrentIpcs = 0
        val sampler = Sampler(
            paths = { samplePaths },
            helper = { req ->
                helperRoundTrips++
                if (req == UsbInput.PATHS) usbInputRoundTrips++
                if (ProcStat.PATH in req) procStatReads++
                if (req.any { it.endsWith("gpu_busy_percentage") }) gpuBusyReads++
                if (FanNodes.DUTY in req) fanDutyReads++
                req.map { port.fs.read(it).orEmpty() }
            },
            direct = { req -> req.map { "" } },
            battery = {
                batteryCurrentIpcs++
                BatteryNow(percent = 100, currentUa = 0, voltageMv = 4_400, plugged = true, tempC = 29.0)
            },
            thermal = { 0 },
            fps = { null },
            now = { loop.now },
            batteryThermal = { BatteryThermal(plugged = true, tempC = 29.0) },
        )

        val e = PowerEngine(
            store, port, port.fs, sampler, loop, wake,
            vendorFanMode = { port.settings["fan_mode"]?.toIntOrNull() },
            vendorPerfMode = { port.settings["performance_mode"]?.toIntOrNull() },
            now = { loop.now },
            guardLock = guardLock,
            alarm = alarm,
        )
        store.setFanMode(FanMode.QUIET)
        e.start(run = true, screenOn = true)
        loop.runReady()
        port.up(1)
        loop.runReady()
        tick()
        assertEquals(7.5, sampler.sample.value.watts!!, 1e-6)
        assertEquals(25, sampler.sample.value.gpuBusy)

        // Enter screen-off on bypass power (plugged at 100%) and run 20 scheduled screen-off checks (every 20 s).
        e.setScreen(false)
        loop.runReady()
        helperRoundTrips = 0
        procStatReads = 0
        gpuBusyReads = 0
        fanDutyReads = 0
        usbInputRoundTrips = 0
        batteryCurrentIpcs = 0
        alarmDelays.clear()

        repeat(20) { loop.advance(PowerEngine.CHECK_MS) }
        assertEquals("20 thermal-only helper calls (vs 40 before)", 20, helperRoundTrips)
        assertEquals(0, procStatReads)
        assertEquals(0, gpuBusyReads)
        assertEquals(0, fanDutyReads)
        assertEquals(0, batteryCurrentIpcs)
        assertEquals(0, usbInputRoundTrips)
        assertEquals("alarm cadence must stay WAKE_MS on every check", List(20) { PowerEngine.WAKE_MS }, alarmDelays)

        // Safety Rule #10: sustained warm chip (2 checks >= 65 C), GPU, battery zone, and board trigger ScreenOffGuard fan responses.
        port.fs.files["/sys/class/thermal/thermal_zone0/temp"] = "65000"
        loop.advance(PowerEngine.CHECK_MS)
        loop.advance(PowerEngine.CHECK_MS)
        assertEquals(FanNodes.duty(30, 50_000), port.fans.last())
        assertTrue(guardLock.held)

        port.fs.files["/sys/class/thermal/thermal_zone0/temp"] = "42000"
        port.fs.files["/sys/class/thermal/thermal_zone1/temp"] = "105000"
        loop.advance(PowerEngine.CHECK_MS)
        assertEquals(FanNodes.duty(100, 50_000), port.fans.last())

        port.fs.files["/sys/class/thermal/thermal_zone1/temp"] = "40000"
        port.fs.files["/sys/class/thermal/thermal_zone2/temp"] = "44000"
        loop.advance(PowerEngine.CHECK_MS)
        assertEquals(FanNodes.duty(80, 50_000), port.fans.last())

        port.fs.files["/sys/class/thermal/thermal_zone2/temp"] = "29000"
        port.fs.files["/sys/class/thermal/thermal_zone3/temp"] = "74000"
        loop.advance(PowerEngine.CHECK_MS)
        assertEquals(FanNodes.duty(75, 50_000), port.fans.last())

        // Wake 200 ms after a screen-off check: full screen-on read returns complete telemetry, never incomplete thermal-only sample.
        port.fs.files["/sys/class/thermal/thermal_zone3/temp"] = "38000"
        loop.advance(200)
        e.setScreen(true)
        loop.runReady()
        val afterWake = sampler.take()
        assertEquals(7.5, afterWake.watts!!, 1e-6)
        assertEquals(25, afterWake.gpuBusy)
        assertEquals(20, afterWake.fanPercent)
        assertEquals(42, afterWake.cpuC)
        assertEquals(38.0, afterWake.skinC!!, 1e-6)
        assertTrue(afterWake.coreBusy.isEmpty())
    }
}
