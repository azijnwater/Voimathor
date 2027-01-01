package fi.voima.thor.power.facade

import android.content.Context
import android.service.quicksettings.Tile
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.ThorModel
import fi.voima.thor.power.auto.AutoStatus
import fi.voima.thor.power.auto.FrameGen
import fi.voima.thor.power.auto.FrameTarget
import fi.voima.thor.power.device.FakeThor
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.FrameGenSource
import fi.voima.thor.power.device.Limits
import fi.voima.thor.panel.host.PanelGameScope
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.engine.Desired
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.store.PowerStore
import fi.voima.thor.power.store.Priority
import fi.voima.thor.dual.HostPanelTiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
    var screenHzCalls = 0
    override fun blocked() = blocked
    override fun grants() = grants
    override fun screenHz(): Int? {
        screenHzCalls++
        return hz
    }
    var screenOn = true
    override fun screenOn() = screenOn
}

@RunWith(RobolectricTestRunner::class)
class PowerCoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = PowerStore(context.getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE))
    private val engine = FakeEngine()
    private val env = FakeEnv()
    private val game = MutableStateFlow<String?>(null)
    private val helper = MutableStateFlow<HelperStatus>(HelperStatus.Stopped)
    private val auto = MutableStateFlow<AutoStatus?>(null)
    private val tables = MutableStateFlow<Tables?>(Tables.read(FakeThor.fs()))
    private var firstStarts = 0
    private val core = PowerCore(
        store, engine, env, helper, auto, game, tables,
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

    @Test fun aFanLeftBehindGoesBackWhileAnotherPowerAppIsInstalled() {
        store.editLedger { it.fan(5) }
        env.blocked = Blocked.LITE
        core.start()
        assertTrue("nothing on a Thor Lite", engine.calls.isEmpty())
        env.blocked = Blocked.STANDALONE
        assertFalse(core.start())
        assertEquals(listOf("start false true"), engine.calls)
        assertEquals(0, firstStarts)
        env.blocked = null
        assertTrue(core.start())
        assertEquals("start true true", engine.calls.last())
    }

    @Test fun aResetKeepsAFanThatIsStillLeftBehind() {
        env.blocked = Blocked.STANDALONE
        store.editLedger { it.fan(5) }
        core.reset()
        assertTrue(store.ledger.fanDriven)
        assertEquals(5, store.ledger.fanBefore)
    }

    @Test fun aWakeWhileBlockedStillEndsTheSleepClocks() {
        core.start()
        core.onSleepStarted()
        env.blocked = Blocked.STANDALONE
        core.start()
        core.onRealWake()
        assertEquals(listOf("sleep", "run false", "wake"), engine.calls.takeLast(3))
    }

    @Test fun aTargetPickedWhileBlockedIsNotMovedLater() {
        val prefs = context.getSharedPreferences("old-targets", Context.MODE_PRIVATE)
        prefs.edit().putString("frame_share", "MATCH").commit()
        val old = PowerStore(prefs)
        val core = PowerCore(
            old, engine, env, helper, auto, game, tables, MutableStateFlow(PowerSample()), CoroutineScope(Dispatchers.Unconfined),
        )
        env.hz = 60
        env.blocked = Blocked.STANDALONE
        assertFalse(core.start())
        assertEquals("the 60 fps it ran at", FrameShare.HALF, old.value.frameShare)
        core.setFrameShare(FrameShare.QUARTER)
        core.setFrameShare(FrameShare.HALF)
        env.blocked = null
        assertTrue(core.start())
        assertEquals(FrameShare.HALF, old.value.frameShare)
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
        assertEquals("the screen can't show more", "Auto 60 fps", PowerTile.subtitle(st.copy(screenHz = 60)))
        assertEquals(
            "profile: expected AUTO, MAX, BALANCED, SAVER, SMALL, MEDIUM, LARGE or CUSTOM, got FAST",
            PowerDebug.profile(core, "FAST"),
        )
        assertTrue(PowerDebug.profile(core, "saver").startsWith("mode=BATTERY_SAVER "))
        assertEquals("Battery saver", PowerTile.subtitle(core.state.await { it.settings.mode == PowerMode.BATTERY_SAVER }))
        core.setManage(false)
        val off = core.state.await { !it.settings.manage }
        assertEquals("Off", PowerTile.subtitle(off))
        assertEquals(Tile.STATE_INACTIVE, PowerTile.tileState(off))
    }

    @Test fun aMeasurementIsRefusedWithTheScreenOff() {
        assertTrue(PowerDebug.lab(core, "60 QUIET").startsWith("lab=60 "))
        env.screenOn = false
        assertEquals("lab: the screen is off", PowerDebug.lab(core, "60 QUIET"))
        assertTrue("ending one always works", PowerDebug.lab(core, "off").startsWith("lab=off "))
    }

    @Test fun theUnderclocksShowOnlyOnceThePlayerPicksThem() {
        fun panel(s: PowerSettings) = PanelDelegate.visiblePowerModes(s, null)
        val plain = PowerSettings()
        assertEquals(listOf(PowerMode.AUTO, PowerMode.BATTERY_SAVER, PowerMode.BALANCED, PowerMode.MAX), panel(plain))
        val picked = plain.copy(modesShown = setOf(PowerMode.AUTO, PowerMode.UNDERCLOCK_LARGE, PowerMode.UNDERCLOCK_SMALL)).normalized()
        assertEquals(listOf(PowerMode.AUTO, PowerMode.UNDERCLOCK_SMALL, PowerMode.UNDERCLOCK_LARGE), panel(picked))
        assertEquals("the one in use never hides", true, PowerMode.MAX in panel(picked.copy(mode = PowerMode.MAX)))
        assertEquals("one always stays", PowerMode.PLAIN, plain.copy(modesShown = emptySet()).normalized().modesShown)
        PowerMode.PICKABLE.forEach { assertEquals(it, PanelIds.mode(PanelIds.modeId(it))) }
        assertEquals(PanelDelegate.OPTIONS.map { it.id }.toSet(), PowerMode.entries.map(PanelIds::modeId).toSet())
    }

    @Test fun tileCyclesTheModesThatShow() {
        val s = PowerSettings()
        val seen = generateSequence(PowerMode.AUTO) { PowerTile.next(s.copy(mode = it)) }.take(6).toList()
        assertEquals(
            listOf(PowerMode.AUTO, PowerMode.BATTERY_SAVER, PowerMode.BALANCED, PowerMode.MAX, PowerMode.CUSTOM, PowerMode.AUTO),
            seen,
        )
    }

    @Test fun panelDelegateMapsBothWays() {
        val vendor = MutableStateFlow<Int?>(5)
        val panel = PanelDelegate(core, vendor, CoroutineScope(Dispatchers.Unconfined))
        assertEquals(listOf(1, 3, 0, 2), panel.performanceOptions.map { it.id })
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

        panel.setCustomFanSpeed(0, temporary = false)
        assertEquals(FanMode.OFF, store.value.fanMode)
        assertEquals(0, panel.fanMode.await { it == 0 })
        panel.setFanMode(4)
        assertEquals(FanMode.AUTO, store.value.fanMode)
        panel.setFanMode(8)
        assertEquals(FanMode.BALANCED, store.value.fanMode)
        assertEquals(
            listOf("Auto", "Quiet", "Balanced", "Performance", "Thor's own"),
            panel.fanOptionsFlow.await { it.size == 5 }.map { it.label },
        )
        // Hiding Thor's own removes it while another mode is active, but keeps it while in effect.
        core.setShowThorsOwnFan(false)
        assertEquals(
            listOf("Auto", "Quiet", "Balanced", "Performance"),
            panel.fanOptionsFlow.await { it.size == 4 }.map { it.label },
        )
        panel.setFanMode(FanMode.STOCK.value)
        assertEquals(
            listOf("Auto", "Quiet", "Balanced", "Performance", "Thor's own"),
            panel.fanOptionsFlow.await { it.size == 5 }.map { it.label },
        )
        core.setShowThorsOwnFan(true)
        panel.setCustomFanSpeed(65, temporary = false)
        assertEquals(FanMode.CUSTOM, store.value.fanMode)
        assertTrue(store.value.fanSliderOn)
        assertTrue(store.value.fanSliderUsed)
        assertEquals(65, panel.fanSpeed.await { it == 65 })
        assertEquals(6, panel.fanMode.await { it == 6 })
        assertEquals(
            listOf("Auto", "Quiet", "Balanced", "Performance", "Custom", "Thor's own"),
            panel.fanOptionsFlow.await { it.size == 6 }.map { it.label },
        )
        // Picking Custom on the panel runs the speed its slider shows, not the curve.
        panel.setFanMode(4)
        panel.setFanMode(6)
        assertEquals(FanMode.CUSTOM, store.value.fanMode)
        assertTrue(store.value.fanSliderOn)
        assertEquals(65, store.value.fanSlider)

        assertEquals(
            listOf("Auto", "Battery saver", "Balanced", "Max"),
            panel.performanceOptionsFlow.await { it.size == 4 }.map { it.label },
        )
        core.setCustomGpu(500_000)
        assertEquals(
            listOf("Auto", "Battery saver", "Balanced", "Max", "Custom"),
            panel.performanceOptionsFlow.await { it.size == 5 }.map { it.label },
        )
        panel.install()
        assertTrue(fi.voima.thor.panel.host.PowerPanelContract.delegate === panel)
        panel.uninstall()
        assertNull(fi.voima.thor.panel.host.PowerPanelContract.delegate)
    }

    @Test fun panelUninstallCancelsCollectorsAndVendorObserver() {
        val parent = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        var active = 0
        val vendor = callbackFlow<Int?> {
            active++
            trySend(4)
            awaitClose { active-- }
        }
        val panel = PanelDelegate(core, vendor, parent)
        assertEquals(1, active)
        panel.install()
        panel.uninstall()
        assertEquals("uninstall must cancel vendor flow and its ContentObserver", 0, active)
        // Parent scope remains alive for future delegates.
        val next = PanelDelegate(core, vendor, parent)
        assertEquals(1, active)
        next.uninstall()
        assertEquals(0, active)
    }

    private fun owner() {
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

    @Test fun panelChangesDuringAGameLandInTheGamesEntryWhenPerGameIsOn() {
        owner()
        store.setPerGame(true)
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

    @Test fun panelChangesDuringAGameWithPerGameOffChangeGlobalsAndStayOff() {
        owner()
        store.setPerGame(false)
        store.setFanMode(FanMode.QUIET)
        env.grants = Grants(usageAccess = true)
        val savedBefore = store.value.games.getValue("com.g")
        game.value = "com.g"
        val panel = PanelDelegate(core, MutableStateFlow(null), CoroutineScope(Dispatchers.Unconfined))
        core.state.await { it.game == "com.g" }

        assertNull("no This game note when per-game is off", panel.gameScope.value)
        assertEquals(PanelIds.BALANCED, panel.performanceMode.value)
        assertEquals(FanMode.QUIET.value, panel.fanMode.value)

        panel.setPerformanceMode(PanelIds.MAX)
        assertFalse(store.value.perGame)
        assertEquals(PowerMode.MAX, store.value.mode)
        assertEquals(savedBefore, store.value.games.getValue("com.g"))

        panel.setFanMode(FanMode.PERFORMANCE.value)
        assertFalse(store.value.perGame)
        assertEquals(FanMode.PERFORMANCE, store.value.fanMode)
        assertEquals(savedBefore, store.value.games.getValue("com.g"))

        panel.setCustomFanSpeed(45, temporary = false)
        assertFalse(store.value.perGame)
        assertEquals(FanMode.CUSTOM, store.value.fanMode)
        assertEquals(45, store.value.fanSlider)
        assertEquals(savedBefore, store.value.games.getValue("com.g"))

        val fps = HostPanelTiles.fpsTile(core.state.value)
        assertNull("no Use global row when per-game is off", fps.general)
        fi.voima.thor.power.overlay.QuickMenu.shareWrites(store.value, "com.g", FrameShare.HALF)
            .forEach(fi.voima.thor.power.overlay.PowerOverlays.writesTo(core)::apply)
        assertFalse(store.value.perGame)
        assertEquals(FrameShare.HALF, store.value.frameShare)
        assertEquals(savedBefore, store.value.games.getValue("com.g"))
    }

    @Test fun panelAlwaysShowsUseGlobalInAGameWhenPerGameIsOn() {
        owner()
        store.setFanMode(FanMode.QUIET)
        val panel = PanelDelegate(core, MutableStateFlow(null), CoroutineScope(Dispatchers.Unconfined))
        assertNull("no game, no note", panel.gameScope.value)
        game.value = "com.other"
        val plain = panel.gameScope.await { it != null }!!
        assertEquals("Use global (Balanced)", plain.generalMode?.label)
        assertEquals("Use global (Quiet)", plain.generalFan?.label)
        assertTrue(plain.modeUsesGlobal)
        assertTrue(plain.fanUsesGlobal)
        val fpsPlain = HostPanelTiles.fpsTile(core.state.value)
        assertEquals(120, fpsPlain.general)
        assertTrue(fpsPlain.usesGlobal)

        panel.setPerformanceMode(PanelIds.MAX)
        val picked = panel.gameScope.await { it != null && !it.modeUsesGlobal }!!
        assertEquals("Use global (Balanced)", picked.generalMode?.label)
        assertTrue(picked.fanUsesGlobal)
        panel.setPerformanceMode(PanelGameScope.GENERAL)
        assertEquals(PanelIds.BALANCED, panel.performanceMode.await { it == PanelIds.BALANCED })
        assertTrue(panel.gameScope.await { it?.modeUsesGlobal == true }!!.modeUsesGlobal)
        assertFalse("nothing left of its own, so no entry", "com.other" in store.value.games)
        assertEquals(PowerMode.BALANCED, store.value.mode)
    }

    @Test fun theFanOnThePanelIsTheGamesOwnAndLeavingBringsTheGeneralOneBack() {
        owner()
        store.setFanMode(FanMode.QUIET)
        store.saveGame(store.value.games.getValue("com.g").copy(fan = FanMode.AUTO))
        val panel = PanelDelegate(core, MutableStateFlow(null), CoroutineScope(Dispatchers.Unconfined))
        assertEquals(FanMode.QUIET.value, panel.fanMode.value)
        game.value = "com.g"
        assertEquals(FanMode.AUTO.value, panel.fanMode.await { it == FanMode.AUTO.value })
        assertEquals("Use global (Quiet)", panel.gameScope.await { it?.generalFan != null }!!.generalFan!!.label)

        panel.setFanMode(FanMode.PERFORMANCE.value)
        assertEquals(FanMode.PERFORMANCE.value, panel.fanMode.await { it == FanMode.PERFORMANCE.value })
        assertEquals(FanMode.PERFORMANCE, store.value.games.getValue("com.g").fan)
        assertEquals("never from inside a game", FanMode.QUIET, store.value.fanMode)

        // The slider: a drag's steps count at once and only the last one is saved.
        panel.setCustomFanSpeed(40, temporary = true)
        panel.setCustomFanSpeed(45, temporary = false)
        assertEquals(45, panel.fanSpeed.await { it == 45 })
        assertFalse(panel.fanCurveActive.value)
        assertEquals(45 to 50, store.value.games.getValue("com.g").fanSpeed to store.value.fanSlider)

        game.value = null
        assertEquals(FanMode.QUIET.value, panel.fanMode.await { it == FanMode.QUIET.value })
        assertEquals(50, panel.fanSpeed.await { it == 50 })
        game.value = "com.g"
        assertEquals("back the next time", 45, panel.fanSpeed.await { it == 45 })
        panel.setFanMode(PanelGameScope.GENERAL)
        assertEquals(FanMode.QUIET.value, panel.fanMode.await { it == FanMode.QUIET.value })
        assertNull(store.value.games.getValue("com.g").fanSpeed)
        assertEquals("the rest of the game's own stays", Priority.SMOOTH, store.value.games.getValue("com.g").priority)
    }

    @Test fun panelWithNoGameInFrontWritesTheGlobals() {
        owner()
        val panel = PanelDelegate(core, MutableStateFlow(null), CoroutineScope(Dispatchers.Unconfined))
        panel.setPerformanceMode(PanelIds.SAVER)
        assertEquals(PowerMode.BATTERY_SAVER, store.value.mode)
        assertEquals(GameMode.Of(PowerMode.AUTO), store.value.games.getValue("com.g").mode)
    }

    @Test fun gate() {
        assertEquals(Blocked.NOT_THOR, PowerGate.check(model = null, standalone = true, setupDone = false))
        assertEquals(Blocked.STANDALONE, PowerGate.check(model = ThorModel.THOR, standalone = true, setupDone = false))
        assertEquals(Blocked.SETUP, PowerGate.check(model = ThorModel.THOR, standalone = false, setupDone = false))
        assertNull(PowerGate.check(model = ThorModel.THOR, standalone = false, setupDone = true))
        assertEquals(Blocked.LITE, PowerGate.check(model = ThorModel.LITE, standalone = false, setupDone = true))
    }

    @Test fun steadyFrameGenSubIntegerJitterDoesNotReemitPowerState() {
        val target = FrameTarget.resolve(FrameShare.HALF, 120)
        fun status(realFps: Double, outputFps: Double = 60.0, shownFps: Double = outputFps, gpuLevel: Int = 3) =
            AutoStatus(
                pkg = "com.g",
                key = "com.g",
                target = target,
                gpuLevel = gpuLevel,
                gpuMhz = 500,
                parked = false,
                cooling = false,
                notRendering = false,
                frameGen = FrameGen(2, realFps, outputFps, FrameGenSource.GAME_LAYER, shownFps = shownFps),
                capLifted = true,
            )

        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        var emissions = 0
        val job = scope.launch { core.state.collect { emissions++ } }
        try {
            // Initial frame-gen activation emits once.
            val beforeStartEmissions = emissions
            val beforeStartHz = env.screenHzCalls
            auto.value = status(realFps = 30.0, outputFps = 60.0)
            assertEquals(beforeStartEmissions + 1, emissions)
            assertEquals(beforeStartHz + 1, env.screenHzCalls)

            // 19 ticks of sub-integer FPS jitter around 30/60 must not re-compose PowerState or re-query screenHz.
            val steadyEmissions = emissions
            val steadyHz = env.screenHzCalls
            for (i in 1..19) {
                val delta = ((i % 7) - 3) * 0.1 // -0.3 .. +0.3, all round to 30 / 60
                auto.value = status(realFps = 30.0 + delta, outputFps = 60.0 + delta)
            }
            assertEquals(steadyEmissions, emissions)
            assertEquals(steadyHz, env.screenHzCalls)

            // A real integer change in realFps or gpuLevel emits immediately.
            auto.value = status(realFps = 28.0, outputFps = 60.0)
            assertEquals(steadyEmissions + 1, emissions)
            assertEquals(28, core.state.value.auto?.frameGen?.realFps?.toInt())

            auto.value = status(realFps = 28.0, outputFps = 60.0, gpuLevel = 4)
            assertEquals(steadyEmissions + 2, emissions)
            assertEquals(4, core.state.value.auto?.gpuLevel)

            // Non-finite FPS does not throw.
            auto.value = status(realFps = Double.NaN, outputFps = 60.0)
            assertEquals(steadyEmissions + 3, emissions)
        } finally {
            job.cancel()
        }
    }

    @Test fun stateFollowsThePowerLimitWhileTheGpuLevelStays() {
        val held = AutoStatus(
            "com.g", "com.g", FrameTarget.resolve(FrameShare.HALF, 120), 3, 500,
            parked = false, cooling = false, notRendering = false, powerLimited = true,
        )
        // One collector throughout: a new one could compose the state afresh and hide a missed change.
        val job = CoroutineScope(Dispatchers.Unconfined + SupervisorJob()).launch { core.state.collect {} }
        try {
            auto.value = held
            assertEquals(true, core.state.value.auto?.powerLimited)
            auto.value = held.copy(powerLimited = false)
            assertEquals(false, core.state.value.auto?.powerLimited)
        } finally {
            job.cancel()
        }
    }

    @Test fun mergeTablesPreservesGpuAndPoliciesAcrossPartialRereads() {
        val full = Tables.read(FakeThor.fs())
        assertTrue(full.policies.isNotEmpty())
        assertTrue(full.gpu != null)

        // A transient re-read with the same policy count but missing GPU table must keep the prior GPU table.
        val missingGpu = full.copy(gpu = null)
        val merged1 = PowerHost.mergeTables(full, missingGpu)
        assertEquals(full.gpu, merged1.gpu)
        assertEquals(full.policies, merged1.policies)

        // A re-read with fewer policies but a newly discovered GPU table keeps both.
        val partialStart = Tables(full.policies, gpu = null, possible = full.possible)
        val lateGpuOnly = Tables(full.policies.take(1), gpu = full.gpu, possible = emptyList())
        val merged2 = PowerHost.mergeTables(partialStart, lateGpuOnly)
        assertEquals(full.policies, merged2.policies)
        assertEquals(full.gpu, merged2.gpu)
        assertEquals(full.possible, merged2.possible)
    }

    @Test fun replaceSettingsClearsPendingGrantRequest() {
        assertEquals(Grant.USAGE_ACCESS, core.setOverlay(true))
        assertFalse(store.value.overlay)

        // Importing settings with overlay=false clears the pending grant request.
        core.replaceSettings(store.value.copy(overlay = false))
        env.grants = Grants(usageAccess = true, overlay = true)
        assertNull(core.onResume())
        assertFalse("onResume must not flip overlay on after replaceSettings", store.value.overlay)
    }

    @Test fun openingVoimathorAsksForAHelperThatGaveUp() {
        assertTrue(core.start())
        core.onResume()
        assertFalse("nothing to do while it isn't down", "changed" in engine.calls)
        helper.value = HelperStatus.NotRunning("Root helper is not running")
        core.state.await { it.helper is HelperStatus.NotRunning }
        core.onResume()
        assertTrue("changed" in engine.calls)
    }
}
