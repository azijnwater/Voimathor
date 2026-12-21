package fi.voima.thor.power.facade

import android.content.Context
import android.service.quicksettings.Tile
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.power.auto.AutoStatus
import fi.voima.thor.power.device.FakeThor
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.engine.Desired
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.PowerStore
import fi.voima.thor.power.store.Priority
import fi.voima.thor.power.store.QuickMenuScope
import fi.voima.thor.dual.HostPanelTiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

class FakeEngine : EngineControl {
    override val desired = MutableStateFlow<Desired?>(null)
    override val problem = MutableStateFlow<String?>(null)
    override val problemDetail = MutableStateFlow<String?>(null)
    val calls = mutableListOf<String>()
    override fun start(run: Boolean, screenOn: Boolean) {
        calls += "start $run $screenOn"
    }
    override fun setRun(run: Boolean) {
        calls += "run $run"
    }
    override fun settingsChanged() {
        calls += "changed"
    }
    override fun onSleepStarted() {
        calls += "sleep"
    }
    override fun onRealWake() {
        calls += "wake"
    }
}

class FakeEnv : PowerEnv {
    var blocked: Blocked? = null
    var grants = Grants()
    var hz: Int? = 120
    override fun blocked() = blocked
    override fun grants() = grants
    override fun screenHz() = hz
    override fun screenOn() = true
}

@RunWith(RobolectricTestRunner::class)
class PowerCoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = PowerStore(context.getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE))
    private val engine = FakeEngine()
    private val env = FakeEnv()
    private val game = MutableStateFlow<String?>(null)
    private val auto = MutableStateFlow<AutoStatus?>(null)
    private val tables = MutableStateFlow<Tables?>(Tables.read(FakeThor.fs()))
    private var firstStarts = 0
    private val core = PowerCore(
        store, engine, env, MutableStateFlow(HelperStatus.Stopped), auto, game, tables,
        MutableStateFlow(PowerSample(fanPercent = 40)), CoroutineScope(Dispatchers.Unconfined), { firstStarts++ },
    )

    private fun <T> StateFlow<T>.await(check: (T) -> Boolean): T = runBlocking { withTimeout(2_000) { first(check) } }

    @Test fun startDoesNothingWhileBlocked() {
        for (b in Blocked.entries) {
            env.blocked = b
            assertFalse(core.start())
        }
        assertTrue(engine.calls.isEmpty())
        assertEquals(0, firstStarts)
        core.setMode(PowerMode.MAX)
        assertEquals(PowerMode.MAX, store.value.mode)
        assertTrue(engine.calls.isEmpty())
        assertEquals(Blocked.SETUP, core.state.await { it.blocked == Blocked.SETUP }.blocked)
    }

    @Test fun startIsSafeToRepeatAndStopsWhenBlockedLater() {
        assertTrue(core.start())
        assertTrue(core.start())
        assertEquals(listOf("start true true", "run true"), engine.calls)
        assertEquals(1, firstStarts)
        env.blocked = Blocked.STANDALONE
        assertFalse(core.start())
        assertEquals("run false", engine.calls.last())
        engine.calls.clear()
        core.setMode(PowerMode.MAX)
        assertTrue(engine.calls.isEmpty())
    }

    @Test fun settersReachTheStoreAndNudgeTheEngine() {
        core.start()
        engine.calls.clear()
        core.setMode(PowerMode.BALANCED)
        core.setFrameShare(FrameShare.HALF)
        core.setFanMode(FanMode.PERFORMANCE)
        core.setLowerClocksAsleep(true)
        assertEquals(PowerMode.BALANCED, store.value.mode)
        assertEquals(FrameShare.HALF, store.value.frameShare)
        assertEquals(FanMode.PERFORMANCE, store.value.fanMode)
        assertTrue(store.value.lowerClocksAsleep)
        assertEquals(List(4) { "changed" }, engine.calls)
        core.setManage(false)
        assertFalse(store.value.manage)
        assertEquals("run false", engine.calls.last())
        core.onSleepStarted()
        core.onRealWake()
        assertEquals(listOf("sleep", "wake"), engine.calls.takeLast(2))
    }

    @Test fun customLimitsSnapToTheTables() {
        core.setCustomCpu(7, 3_000_000)
        core.setCustomGpu(500_000)
        assertEquals(mapOf(7 to 3_014_400), store.value.customLimits.cpuKhz)
        assertEquals(492_000, store.value.customLimits.gpuKhz)
        val setup = core.createSetup(" Quiet ", Limits(mapOf(0 to 1_000_000), 300_000))
        assertEquals("Quiet", setup.name)
        assertEquals(mapOf(0 to 1_094_400), setup.cpuKhz)
        assertEquals(295_000, setup.gpuKhz)
    }

    @Test fun setupsApplySelectAndDelete() {
        val a = core.createSetup("A", Limits())
        core.createSetup("B", Limits())
        core.applySetup(a.id)
        assertEquals(PowerMode.CUSTOM, store.value.mode)
        assertEquals(a.id, store.value.selectedSetup)
        core.updateSetup(a.copy(name = "A2"))
        assertEquals("A2", store.value.setups.first().name)
        core.applyLimits()
        assertNull(store.value.selectedSetup)
        core.deleteSetup(a.id)
        assertEquals(listOf("B"), store.value.setups.map { it.name })
        core.deleteAllSetups()
        assertTrue(store.value.setups.isEmpty())
    }

    @Test fun perGameSaveAndRemove() {
        core.saveGame(GameSettings("com.g", mode = GameMode.Of(PowerMode.MAX)))
        assertEquals(GameMode.Of(PowerMode.MAX), store.value.games["com.g"]?.mode)
        core.removeGame("com.g")
        assertTrue(store.value.games.isEmpty())
    }

    @Test fun overlayWaitsForBothGrantsAcrossResumes() {
        assertEquals(Grant.USAGE_ACCESS, core.setOverlay(true))
        assertFalse(store.value.overlay)
        env.grants = Grants(usageAccess = true)
        assertEquals(Grant.OVERLAY, core.onResume())
        assertFalse(store.value.overlay)
        env.grants = Grants(usageAccess = true, overlay = true)
        assertNull(core.onResume())
        assertTrue(store.value.overlay)
        assertNull(core.onResume())
    }

    @Test fun comingBackWithoutTheGrantDropsTheRequest() {
        assertEquals(Grant.USAGE_ACCESS, core.setPerGame(true))
        assertNull(core.onResume())
        env.grants = Grants(usageAccess = true)
        assertNull(core.onResume())
        assertFalse(store.value.perGame)
        assertNull(core.setPerGame(true))
        assertTrue(store.value.perGame)
    }

    @Test fun stateShowsTheGameAndWhatIsInEffect() {
        store.setPerGame(true)
        store.saveGame(GameSettings("com.g", mode = GameMode.Stock, share = FrameShare.HALF))
        game.value = "com.g"
        val st = core.state.await { it.game == "com.g" }
        assertEquals(GameMode.Stock, st.modeInEffect)
        assertEquals(60, st.frameTarget.fps)
        assertEquals(listOf(120, 60, 40, 30), st.offers.map { it.fps })
        assertEquals(40, st.fanPercent)
        assertEquals(3, st.tables?.policies?.size)
    }

    @Test fun tileAndDebugLines() {
        env.blocked = null
        core.start()
        val st = core.state.await { it.blocked == null }
        assertEquals("Auto 120 fps", PowerTile.subtitle(st))
        assertEquals(Tile.STATE_ACTIVE, PowerTile.tileState(st))
        assertEquals(
            "profile: expected AUTO, MAX, BALANCED, SAVER or CUSTOM, got FAST",
            PowerDebug.profile(core, "FAST"),
        )
        assertTrue(PowerDebug.profile(core, "saver").startsWith("mode=BATTERY_SAVER "))
        assertEquals("Battery saver", PowerTile.subtitle(core.state.await { it.settings.mode == PowerMode.BATTERY_SAVER }))
        core.setManage(false)
        val off = core.state.await { !it.settings.manage }
        assertEquals("Off", PowerTile.subtitle(off))
        assertEquals(Tile.STATE_INACTIVE, PowerTile.tileState(off))
    }

    @Test fun tileCyclesTheFiveModes() {
        val seen = generateSequence(PowerMode.AUTO) { PowerTile.next(it) }.take(6).toList()
        assertEquals(
            listOf(PowerMode.AUTO, PowerMode.MAX, PowerMode.BALANCED, PowerMode.BATTERY_SAVER, PowerMode.CUSTOM, PowerMode.AUTO),
            seen,
        )
    }

    @Test fun panelDelegateMapsBothWays() {
        val vendor = MutableStateFlow<Int?>(5)
        val panel = PanelDelegate(core, vendor, CoroutineScope(Dispatchers.Unconfined))
        assertEquals(listOf(1, 2, 0, 3, 4), panel.performanceOptions.map { it.id })
        assertEquals(PanelIds.AUTO, panel.performanceMode.value)
        assertEquals(5, panel.fanMode.value)
        vendor.value = 1
        assertEquals(1, panel.fanMode.await { it == 1 })

        mapOf(2 to PowerMode.MAX, 0 to PowerMode.BALANCED, 3 to PowerMode.BATTERY_SAVER, 4 to PowerMode.CUSTOM, 1 to PowerMode.AUTO)
            .forEach { (id, mode) ->
                panel.setPerformanceMode(id)
                assertEquals(mode, store.value.mode)
                assertEquals(id, panel.performanceMode.await { it == id })
            }
        panel.setPerformanceMode(9)
        assertEquals(PowerMode.AUTO, store.value.mode)

        panel.setFanMode(0)
        assertEquals(FanMode.OFF, store.value.fanMode)
        assertEquals(0, panel.fanMode.await { it == 0 })
        panel.setFanMode(4)
        assertEquals(FanMode.AUTO, store.value.fanMode)
        panel.setFanMode(8)
        assertEquals(FanMode.BALANCED, store.value.fanMode)
        assertEquals(
            listOf("Auto", "Performance", "Balanced", "Quiet", "Fixed speed", "Thor's own", "Off"),
            panel.fanOptions.map { it.label },
        )
        panel.setCustomFanSpeed(65)
        assertEquals(FanMode.CUSTOM, store.value.fanMode)
        assertTrue(store.value.fanSliderOn)
        assertEquals(65, panel.fanSpeed.await { it == 65 })
        assertEquals(6, panel.fanMode.await { it == 6 })
        // Picking Custom on the panel runs the speed its slider shows, not the curve.
        panel.setFanMode(4)
        panel.setFanMode(6)
        assertEquals(FanMode.CUSTOM, store.value.fanMode)
        assertTrue(store.value.fanSliderOn)
        assertEquals(65, store.value.fanSlider)

        panel.install()
        assertTrue(fi.voima.thor.panel.host.PowerPanelContract.delegate === panel)
        panel.uninstall()
        assertNull(fi.voima.thor.panel.host.PowerPanelContract.delegate)
    }

    private fun owner() {
        store.setQuickMenuScope(QuickMenuScope.THIS_GAME)
        store.setPerGame(true)
        store.setMode(PowerMode.BALANCED)
        store.setFrameShare(FrameShare.MATCH)
        store.saveGame(GameSettings("com.g", mode = GameMode.Of(PowerMode.AUTO), share = FrameShare.THIRD, priority = Priority.SMOOTH))
    }

    @Test fun panelShowsTheGameInFrontsOwnModeAndTarget() {
        owner()
        val panel = PanelDelegate(core, MutableStateFlow(null), CoroutineScope(Dispatchers.Unconfined))
        assertEquals(PanelIds.BALANCED, panel.performanceMode.value)
        HostPanelTiles.fpsTile(core.state.value).let { assertEquals(Triple(FrameShare.MATCH, 120, false), Triple(it.share, it.fps, it.auto)) }

        game.value = "com.g"
        assertEquals(PanelIds.AUTO, panel.performanceMode.await { it == PanelIds.AUTO })
        HostPanelTiles.fpsTile(core.state.await { it.game == "com.g" }).let {
            assertEquals(Triple(FrameShare.THIRD, 40, true), Triple(it.share, it.fps, it.auto))
        }

        store.saveGame(GameSettings("com.g", mode = GameMode.Stock))
        assertEquals(PanelIds.NONE, panel.performanceMode.await { it == PanelIds.NONE })
        // A game without its own entry shows the globals.
        game.value = "com.other"
        assertEquals(PanelIds.BALANCED, panel.performanceMode.await { it == PanelIds.BALANCED })
    }

    @Test fun panelChangesInThisGameScopeLandInTheGamesEntry() {
        owner()
        store.setPerGame(false)
        env.grants = Grants(usageAccess = true)
        game.value = "com.g"
        val panel = PanelDelegate(core, MutableStateFlow(null), CoroutineScope(Dispatchers.Unconfined))
        core.state.await { it.game == "com.g" }
        panel.setPerformanceMode(PanelIds.MAX)
        val g = store.value.games.getValue("com.g")
        assertEquals(GameMode.Of(PowerMode.MAX), g.mode)
        assertEquals(Priority.SMOOTH, g.priority)
        assertTrue(store.value.perGame)
        assertEquals(PowerMode.BALANCED, store.value.mode)
        assertEquals(PanelIds.MAX, panel.performanceMode.await { it == PanelIds.MAX })

        panel.setPerformanceMode(PanelIds.AUTO)
        // A pick from the FPS tile's menu lands in the game's own entry too.
        val tile = HostPanelTiles.fpsTile(core.state.await { it.modeInEffect == GameMode.Of(PowerMode.AUTO) })
        assertEquals(FrameShare.THIRD, tile.running)
        val pick = tile.offers.single { it.fps == 30 }
        fi.voima.thor.power.overlay.QuickMenu.shareWrites(store.value, "com.g", pick.share)
            .forEach(fi.voima.thor.power.overlay.PowerOverlays.writesTo(core)::apply)
        assertEquals(FrameShare.QUARTER, store.value.games.getValue("com.g").share)
        assertEquals(FrameShare.MATCH, store.value.frameShare)
    }

    @Test fun panelChangesInAllGamesScopeLandInTheGlobals() {
        owner()
        store.setQuickMenuScope(QuickMenuScope.ALL_GAMES)
        game.value = "com.g"
        val panel = PanelDelegate(core, MutableStateFlow(null), CoroutineScope(Dispatchers.Unconfined))
        core.state.await { it.game == "com.g" }
        assertEquals(PanelIds.BALANCED, panel.performanceMode.value)
        panel.setPerformanceMode(PanelIds.MAX)
        assertEquals(PowerMode.MAX, store.value.mode)
        assertEquals(GameMode.Of(PowerMode.AUTO), store.value.games.getValue("com.g").mode)
        assertEquals(PanelIds.MAX, panel.performanceMode.await { it == PanelIds.MAX })
    }

    @Test fun panelWithNoGameInFrontWritesTheGlobalsInThisGameScope() {
        owner()
        val panel = PanelDelegate(core, MutableStateFlow(null), CoroutineScope(Dispatchers.Unconfined))
        panel.setPerformanceMode(PanelIds.SAVER)
        assertEquals(PowerMode.BATTERY_SAVER, store.value.mode)
        assertEquals(GameMode.Of(PowerMode.AUTO), store.value.games.getValue("com.g").mode)
    }

    @Test fun gate() {
        assertEquals(Blocked.NOT_THOR, PowerGate.check(thor = false, standalone = true, setupDone = false))
        assertEquals(Blocked.STANDALONE, PowerGate.check(thor = true, standalone = true, setupDone = false))
        assertEquals(Blocked.SETUP, PowerGate.check(thor = true, standalone = false, setupDone = false))
        assertNull(PowerGate.check(thor = true, standalone = false, setupDone = true))
    }
}
