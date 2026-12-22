package fi.voima.thor.power.auto

import fi.voima.thor.power.facade.RecordingAutoIo
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.power.device.BufferFates
import fi.voima.thor.power.device.Bursts
import fi.voima.thor.power.device.FrameGenSource
import fi.voima.thor.power.device.FrameProbe
import fi.voima.thor.power.device.FrameRead
import fi.voima.thor.power.device.OverlayLayer
import fi.voima.thor.power.device.FrameWindow
import fi.voima.thor.power.device.GpuTable
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.device.RefreshRates
import fi.voima.thor.power.engine.AutoOutput
import fi.voima.thor.power.engine.FakeLoop
import fi.voima.thor.power.engine.FakePort
import fi.voima.thor.power.engine.FakeWakeLock
import fi.voima.thor.power.engine.PowerEngine
import fi.voima.thor.power.engine.Readings
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.store.PowerStore
import fi.voima.thor.power.store.Priority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

class FakeHost : AutoHost {
    var game: String? = null
    var table: GpuTable? = GpuTable("/gpu", (0 until 9).map { 900_000_000L - it * 75_000_000L })
    val outputs = mutableListOf<AutoOutput?>()
    private var tickListener: (Readings) -> Unit = {}
    private var stopListener: () -> Unit = {}

    val last: AutoOutput? get() = outputs.last()

    fun tick(r: Readings = Readings(cpuC = 60, gpuC = 60)) = tickListener(r)
    fun stop() = stopListener()

    override fun setAuto(output: AutoOutput?) {
        outputs += output
    }
    override fun game() = game
    override fun gpu() = table
    override fun onTick(listener: (Readings) -> Unit) {
        tickListener = listener
    }
    override fun onStop(listener: () -> Unit) {
        stopListener = listener
    }
}

class FakeIo : AutoIo {
    /** The window for a target fps; on target with no late frames by default. */
    var window: (Int) -> FrameWindow? = { FrameWindow(it.toLong(), it.toDouble(), 0) }
    var gpuBusy = "50 %"
    var identity: String? = null
    val frameCalls = mutableListOf<Triple<String, Int, Int>>()
    /** A whole read, probe included, for a target fps and whether a probe was asked; [window] when null. */
    var read: ((Int, Boolean) -> FrameRead?)? = null
    val probes = mutableListOf<Boolean>()
    val gpuSweeps = mutableListOf<Boolean>()
    val overlays = mutableListOf<String?>()
    var identityReads = 0
    var stops = 0
    private var reads = 0L

    override fun frames(pkg: String, targetFps: Int, refreshHz: Int, probe: Boolean, overlay: String?, gpuSweep: Boolean): FrameRead? {
        frameCalls += Triple(pkg, targetFps, refreshHz)
        probes += probe
        gpuSweeps += gpuSweep
        overlays += overlay
        return read?.let { it(targetFps, probe) } ?: window(targetFps)?.let { FrameRead(it) }
    }
    override fun framesStop() {
        stops++
    }
    override fun read(paths: List<String>): List<String> {
        reads++
        return paths.map { if (it == "/proc/stat") "cpu  1 1 1 1\ncpu0 ${reads * 20} 0 0 ${reads * 80}\ncpu7 ${reads * 30} 0 0 ${reads * 70}" else gpuBusy }
    }
    override fun gameIdentity(): String? {
        identityReads++
        return identity
    }
}

@RunWith(RobolectricTestRunner::class)
class AutoRunnerTest {
    private val pkg = "com.studio.game"
    private val host = FakeHost()
    private val io = FakeIo()
    private var settings = PowerSettings()
    private var rates: RefreshRates? = RefreshRates("120.0", "120.0")
    private var clock = 0L
    private val memory = AutoMemory(InMemoryStorage())
    private val display = object : MainDisplay {
        override fun modesHz() = listOf(60f, 120f)
        override fun currentHz() = 60f
    }
    private val runner = AutoRunner(host, io, { settings }, { rates }, display, memory, { clock }, frameGenOn = true).also { it.attach() }

    private fun tick(n: Int = 1) = repeat(n) {
        host.tick()
        clock += 1_000
    }

    @Test fun aGameInFrontWithAutoStartsASessionAndLeavingEndsIt() {
        tick()
        assertTrue("no game, no session", host.outputs.isEmpty())

        host.game = pkg
        tick()
        assertEquals(AutoOutput(pkg, 0, false, 120), host.last)
        assertEquals(Triple(pkg, 120, 120), io.frameCalls.last())
        val status = runner.status.value!!
        assertEquals(120, status.target.fps)
        assertEquals(900, status.gpuMhz)
        assertEquals(pkg, status.key)

        host.game = null
        tick()
        assertNull(host.last)
        assertEquals(1, io.stops)
        assertNull(runner.status.value)
    }

    @Test fun aModeChangeEndsTheSession() {
        host.game = pkg
        tick()
        settings = settings.copy(mode = PowerMode.MAX)
        tick()
        assertNull(host.last)
        assertEquals(1, io.stops)
        val count = host.outputs.size
        tick(3)
        assertEquals(count, host.outputs.size)
    }

    @Test fun theHostStoppingEndsTheSession() {
        host.game = pkg
        tick()
        host.stop()
        assertNull(host.last)
        assertEquals(1, io.stops)
        host.stop()
        assertEquals("ending twice does nothing", 1, io.stops)
    }

    @Test fun theSessionStepsTheControllerAndFeedsTheEngine() {
        host.game = pkg
        tick(5)
        assertEquals(1, host.last!!.gpuLevel)
        assertEquals(1, runner.status.value!!.gpuLevel)
        assertEquals(825, runner.status.value!!.gpuMhz)
    }

    @Test fun aRefreshChangeKeepsTheTargetAndReResolvesWithinThreeSeconds() {
        settings = settings.copy(frameShare = FrameShare.HALF)
        host.game = pkg
        tick()
        assertEquals(60, host.last!!.frameFps)
        rates = RefreshRates("60.0", "60.0")
        tick(3)
        assertEquals("60 fps stays 60 at 60 Hz", 60, host.last!!.frameFps)
        assertEquals(Triple(pkg, 60, 60), io.frameCalls.last())
    }

    @Test fun aTargetTheScreenCannotHoldRunsAsTheNearestFasterAndComesBack() {
        settings = settings.copy(frameShare = FrameShare.MATCH)
        host.game = pkg
        tick()
        assertEquals(120, host.last!!.frameFps)
        rates = RefreshRates("60.0", "60.0")
        tick(3)
        assertEquals(60, host.last!!.frameFps)
        assertEquals("60 fps", runner.status.value!!.target.label)
        rates = RefreshRates("120.0", "120.0")
        tick(3)
        assertEquals(120, host.last!!.frameFps)
    }

    @Test fun aSavedTargetNotOfferedRunsAsTheNearestFaster() {
        settings = settings.copy(frameShare = FrameShare.THIRD)
        rates = RefreshRates("60.0", "60.0")
        host.game = pkg
        tick()
        assertEquals(60, host.last!!.frameFps)
        assertEquals("60 fps", runner.status.value!!.target.label)
    }

    @Test fun aShareChangeAppliesAtTheNextTick() {
        host.game = pkg
        tick()
        settings = settings.copy(frameShare = FrameShare.QUARTER)
        tick()
        assertEquals(30, host.last!!.frameFps)
    }

    @Test fun anUnreadableRateUsesTheCurrentModeThenHolds60() {
        rates = null
        host.game = pkg
        tick()
        assertEquals("display 0's current mode", 60, host.last!!.frameFps)
    }

    @Test fun theGameIdentityKeysTheSessionAndAChangeStartsANewOne() {
        io.identity = "steam:111"
        host.game = pkg
        tick()
        assertEquals("$pkg#steam:111", runner.status.value!!.key)
        assertEquals(1, io.identityReads)

        io.identity = "Hades.exe"
        tick(29)
        assertEquals("$pkg#steam:111", runner.status.value!!.key)
        assertEquals(0, io.stops)
        tick()
        assertEquals("$pkg#exe:Hades.exe", runner.status.value!!.key)
        assertEquals(2, io.identityReads)
        assertEquals(1, io.stops)
        assertTrue("the old session's output was cleared", host.outputs.contains(null))
        assertEquals(pkg, host.last!!.pkg)
    }

    @Test fun theSameIdentityKeepsTheSession() {
        io.identity = "steam:111"
        host.game = pkg
        tick(31)
        assertEquals(0, io.stops)
        assertFalse(host.outputs.contains(null))
    }

    @Test fun aGamesOwnSettingsWinOverTheGlobalOnes() {
        settings = PowerSettings(
            mode = PowerMode.MAX,
            perGame = true,
            games = mapOf(pkg to GameSettings(pkg, mode = GameMode.Of(PowerMode.AUTO), share = FrameShare.HALF, priority = Priority.SMOOTH, park = false)),
        )
        host.game = pkg
        tick(11)
        assertEquals(60, host.last!!.frameFps)
        assertEquals("Smooth waits 12 ticks", 0, host.last!!.gpuLevel)
        tick()
        assertEquals(1, host.last!!.gpuLevel)
        tick(30)
        assertFalse("park is off for this game", host.last!!.parkBig)
    }

    @Test fun theGlobalParkParksAfterTwentyTicks() {
        io.gpuBusy = "86 %"
        host.game = pkg
        tick(19)
        assertFalse(host.last!!.parkBig)
        tick()
        assertTrue(host.last!!.parkBig)
        assertTrue(runner.status.value!!.parked)
    }

    @Test fun aGameWithItsOwnNonAutoModeGetsNoSession() {
        settings = PowerSettings(perGame = true, games = mapOf(pkg to GameSettings(pkg, mode = GameMode.Stock)))
        host.game = pkg
        tick(3)
        assertTrue(host.outputs.isEmpty())
    }

    @Test fun perGameOffIgnoresTheGamesOwnSettings() {
        settings = PowerSettings(perGame = false, games = mapOf(pkg to GameSettings(pkg, mode = GameMode.Of(PowerMode.MAX))))
        host.game = pkg
        tick()
        assertEquals(120, host.last!!.frameFps)
    }

    @Test fun notRenderingShowsInTheStatus() {
        io.window = { null }
        host.game = pkg
        tick()
        assertTrue(runner.status.value!!.notRendering)
    }

    @Test fun aRememberedGameStartsOneLevelAboveItsLevel() {
        memory.remember(pkg, 120, 4)
        host.game = pkg
        tick()
        assertEquals(3, host.last!!.gpuLevel)
    }

    @Test fun anEarlyMissForgetsTheRememberedLevel() {
        memory.remember(pkg, 120, 4)
        io.window = { FrameWindow(it.toLong(), it.toDouble(), 5) }
        host.game = pkg
        tick()
        assertNull(memory.level(pkg, 120))
    }

    @Test fun theSessionEndRemembersWhatHeldForSixtyTicks() {
        io.gpuBusy = "86 %"
        host.game = pkg
        tick(60)
        host.game = null
        tick()
        assertEquals(0, memory.level(pkg, 120))
    }

    @Test fun runsOnTheEngineLoopAndEndsWhenTheScreenGoesOff() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val store = PowerStore(context.getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE))
        val port = FakePort()
        val loop = FakeLoop()
        val engine = PowerEngine(store, port, port.fs, { Readings(cpuC = 60, gpuC = 60) }, loop, FakeWakeLock())
        val io = FakeIo()
        val runner = AutoRunner(EngineHost(engine), io, { store.value }, { rates }, display, AutoMemory(InMemoryStorage()), { loop.now }, frameGenOn = true)
        runner.attach()
        engine.start(run = true, screenOn = true)
        loop.runReady()
        port.up(1)
        loop.runReady()
        engine.setGame(pkg)
        loop.advance(1_000)
        loop.runReady()
        assertEquals(mapOf(pkg to 120), engine.desired.value!!.frameCaps)
        assertEquals(pkg, runner.status.value!!.pkg)

        engine.setScreen(false)
        loop.runReady()
        assertNull(runner.status.value)
        assertEquals(1, io.stops)
        assertEquals(emptyMap<String, Int>(), engine.desired.value!!.frameCaps)
    }

    // ---- Frame generation ----

    private val pairs = FrameProbe(BufferFates(64, 0), Bursts(128, 64), null)
    private val plain = FrameProbe(BufferFates(64, 0), Bursts(128, 128), null)

    private fun reads(fps: Double, probe: () -> FrameProbe) {
        io.read = { _, probed -> FrameRead(FrameWindow(fps.toLong(), fps, 0), if (probed) probe() else null) }
    }

    @Test fun frameGenerationAboveTheTargetLiftsTheCapUntilItGoesAway() {
        rates = RefreshRates("60.0", "60.0")
        settings = settings.copy(frameShare = FrameShare.QUARTER)
        reads(60.0) { pairs }
        host.game = pkg
        tick()
        assertEquals("one probe isn't enough", 30, host.last!!.frameFps)
        tick(4)
        assertNull("a 30 cap would drop every generated frame", host.last!!.frameFps)
        val status = runner.status.value!!
        assertEquals(2, status.frameGen!!.multiplier)
        assertEquals(30.0, status.frameGen!!.realFps, 0.01)
        assertTrue(status.frameGenPaces)
        assertEquals(listOf(true, false, true, false, false), io.probes.take(5))

        reads(30.0) { plain }
        tick(20)
        assertEquals("the cap comes back once frame generation is gone", 30, host.last!!.frameFps)
        assertNull(runner.status.value!!.frameGen)
        assertFalse(runner.status.value!!.capLifted)
    }

    @Test fun frameGenerationAtTheTargetKeepsTheCap() {
        rates = RefreshRates("60.0", "60.0")
        settings = settings.copy(frameShare = FrameShare.HALF)
        reads(60.0) { pairs }
        host.game = pkg
        tick(5)
        assertEquals(2, runner.status.value!!.frameGen?.multiplier)
        assertEquals(60, host.last!!.frameFps)
        assertFalse(runner.status.value!!.frameGenPaces)
    }

    @Test fun dropsUnderItsOwnCapAreCheckedWithoutTheCap() {
        rates = RefreshRates("60.0", "60.0")
        settings = settings.copy(frameShare = FrameShare.QUARTER)
        reads(28.4) { FrameProbe(BufferFates(64, 60), Bursts(128, 128), null) }
        host.game = pkg
        tick()
        assertNull("lifted to look", host.last!!.frameFps)
        assertTrue(runner.status.value!!.capLifted)
        assertNull(runner.status.value!!.frameGen)
        tick(4)
        assertEquals(2, runner.status.value!!.frameGen?.multiplier)
        assertNull(host.last!!.frameFps)
    }

    @Test fun anOverlaysFramesAreTheShownRate() {
        rates = RefreshRates("60.0", "60.0")
        settings = settings.copy(frameShare = FrameShare.HALF)
        val overlay = FrameProbe(BufferFates(30, 0), Bursts(30, 30), OverlayLayer("com.fg.overlay/Overlay#9", 60.0))
        io.read = { _, probed -> FrameRead(FrameWindow(30, 30.0, 0), overlay.takeIf { probed }, FrameWindow(60, 60.0, 0)) }
        host.game = pkg
        tick(5)
        assertEquals(FrameGenSource.OVERLAY, runner.status.value!!.frameGen?.source)
        tick()
        assertEquals("com.fg.overlay/Overlay#9", io.overlays.last())
        assertEquals("the game layer is late against 60 / 2", Triple(pkg, 30, 60), io.frameCalls.last())
        assertEquals("the cap only touches the game, not the overlay", 60, host.last!!.frameFps)
        assertFalse(runner.status.value!!.notRendering)
    }

    @Test fun withoutFrameGenerationNothingChanges() {
        host.game = pkg
        tick(10)
        assertTrue(host.outputs.all { it?.frameFps == 120 })
        assertNull(runner.status.value!!.frameGen)
        assertTrue(io.overlays.all { it == null })
    }
}

class RecordingAutoIoTest {
    @Test fun aRateShowsOnlyForTheGameItWasMeasuredFor() {
        val io = object : AutoIo by FakeIo() {
            override fun frames(pkg: String, targetFps: Int, refreshHz: Int, probe: Boolean, overlay: String?, gpuSweep: Boolean) =
                FrameRead(FrameWindow(frames = 126, fps = 63.0, late = 0))
        }
        val recording = RecordingAutoIo(io)
        recording.frames("first", 60, 60, false, null, false)
        assertEquals(63.0, recording.fps("first")!!, 0.0)
        assertNull(recording.fps("second"))
        assertNull(recording.fps(null))
        recording.framesStop()
        assertNull(recording.fps("first"))
    }
}
