package fi.voima.thor.power.engine

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.helper.LedgerCodec
import fi.voima.thor.power.auto.AutoMemory
import fi.voima.thor.power.auto.AutoRunner
import fi.voima.thor.power.auto.EngineHost
import fi.voima.thor.power.auto.FakeIo
import fi.voima.thor.power.auto.InMemoryStorage
import fi.voima.thor.power.auto.MainDisplay
import fi.voima.thor.power.device.FakeThor
import fi.voima.thor.power.device.FrameWindow
import fi.voima.thor.power.device.HandBackState
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.device.RefreshRates
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.PowerStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * DroidDeck and AYN's own services write the same GPU files. Power leaves the GPU to the first and keeps winning from the
 * second. The game runs at 120 fps and needs 401 MHz (level [need]).
 */
@RunWith(RobolectricTestRunner::class)
class OtherGpuAppTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = PowerStore(context.getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE)).apply { setManage(true) }
    private val gpu = "/sys/class/kgsl/kgsl-3d0"
    private val max = "$gpu/max_pwrlevel"
    private val min = "$gpu/min_pwrlevel"
    private val hz = listOf(680, 615, 550, 475, 401, 348, 295, 220, 125).map { it * 1_000_000L }
    private val need = 4
    private val floor = 7
    private val game = "com.droiddeck.launcher"
    private val storage = InMemoryStorage()
    private val fs = FakeThor.fs().also { it.files["$gpu/gpu_available_frequencies"] = hz.joinToString(" ") }
    private val port = FakePort(fs)
    private val loop = FakeLoop()
    private var installed = true
    private var pinned = false
    private val io = FakeIo().also { io ->
        io.window = { target ->
            // The kernel goes as slow as the game allows, within the levels; a pinned clock sits at the top of them.
            val level = if (pinned) level(max) else maxOf(level(max), minOf(level(min), need))
            val fps = if (level <= need) target.toDouble() else target * hz[level].toDouble() / hz[need]
            io.gpuBusy = if (level <= need) "${hz[need] * 75 / hz[level]} %" else "100 %"
            FrameWindow(fps.toLong(), fps, if (level <= need) 0 else 20)
        }
    }
    private val engine by lazy {
        PowerEngine(store, port, fs, { Readings(cpuC = 50, gpuC = 45) }, loop, FakeWakeLock(), now = { loop.now }, otherGpuApp = { installed })
    }

    private fun level(path: String) = fs.read(path)!!.toInt()
    private fun says(answer: String?) { port.answers[OtherGpuApp.LOOK] = answer }
    private fun looks() = port.shells.count { it == OtherGpuApp.LOOK }
    private fun gpuWrites() = port.writes(max).size + port.writes(min).size

    private fun run(mode: PowerMode, inFront: String? = game, up: Int = 1) {
        store.setMode(mode)
        val display = object : MainDisplay {
            override fun modesHz() = listOf(60f, 120f)
            override fun currentHz() = 120f
        }
        AutoRunner(EngineHost(engine), io, { store.value }, { RefreshRates("120.0", "120.0") }, display, AutoMemory(storage), { loop.now }).attach()
        engine.start(run = true, screenOn = true)
        loop.runReady()
        port.up(up)
        loop.runReady()
        engine.setGame(inFront)
        loop.runReady()
    }

    /** [each] runs right after our tick, as another writer would. */
    private fun seconds(n: Int, each: () -> Unit = {}) = repeat(n) { loop.advance(1_000); each() }

    /** DroidDeck writes only when it takes over: a level changed by someone else makes it stop. */
    private fun droidDeckLimits(level: Int) {
        says("limits")
        fs.files[max] = "$level"
        fs.files[min] = "$level"
    }

    @Test fun aForcedClockStaysAndAutoLearnsNothing() {
        says("none")
        run(PowerMode.AUTO)
        seconds(3)
        droidDeckLimits(0)
        seconds(6)
        val before = gpuWrites()
        assertEquals(GpuTaker.LIMITS, engine.gpuTaker.value)
        seconds(400) { assertEquals(0 to 0, level(max) to level(min)) }
        assertEquals("no GPU writes", before, gpuWrites())
        engine.setGame(null)
        seconds(2)
        assertNull("nothing remembered: ${storage.text}", AutoMemory(storage).level(game, 120))
    }

    /** The driver holds the clock up only as far as the levels allow, and DroidDeck writes none of them. */
    @Test fun aPinnedClockGetsTheWholeRangeOnce() {
        says("none")
        run(PowerMode.AUTO)
        seconds(120)
        assertTrue("Auto had a limit", level(max) > 0)
        says("pin")
        pinned = true
        seconds(6)
        assertEquals(0 to 8, level(max) to level(min))
        val before = gpuWrites()
        seconds(300) { fs.files[min] = "4" }
        assertEquals(before, gpuWrites())
        assertEquals(0, level(max))
    }

    @Test fun aLimitIsLeftAloneInEveryModeWhileTheCpuGoesOn() {
        for (mode in PowerMode.entries) {
            store.setCustomLimits(Limits(gpuKhz = 295_000))
            says("limits")
            fs.files[max] = "5"
            fs.files[min] = "8"
            port.batches.clear()
            run(mode, up = mode.ordinal + 1)
            seconds(30)
            assertEquals("$mode", 0, gpuWrites())
            assertTrue("$mode sets the CPU", port.writes("${FakeThor.CPUFREQ}/policy0/scaling_max_freq").isNotEmpty())
            engine.setRun(false)
            loop.runReady()
        }
    }

    @Test fun aGameSetToStockLeavesItAloneToo() {
        store.saveGame(GameSettings(game, mode = GameMode.Stock))
        store.setPerGame(true)
        droidDeckLimits(5)
        run(PowerMode.MAX)
        seconds(10)
        assertEquals(0, gpuWrites())
    }

    @Test fun powerTakesOverAgainOnceItIsReallyGone() {
        droidDeckLimits(5)
        run(PowerMode.BALANCED)
        seconds(10)
        says("none")
        while (looks() < 100 && engine.gpuTaker.value != null && loop.now < 60_000) {
            seconds(1)
            if (port.shells.last() == OtherGpuApp.LOOK && engine.gpuTaker.value != null) assertEquals(0, gpuWrites())
        }
        assertNull(engine.gpuTaker.value)
        seconds(1)
        assertEquals(0 to floor, level(max) to level(min))
        assertTrue("within 8 s", loop.now <= 18_000)
    }

    @Test fun lettingGoForAMomentBetweenGamesIsNotGone() {
        droidDeckLimits(5)
        run(PowerMode.BALANCED)
        seconds(4)
        repeat(20) {
            says("none")
            while (port.shells.size.let { n -> seconds(1); port.shells.size == n }) Unit
            says("limits")
            seconds(3)
            assertEquals(GpuTaker.LIMITS, engine.gpuTaker.value)
        }
        assertEquals(0, gpuWrites())
    }

    @Test fun noAnswerKeepsWhatWasKnown() {
        run(PowerMode.BATTERY_SAVER)
        says(null)
        port.failing += OtherGpuApp.LOOK
        fs.files[max] = "0"
        seconds(2)
        assertEquals("in doubt it goes as before", 6, level(max))
        port.failing.clear()
        droidDeckLimits(3)
        seconds(6)
        port.failing += OtherGpuApp.LOOK
        seconds(30)
        assertEquals(GpuTaker.LIMITS, engine.gpuTaker.value)
        assertEquals(3, level(max))
    }

    // ---- AYN's own writes ------------------------------------------------------------------------------------------

    /** `pservice` writes max 0 and min 1, 2 or 4 as root, every few seconds, through a read-only file. */
    @Test fun aynsWritesStillLose() {
        for (here in listOf(true, false)) for (front in listOf("com.studio.game", "com.droiddeck.launcher")) {
            installed = here
            says("none")
            run(PowerMode.BATTERY_SAVER, front, up = 1 + (if (here) 2 else 0) + front.length % 2)
            for (m in listOf("1", "2", "4", "0", "7")) {
                seconds(20) { fs.files[max] = "0"; fs.files[min] = m }
                seconds(1)
                assertEquals("installed=$here $front min=$m", 6 to floor, level(max) to level(min))
                assertNull(engine.gpuTaker.value)
            }
            engine.setRun(false)
            loop.runReady()
        }
    }

    @Test fun autoGoesOnLearningUnderAynsWrites() {
        says("none")
        run(PowerMode.AUTO)
        // About how often it shows in the Thor's logs.
        repeat(40) { seconds(9); seconds(1) { fs.files[max] = "0"; fs.files[min] = "4" } }
        engine.setGame(null)
        seconds(2)
        assertEquals(need, AutoMemory(storage).level(game, 120))
    }

    @Test fun aThorWithoutTheAppIsNeverAsked() {
        installed = false
        says("limits")
        run(PowerMode.AUTO, "com.studio.game")
        seconds(60) { fs.files[max] = "0" }
        assertEquals(0, looks())
        assertNull(engine.gpuTaker.value)
    }

    // ---- Handing back ----------------------------------------------------------------------------------------------

    @Test fun managePowerOffLeavesItsLevelsAndGivesTheRestBack() {
        droidDeckLimits(5)
        run(PowerMode.BATTERY_SAVER)
        seconds(3)
        engine.setRun(false)
        loop.runReady()
        assertEquals(5 to 5, level(max) to level(min))
        assertEquals("2016000", fs.read("${FakeThor.CPUFREQ}/policy0/scaling_max_freq"))
        assertNull(engine.gpuTaker.value)
    }

    @Test fun managePowerOffJustAfterItLeftOpensTheGpu() {
        droidDeckLimits(5)
        run(PowerMode.BATTERY_SAVER)
        seconds(3)
        says("none")
        engine.setRun(false)
        loop.runReady()
        assertEquals(0 to 8, level(max) to level(min))
    }

    @Test fun theHelperHearsItToo() {
        val state = HandBackState(gpuLeft = true)
        assertEquals(state, LedgerCodec.parse(LedgerCodec.fields(state)))
        assertEquals(HandBackState(), LedgerCodec.parse(LedgerCodec.fields(HandBackState())))
    }

    // ---- Levels from before ----------------------------------------------------------------------------------------

    @Test fun onlyTheSlowestLevelOfItsGamesIsForgottenAndOnlyOnce() {
        AutoMemory(storage).run {
            remember("$game#steam:1", 120, floor)
            remember("$game#steam:1", 60, 5)
            remember("$game#steam:2", 60, floor)
            remember("com.droiddeck.launcherx", 60, floor)
            remember("com.studio.game", 60, floor)
        }
        AutoMemory(storage).dropTaughtByOther(OtherGpuApp::isIts, floor)
        val after = AutoMemory(storage)
        assertNull(after.level("$game#steam:1", 120))
        assertEquals(5, after.level("$game#steam:1", 60))
        assertNull(after.level("$game#steam:2", 60))
        assertEquals(floor, after.level("com.droiddeck.launcherx", 60))
        assertEquals(floor, after.level("com.studio.game", 60))
        after.remember("$game#steam:2", 60, floor)
        AutoMemory(storage).run {
            dropTaughtByOther(OtherGpuApp::isIts, floor)
            assertEquals("learned since", floor, level("$game#steam:2", 60))
        }
    }
}
