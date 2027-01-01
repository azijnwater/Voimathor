package fi.voima.thor.power.auto

import fi.voima.thor.core.helper.FrameCodec
import fi.voima.thor.core.helper.Wire
import fi.voima.thor.power.facade.RecordingAutoIo
import fi.voima.thor.power.facade.ScreenRate
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Thor
import fi.voima.thor.power.device.BufferFates
import fi.voima.thor.power.device.Bursts
import fi.voima.thor.power.device.FrameGenSource
import fi.voima.thor.power.device.FrameProbe
import fi.voima.thor.power.device.FrameRead
import fi.voima.thor.power.device.OverlayLayer
import fi.voima.thor.power.device.FrameWindow
import fi.voima.thor.power.device.TimeStats
import fi.voima.thor.power.device.GpuTable
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.device.PowerPlans
import fi.voima.thor.power.device.RefreshRates
import fi.voima.thor.power.engine.AutoOutput
import fi.voima.thor.power.engine.FakeLoop
import fi.voima.thor.power.engine.FakePort
import fi.voima.thor.power.engine.FakeWakeLock
import fi.voima.thor.power.engine.PowerEngine
import fi.voima.thor.power.engine.Readings
import fi.voima.thor.power.engine.Tuning
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.store.PowerStore
import fi.voima.thor.power.store.Priority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter.from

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

    @Test fun aRememberedLevelThatHalvesTheRateIsForgotten() {
        settings = settings.copy(frameShare = FrameShare.HALF)
        memory.remember(pkg, 60, 8)
        // The remembered level is one slower than where a session starts; there the game falls to half its rate.
        io.window = { if (runner.status.value?.gpuLevel == 8) FrameWindow(30, 30.0, 30) else FrameWindow(60, 60.0, 0) }
        host.game = pkg
        tick(30)
        assertNull(memory.level(pkg, 60))
        tick(90)
        host.game = null
        tick()
        assertEquals("the level that did hold", 7, memory.level(pkg, 60))
        assertTrue(runner.log.lines { _, key -> key }.first().second.startsWith("$pkg, target 60 fps"))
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

    // ---- A game known for its jumping load: the GPU is ready from its first second ----

    @Test fun theFloorOfAKnownGameEndsWithTheGameTheModeTheTargetAndTheSession() {
        val auto = settings
        fun known() {
            settings = auto
            memory.setLoadJumps(pkg, true)
            host.game = pkg
            tick()
            assertTrue(host.last!!.holdForJumps)
        }
        known()
        host.game = "com.studio.other"
        tick()
        assertEquals("another game", "com.studio.other" to false, host.last!!.let { it.pkg to it.holdForJumps })
        known()
        host.game = null
        tick()
        assertNull("no game", host.last)
        known()
        host.stop()
        assertNull("screen off", host.last)
        known()
        settings = auto.copy(mode = PowerMode.MAX)
        tick()
        assertNull("another mode", host.last)
        known()
        settings = auto.copy(frameShare = FrameShare.HALF)
        tick()
        assertFalse("60 fps", host.last!!.holdForJumps)
        assertTrue("and it is still known", memory.loadJumps(pkg))
    }

    @Test fun theFloorOfAKnownGameWaitsForACoolGpuAndFrames() {
        memory.setLoadJumps(pkg, true)
        host.game = pkg
        fun held(cpuC: Int?, gpuC: Int?, thermal: Int = 0): Boolean {
            host.tick(Readings(cpuC = cpuC, gpuC = gpuC, thermalStatus = thermal))
            clock += 1_000
            return host.last!!.holdForJumps
        }
        assertFalse("hot in the first second", held(60, 90))
        assertTrue(held(60, 60))
        assertFalse("can't be read, so as hot as the processor", held(90, null))
        assertTrue(held(89, null))
        assertFalse("critical", held(60, 60, thermal = 4))
        io.window = { null }
        assertFalse("no frames", held(60, 60))
    }

    @Test fun theFloorOfAKnownGameLeavesTheEngineAtOnce() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val store = PowerStore(context.getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE))
        val port = FakePort()
        val loop = FakeLoop()
        val engine = PowerEngine(store, port, port.fs, { Readings(cpuC = 60, gpuC = 60) }, loop, FakeWakeLock())
        memory.setLoadJumps(pkg, true)
        AutoRunner(EngineHost(engine), FakeIo(), { store.value }, { rates }, display, memory, { loop.now }).attach()
        engine.start(run = true, screenOn = true)
        loop.runReady()
        port.up(1)
        loop.runReady()
        fun floor() = (engine.desired.value!!.tuning as Tuning.Tuned).gpuHeldAt
        fun known() {
            engine.setGame(pkg)
            loop.advance(1_000)
            loop.runReady()
            assertNotNull(floor())
        }
        known()
        engine.setGame(null)
        loop.runReady()
        assertNull("no game", floor())
        known()
        engine.setScreen(false)
        loop.runReady()
        assertNull("screen off", floor())
        engine.setScreen(true)
        known()
        store.setMode(PowerMode.BALANCED)
        engine.settingsChanged()
        loop.runReady()
        assertNull("another mode", floor())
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

    @Test fun steadySixtySecondSessionThroughScreenRateCutsRefreshBinderReadsBy95Percent() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val displays = context.getSystemService(DisplayManager::class.java)
        ShadowDisplayManager.setSupportedModes(Thor.TOP_DISPLAY, displayMode(0, 60f), displayMode(1, 120f))
        Settings.System.putString(context.contentResolver, PowerPlans.REFRESH_MIN, "120.0")
        Settings.System.putString(context.contentResolver, PowerPlans.REFRESH_PEAK, "120.0")
        shadowOf(Looper.getMainLooper()).idle()

        var refreshReads = 0
        var currentHzReads = 0
        val countingSettings = RefreshReader {
            refreshReads++
            RefreshRates(
                Settings.System.getString(context.contentResolver, PowerPlans.REFRESH_PEAK),
                Settings.System.getString(context.contentResolver, PowerPlans.REFRESH_MIN),
            )
        }
        val countingDisplay = object : MainDisplay {
            override fun modesHz() = displays.getDisplay(Thor.TOP_DISPLAY)?.supportedModes?.map { it.refreshRate }.orEmpty()
            override fun currentHz(): Float? {
                currentHzReads++
                return displays.getDisplay(Thor.TOP_DISPLAY)?.refreshRate
            }
        }

        // BEFORE: AutoRunner reading raw RefreshReader + MainDisplay every REFRESH_MS (3 s) for 60 s (20 intervals).
        var simClock = 0L
        val beforeHost = FakeHost().apply { game = pkg }
        val beforeRunner = AutoRunner(
            beforeHost, FakeIo(), { PowerSettings() }, countingSettings, countingDisplay,
            AutoMemory(InMemoryStorage()), { simClock }, frameGenOn = false,
        ).also { it.attach() }
        repeat(60) {
            beforeHost.tick()
            simClock += 1_000L
        }
        val beforeSets = refreshReads
        val beforeCurrentReads = currentHzReads
        val beforeBinderCalls = refreshReads * 2 + currentHzReads
        assertEquals(120, beforeRunner.status.value!!.target.fps)
        assertEquals(20, beforeSets)
        assertEquals(20, beforeCurrentReads)
        assertEquals(60, beforeBinderCalls)

        // AFTER: AutoRunner wired through ScreenRate.hz() with watch() active for 60 s (20 intervals).
        refreshReads = 0
        currentHzReads = 0
        simClock = 0L
        val screenRate = ScreenRate(context, now = { simClock }, settingsReader = countingSettings, mainDisplay = countingDisplay)
        screenRate.watch(Handler(Looper.getMainLooper())) {}
        try {
            val afterHost = FakeHost().apply { game = pkg }
            val afterRunner = AutoRunner(
                afterHost, FakeIo(), { PowerSettings() }, screenRate.settings, screenRate.display,
                AutoMemory(InMemoryStorage()), { simClock }, frameGenOn = false,
                screenHzReader = screenRate::hz,
            ).also { it.attach() }
            repeat(60) {
                afterHost.tick()
                simClock += 1_000L
            }
            val afterSets = refreshReads
            val afterCurrentReads = currentHzReads
            val afterBinderCalls = refreshReads * 2 + currentHzReads
            assertEquals(120, afterRunner.status.value!!.target.fps)
            assertEquals(1, afterSets)
            assertEquals(1, afterCurrentReads)
            assertEquals(3, afterBinderCalls)
        } finally {
            screenRate.close()
        }
    }

    @Test fun refreshSwitchThroughScreenRateRetargetsAutoRunnerOnTheVeryNextTick() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val displays = context.getSystemService(DisplayManager::class.java)
        ShadowDisplayManager.setSupportedModes(Thor.TOP_DISPLAY, displayMode(0, 60f), displayMode(1, 120f))
        Settings.System.putString(context.contentResolver, PowerPlans.REFRESH_MIN, "120.0")
        Settings.System.putString(context.contentResolver, PowerPlans.REFRESH_PEAK, "120.0")
        shadowOf(Looper.getMainLooper()).idle()

        var simClock = 0L
        val screenRate = ScreenRate(context, now = { simClock })
        screenRate.watch(Handler(Looper.getMainLooper())) {}
        try {
            val simHost = FakeHost().apply { game = pkg }
            val simIo = FakeIo()
            val simRunner = AutoRunner(
                simHost, simIo, { PowerSettings(frameShare = FrameShare.MATCH) },
                screenRate.settings, screenRate.display, AutoMemory(InMemoryStorage()),
                { simClock }, frameGenOn = false, screenHzReader = screenRate::hz,
            ).also { it.attach() }

            // Tick 0 (t = 0): 120 Hz -> 120 fps.
            simHost.tick()
            assertEquals(120, simHost.last!!.frameFps)
            assertEquals(Triple(pkg, 120, 120), simIo.frameCalls.last())

            // ContentObserver fires 120 -> 60 Hz; AutoRunner retargets on the very next tick (t = 1 s, < 3 s).
            Settings.System.putString(context.contentResolver, PowerPlans.REFRESH_MIN, "60.0")
            Settings.System.putString(context.contentResolver, PowerPlans.REFRESH_PEAK, "60.0")
            shadowOf(Looper.getMainLooper()).idle()
            simClock += 1_000L
            simHost.tick()
            assertEquals(60, simHost.last!!.frameFps)
            assertEquals(Triple(pkg, 60, 60), simIo.frameCalls.last())

            // Set up display-driven rate (REFRESH_MIN unset) at 60 Hz and cache it.
            Settings.System.putString(context.contentResolver, PowerPlans.REFRESH_MIN, null)
            shadowOf(displays.getDisplay(Thor.TOP_DISPLAY)).setRefreshRate(60f)
            ShadowDisplayManager.changeDisplay(Thor.TOP_DISPLAY, "w900dp-h420dp")
            shadowOf(Looper.getMainLooper()).idle()
            simClock += 1_000L
            simHost.tick()
            assertEquals(60, simHost.last!!.frameFps)

            // DisplayListener alone fires 60 -> 120 Hz; AutoRunner retargets on the very next tick.
            shadowOf(displays.getDisplay(Thor.TOP_DISPLAY)).setRefreshRate(120f)
            ShadowDisplayManager.changeDisplay(Thor.TOP_DISPLAY, "w832dp-h420dp")
            shadowOf(Looper.getMainLooper()).idle()
            simClock += 1_000L
            simHost.tick()
            assertEquals(120, simHost.last!!.frameFps)
            assertEquals(120, simRunner.status.value!!.target.fps)
            assertEquals(Triple(pkg, 120, 120), simIo.frameCalls.last())
        } finally {
            screenRate.close()
        }
    }

    private fun displayMode(id: Int, hz: Float): Display.Mode = ReflectionHelpers.callConstructor(
        Display.Mode::class.java,
        from(Int::class.javaPrimitiveType, id), from(Int::class.javaPrimitiveType, 1920),
        from(Int::class.javaPrimitiveType, 1080), from(Float::class.javaPrimitiveType, hz),
    )

    /** A game that shows [capped] fps under a frame cap and [free] without one. */
    private fun plays(capped: Double, free: Double) {
        settings = settings.copy(frameShare = FrameShare.HALF)
        io.read = { _, probed ->
            val fps = if (host.outputs.lastOrNull()?.frameFps == null) free else capped
            FrameRead(FrameWindow(fps.toLong(), fps, 0), if (probed) plain else null)
        }
        host.game = pkg
    }

    /** Seconds with and without the cap in the next [n]. */
    private fun capSeconds(n: Int): Pair<Int, Int> {
        var on = 0
        repeat(n) { tick(); if (host.last!!.frameFps != null) on++ }
        return on to n - on
    }

    @Test fun aCapThatHalvesTheGameGoesOffAndIsRememberedForTheNextTime() {
        io.gpuBusy = "30 %"
        plays(capped = 30.0, free = 60.0)
        tick(40)
        assertNull(host.last!!.frameFps)
        assertTrue(runner.status.value!!.capHalves)
        assertFalse("no frame generation", runner.status.value!!.frameGenPaces)
        assertEquals("it stays off", 0 to 600, capSeconds(600))

        host.game = null
        tick()
        host.game = pkg
        tick()
        assertNull("off from the start", host.last!!.frameFps)
    }

    @Test fun aGameThatMakes30ByItselfKeepsItsCapAndIsLookedAtLessAndLess() {
        io.gpuBusy = "30 %"
        plays(capped = 30.0, free = 30.0)
        val (_, off) = capSeconds(3_600)
        assertTrue("looked at for $off s in an hour", off in CapCheck.LOOK_TICKS..60)
        assertEquals(60, host.last!!.frameFps)
        assertFalse(memory.capHalves(pkg, 60))
    }

    @Test fun aGameOnItsTargetOrWithABusyGpuNeverLosesItsCap() {
        io.gpuBusy = "30 %"
        plays(capped = 60.0, free = 120.0)
        assertEquals(300 to 0, capSeconds(300))
        host.game = null
        tick()
        io.gpuBusy = "95 %"
        plays(capped = 30.0, free = 31.0)
        assertEquals(300 to 0, capSeconds(300))
    }

    @Test fun atTheScreensOwnRateTheCapStays() {
        rates = RefreshRates("60.0", "60.0")
        io.gpuBusy = "30 %"
        plays(capped = 30.0, free = 30.0)
        assertEquals(300 to 0, capSeconds(300))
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

    /** SurfaceFlinger cuts the time between two frames off to whole milliseconds: 16.67 counts as 16. */
    @Test fun aSteadyGameShowsTheScreensRateWhileAutoReadsTheSameNumberAsBefore() {
        fun shown(bin: Int, hz: Int, overlay: Boolean = false): Pair<Double, Double> {
            val window = TimeStats.window(mapOf(bin to 60L), TimeStats.lateLimitMs(hz, hz), hz)
            val read = if (overlay) FrameRead(FrameWindow(30, 30.0, 0), null, window) else FrameRead(window)
            val overWire = FrameCodec.parse(Wire.fields(Wire.ok(FrameCodec.fields(read))).drop(1))!!
            val recording = RecordingAutoIo(object : AutoIo by FakeIo() {
                override fun frames(pkg: String, targetFps: Int, refreshHz: Int, probe: Boolean, overlay: String?, gpuSweep: Boolean) = overWire
            })
            val forAuto = recording.frames("game", hz, hz, false, null, false)!!
            return recording.fps("game")!! to (forAuto.overlay ?: forAuto.window).fps
        }
        assertEquals(60.0, shown(16, 60).first, 0.01)
        assertEquals(120.0, shown(8, 120).first, 0.01)
        assertEquals(60.0, shown(16, 120).first, 0.01)
        assertEquals(30.0, shown(33, 60).first, 0.01)
        assertEquals("an overlay's rate", 60.0, shown(16, 60, overlay = true).first, 0.01)
        assertEquals(62.5, shown(16, 60).second, 0.0)
        assertEquals(125.0, shown(8, 120).second, 0.0)
        assertEquals(62.5, shown(16, 60, overlay = true).second, 0.0)
    }
}
