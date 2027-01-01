package fi.voima.thor.power.engine

import fi.voima.thor.power.device.CustomGovernor
import fi.voima.thor.power.device.FakeThor
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.ModeCaps
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.store.FanPoint
import fi.voima.thor.power.store.FanStyle
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.store.SavedSetup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesiredTest {
    private val tables = Tables.read(FakeThor.fs())
    private val tops = mapOf(0 to FakeThor.SMALL.last(), 3 to FakeThor.MID.last(), 7 to FakeThor.BIG.last())
    private val walt = mapOf(0 to "walt", 3 to "walt", 7 to "walt")
    private val game = "com.studio.game"

    private fun want(s: PowerSettings, game: String? = null, auto: AutoOutput? = null, asleep: Boolean = false) =
        desire(PowerInputs(s.normalized(), run = true, game = game, auto = auto, asleep = asleep), tables)!!

    @Test fun notRunningWantsNothing() {
        assertNull(desire(PowerInputs(PowerSettings(), run = false), tables))
    }

    @Test fun autoWithoutAGameHasNoCapsWaltAndNoFrameCap() {
        val d = want(PowerSettings(mode = PowerMode.AUTO))
        assertEquals(Tuning.Tuned(tops, walt, 0), d.tuning)
        assertEquals(emptyMap<String, Int>(), d.frameCaps)
        assertEquals(Source.GLOBAL, d.source)
    }

    @Test fun autoSessionSetsGpuParkAndFrameCap() {
        val d = want(PowerSettings(), game, AutoOutput(game, 4, parkBig = true, frameFps = 60))
        assertEquals(Tuning.Tuned(tops, walt, 4, setOf(7)), d.tuning)
        assertEquals(mapOf(game to 60), d.frameCaps)
    }

    @Test fun aGameThatFallsShortKeepsTheGpuAtAynsFloor() {
        fun held(level: Int, hold: Boolean) = (want(PowerSettings(), game, AutoOutput(game, level, false, 60, hold)).tuning as Tuning.Tuned).gpuHeldAt
        val floor = tables.gpu!!.level(550_000)
        assertEquals(floor, held(0, hold = true))
        assertEquals("never above what Auto allows", 4, held(4, hold = true))
        assertEquals(null, held(0, hold = false))
    }

    @Test fun aFastGameWhoseLoadJumpsKeepsTheGpuAtTheFloorOfStandard() {
        fun held(level: Int, short: Boolean = false) =
            (want(PowerSettings(), game, AutoOutput(game, level, false, null, short, holdForJumps = true)).tuning as Tuning.Tuned).gpuHeldAt
        val gpu = tables.gpu!!
        assertEquals(gpu.level(401_000), held(0))
        assertEquals("the higher floor wins", gpu.level(550_000), held(0, short = true))
        assertEquals("never above what Auto allows", gpu.floor, held(gpu.floor))
    }

    @Test fun autoOutputForAnotherPackageIsIgnored() {
        val d = want(PowerSettings(), game, AutoOutput("com.other.game", 4, parkBig = true, frameFps = 60))
        assertEquals(Tuning.Tuned(tops, walt, 0), d.tuning)
        assertEquals(emptyMap<String, Int>(), d.frameCaps)
    }

    @Test fun eachFixedModeUsesItsCapsAndGovernor() {
        for (mode in listOf(PowerMode.MAX, PowerMode.BALANCED, PowerMode.BATTERY_SAVER)) {
            val caps = ModeCaps.of(mode, tables.policies, tables.gpu)
            val gov = if (mode == PowerMode.MAX) "performance" else "walt"
            assertEquals(mode.name, Tuning.Tuned(caps.cpuKhz, tables.policies.associate { it.id to gov }, caps.gpuLevel, gpuHeldAt = caps.gpuHeldAt), want(PowerSettings(mode = mode)).tuning)
        }
    }

    @Test fun customUsesTheLimitsAndGovernorOrTheSelectedSetup() {
        val limits = Limits(mapOf(7 to 2_419_200), 492_000)
        val custom = PowerSettings(mode = PowerMode.CUSTOM, customLimits = limits, customGovernor = CustomGovernor.POWER_SAVE)
        val t = want(custom).tuning as Tuning.Tuned
        assertEquals(2_419_200, t.cpuKhz[7])
        assertEquals(4, t.gpuLevel)
        assertEquals("powersave", t.governors[0])

        val setup = SavedSetup("s1", "Quiet", mapOf(0 to 1_401_600), null)
        val selected = want(custom.copy(setups = listOf(setup), selectedSetup = "s1")).tuning as Tuning.Tuned
        assertEquals(1_401_600, selected.cpuKhz[0])
        assertEquals(FakeThor.BIG.last(), selected.cpuKhz[7])
        assertEquals(0, selected.gpuLevel)
    }

    @Test fun aGamesOwnFieldsWinOverTheGlobalOnes() {
        val s = PowerSettings(
            perGame = true, fanMode = FanMode.QUIET,
            games = mapOf(game to GameSettings(game, mode = GameMode.Of(PowerMode.MAX), fan = FanMode.PERFORMANCE)),
        )
        val d = want(s, game)
        assertEquals("performance", (d.tuning as Tuning.Tuned).governors[0])
        assertEquals(FanProfiles.PERFORMANCE_CURVE, (d.fan as FanWant.Custom).curve)
        assertEquals(Source.GAME, d.source)

        val other = want(s, "com.other.game")
        assertEquals(FanProfiles.QUIET_CURVE, (other.fan as FanWant.Custom).curve)
        assertEquals(Source.GLOBAL, other.source)

        assertEquals(FanProfiles.QUIET_CURVE, (want(s.copy(perGame = false), game).fan as FanWant.Custom).curve)
    }

    @Test fun stockGameHandsBack() {
        val s = PowerSettings(perGame = true, games = mapOf(game to GameSettings(game, mode = GameMode.Stock)))
        val d = want(s, game, AutoOutput(game, 4, parkBig = true, frameFps = 60))
        assertEquals(Tuning.Stock, d.tuning)
        assertEquals(emptyMap<String, Int>(), d.frameCaps)
        assertEquals(Source.STOCK, d.source)
    }

    @Test fun aGameOnASavedSetupGetsItsLimitsWithTheCustomGovernor() {
        val setup = SavedSetup("s1", "Quiet", mapOf(3 to 1_401_600), 295_000)
        val s = PowerSettings(
            perGame = true, setups = listOf(setup), customGovernor = CustomGovernor.PERFORMANCE,
            games = mapOf(game to GameSettings(game, mode = GameMode.Setup("s1"))),
        )
        val t = want(s, game).tuning as Tuning.Tuned
        assertEquals(1_401_600, t.cpuKhz[3])
        assertEquals(7, t.gpuLevel)
        assertEquals("performance", t.governors[7])
    }

    @Test fun asleepUsesBatterySaverCapsAndWaltAndLeavesTheFan() {
        val s = PowerSettings(mode = PowerMode.MAX, fanMode = FanMode.CUSTOM, lowerClocksAsleep = true)
        val d = want(s, asleep = true)
        val saver = ModeCaps.of(PowerMode.BATTERY_SAVER, tables.policies, tables.gpu)
        assertEquals(Tuning.Tuned(saver.cpuKhz, walt, saver.gpuLevel), d.tuning)
        assertEquals(want(s).fan, d.fan)
        assertEquals(Source.ASLEEP, d.source)
    }

    @Test fun asleepIsNeverFasterThanAwake() {
        val slow = Limits(mapOf(0 to FakeThor.SMALL.first(), 7 to FakeThor.BIG.first()), 220_000)
        val saver = ModeCaps.of(PowerMode.BATTERY_SAVER, tables.policies, tables.gpu)
        val custom = PowerSettings(mode = PowerMode.CUSTOM, customLimits = slow)
        val limited = Tuning.Tuned(saver.cpuKhz + mapOf(0 to FakeThor.SMALL.first(), 7 to FakeThor.BIG.first()), walt, tables.gpu!!.level(220_000))
        assertEquals("each limit on its own", limited, want(custom, asleep = true).tuning)

        val setup = SavedSetup("s1", "Slow", slow.cpuKhz, slow.gpuKhz)
        val own = PowerSettings(
            mode = PowerMode.MAX, perGame = true, setups = listOf(setup),
            games = mapOf(game to GameSettings(game, mode = GameMode.Setup("s1")), "stock" to GameSettings("stock", mode = GameMode.Stock)),
        )
        assertEquals("the game's own profile counts", limited, want(own, game, asleep = true).tuning)
        assertEquals("stock has no limits", Tuning.Tuned(saver.cpuKhz, walt, saver.gpuLevel), want(own, "stock", asleep = true).tuning)

        for (mode in PowerMode.entries) {
            val awake = want(PowerSettings(mode = mode)).tuning as Tuning.Tuned
            val asleep = want(PowerSettings(mode = mode), asleep = true).tuning as Tuning.Tuned
            for ((cluster, khz) in asleep.cpuKhz) assertTrue("$mode, cpu$cluster", khz <= awake.cpuKhz.getValue(cluster))
            assertTrue("$mode, GPU", asleep.gpuLevel!! >= awake.gpuLevel!!)
        }
    }

    @Test fun maxRunsTheFanWhileOffIsPicked() {
        val off = PowerSettings(mode = PowerMode.MAX, fanMode = FanMode.OFF)
        assertEquals(FanWant.Auto(gaming = false), want(off).fan)
        val stays = FanWant.Custom(FanProfiles.OFF_CURVE, 0, null, FanProfiles.BATTERY_GUARD, FanProfiles.SKIN_GUARD)
        assertEquals("asleep it isn't Max", stays, want(off, asleep = true).fan)
        for (mode in PowerMode.entries - PowerMode.MAX) assertEquals("$mode", stays, want(off.copy(mode = mode)).fan)

        val own = PowerSettings(perGame = true, fanMode = FanMode.OFF, games = mapOf(game to GameSettings(game, mode = GameMode.Of(PowerMode.MAX))))
        assertEquals("a game's own Max", FanWant.Auto(gaming = true), want(own, game).fan)
        assertEquals(stays, want(own).fan)
        val saver = own.copy(mode = PowerMode.MAX, games = mapOf(game to GameSettings(game, mode = GameMode.Of(PowerMode.BATTERY_SAVER))))
        assertEquals("a game that leaves Max", stays, want(saver, game).fan)
    }

    @Test fun fanWants() {
        assertEquals(FanWant.Unmanaged, want(PowerSettings()).fan)
        assertEquals(FanWant.Stock, want(PowerSettings(fanMode = FanMode.STOCK)).fan)
        // Off is driven like a preset with a 0 % curve, so the guards and floors still protect the Thor.
        assertEquals(
            FanWant.Custom(FanProfiles.OFF_CURVE, 0, null, FanProfiles.BATTERY_GUARD, FanProfiles.SKIN_GUARD),
            want(PowerSettings(fanMode = FanMode.OFF)).fan,
        )
        assertEquals(
            FanWant.Custom(FanProfiles.BALANCED_CURVE, 0, null, FanProfiles.BATTERY_GUARD, FanProfiles.SKIN_GUARD),
            want(PowerSettings(fanMode = FanMode.BALANCED)).fan,
        )
        assertEquals(
            FanWant.Custom(FanProfiles.QUIET_CURVE, 0, null, FanProfiles.BATTERY_GUARD, FanProfiles.SKIN_GUARD),
            want(PowerSettings(fanMode = FanMode.QUIET)).fan,
        )
        assertEquals(
            FanWant.Custom(FanProfiles.PERFORMANCE_CURVE, 0, null, FanProfiles.BATTERY_GUARD, FanProfiles.SKIN_GUARD),
            want(PowerSettings(fanMode = FanMode.PERFORMANCE)).fan,
        )
        // Auto knows whether a game is in front; it carries the battery guard like every preset.
        assertEquals(FanWant.Auto(gaming = false), want(PowerSettings(fanMode = FanMode.AUTO)).fan)
        assertEquals(FanWant.Auto(gaming = true), want(PowerSettings(fanMode = FanMode.AUTO), game).fan)
        assertEquals(FanProfiles.BATTERY_GUARD, (want(PowerSettings(fanMode = FanMode.AUTO)).fan as FanWant.Auto).batteryGuard)
        val curve = PowerSettings(fanMode = FanMode.CUSTOM, fanShift = 10)
        assertEquals(
            FanWant.Custom(PowerSettings.DEFAULT_CURVE, 10, null, FanProfiles.BATTERY_GUARD, FanProfiles.SKIN_GUARD),
            want(curve).fan,
        )
        assertEquals(
            FanWant.Custom(PowerSettings.DEFAULT_CURVE, 0, 70, FanProfiles.BATTERY_GUARD, FanProfiles.SKIN_GUARD),
            want(curve.copy(fanStyle = FanStyle.HOLD, holdTempC = 70)).fan,
        )
        assertEquals(
            FanWant.Custom(listOf(FanPoint(30, 65), FanPoint(95, 65)), 0, null, FanProfiles.BATTERY_GUARD, FanProfiles.SKIN_GUARD),
            want(curve.copy(fanSlider = 65, fanSliderOn = true)).fan,
        )
        assertEquals(20, (want(curve.copy(fanSlider = 5, fanSliderOn = true)).fan as FanWant.Custom).curve[0].percent)
    }
}
