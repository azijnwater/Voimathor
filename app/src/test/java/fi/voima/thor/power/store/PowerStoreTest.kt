package fi.voima.thor.power.store

import fi.voima.thor.panel.controls.ControllerStyle
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.power.device.CustomGovernor
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.facade.VoimaPower
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PowerStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private fun prefs() = context.getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE)
    private fun reopen() = PowerStore(prefs())

    @Test fun freshStoreHasDefaults() {
        assertEquals(PowerSettings(), PowerStore(prefs()).value)
        assertTrue(PowerStore(prefs()).ledger.isEmpty)
    }

    @Test fun anOlderBuildsSharesMoveOnceToTheFpsTheyRanAt() {
        // Written by an older build at 60 Hz: Match ran at 60, Half at 30.
        prefs().edit().putString("frame_share", "MATCH")
            .putString("games", PowerJson.games(listOf(GameSettings("com.g", share = FrameShare.HALF)))).commit()
        val store = PowerStore(prefs())
        store.migrateFrameTargets(null)
        assertEquals("waits for a readable rate", FrameShare.MATCH, store.value.frameShare)
        store.migrateFrameTargets(60)
        assertEquals(FrameShare.HALF, store.value.frameShare)
        assertEquals(FrameShare.QUARTER, store.value.games.getValue("com.g").share)
        assertEquals(FrameShare.HALF, reopen().value.frameShare)
        store.migrateFrameTargets(60)
        assertEquals("only once", FrameShare.HALF, reopen().value.frameShare)
    }

    /** Stable 1.2.0 reads the same fixed rates, so going back to it at 60 Hz has nothing to change. */
    @Test fun targetsAbove60FpsSurviveAStartAt60Hz() {
        val store = PowerStore(prefs())
        store.setFrameShare(FrameShare.MATCH)
        store.saveGame(GameSettings("com.g", share = FrameShare.THIRD))
        val again = reopen()
        again.migrateFrameTargets(60)
        assertEquals(FrameShare.MATCH, again.value.frameShare)
        assertEquals(FrameShare.THIRD, reopen().value.games.getValue("com.g").share)
    }

    @Test fun aNewStoreNeedsNoMove() {
        val store = PowerStore(prefs())
        store.setFrameShare(FrameShare.MATCH)
        store.migrateFrameTargets(60)
        assertEquals(FrameShare.MATCH, reopen().value.frameShare)
    }

    @Test fun everySetterPersists() {
        val store = PowerStore(prefs())
        store.setManage(false)
        store.setMode(PowerMode.CUSTOM)
        store.setFrameShare(FrameShare.THIRD)
        store.setPriority(Priority.SMOOTH)
        store.setPark(false)
        store.setWattLimit(8)
        store.setCustomLimits(Limits(mapOf(0 to 1_497_600), 492_000))
        store.setCustomCpu(7, 2_304_000)
        store.setCustomGovernor(CustomGovernor.POWER_SAVE)
        store.setLowerClocksAsleep(true)
        store.setFanMode(FanMode.CUSTOM)
        store.setFanStyle(FanStyle.HOLD)
        store.setFanCurve(listOf(FanPoint(40, 30), FanPoint(70, 90)))
        store.setFanShift(-10)
        store.setHoldTemp(70)
        store.setPerGame(true)
        store.setBanner(false)
        store.setOverlay(true)
        store.setOverlayElements(setOf(OverlayElement.TIMER, OverlayElement.FPS))
        store.setOverlayLayout(OverlayLayout.BLOCK)
        store.setOverlaySize(130)
        store.setOverlayOpacity(60)
        store.setOverlayPosition(OverlayPosition(100, 200))
        store.setQuickMenu(true)
        store.setShortcut(listOf(314, 315))
        val expected = PowerSettings(
            manage = false, mode = PowerMode.CUSTOM, frameShare = FrameShare.THIRD, priority = Priority.SMOOTH, park = false,
            wattLimit = 8, customLimits = Limits(mapOf(0 to 1_497_600, 7 to 2_304_000), 492_000), customGovernor = CustomGovernor.POWER_SAVE,
            lowerClocksAsleep = true, fanMode = FanMode.CUSTOM, fanStyle = FanStyle.HOLD,
            fanCurve = listOf(FanPoint(40, 30), FanPoint(70, 90)), fanShift = -10, holdTempC = 70,
            perGame = true, banner = false, overlay = true, overlayElements = setOf(OverlayElement.FPS, OverlayElement.TIMER),
            overlayLayout = OverlayLayout.BLOCK, overlaySize = 130, overlayOpacity = 60, overlayPosition = OverlayPosition(100, 200),
            quickMenu = true, shortcut = listOf(314, 315),
        )
        assertEquals(expected, store.value)
        assertEquals(expected, reopen().value)

        store.setCustomGpu(null)
        store.setFanMode(null)
        store.setOverlayPosition(null)
        store.setShortcut(emptyList())
        store.setOverlayElements(emptySet())
        val cleared = reopen().value
        assertNull(cleared.customLimits.gpuKhz)
        assertNull(cleared.fanMode)
        assertNull(cleared.overlayPosition)
        assertEquals(emptyList<Int>(), cleared.shortcut)
        assertEquals(emptySet<OverlayElement>(), cleared.overlayElements)
    }

    @Test fun settersStoreNormalizedValues() {
        val store = PowerStore(prefs())
        store.setFanShift(33)
        store.setOverlaySize(200)
        store.setWattLimit(40)
        assertEquals(30, reopen().value.fanShift)
        assertEquals(150, reopen().value.overlaySize)
        assertEquals(15, reopen().value.wattLimit)
        store.setWattLimit(2)
        assertEquals(4, reopen().value.wattLimit)
        store.setWattLimit(0)
        assertEquals(0, reopen().value.wattLimit)
    }

    @Test fun perGameSaveAndRemove() {
        val store = PowerStore(prefs())
        val setup = store.createSetup("Quiet", Limits(mapOf(0 to 1_000_000), 295_000))
        val hades = GameSettings(
            "com.supergiant.hades", mode = GameMode.Of(PowerMode.AUTO), fan = FanMode.PERFORMANCE,
            share = FrameShare.HALF, park = false, priority = Priority.BALANCED, overlay = true, wattLimit = 0,
            buttons = ControllerStyle.XBOX,
        )
        val other = GameSettings("org.example.other", mode = GameMode.Setup(setup.id))
        val stock = GameSettings("org.example.stock", mode = GameMode.Stock, overlay = false)
        store.saveGame(hades)
        store.saveGame(other)
        store.saveGame(stock)
        assertEquals(mapOf(hades.pkg to hades, other.pkg to other, stock.pkg to stock), reopen().value.games)

        store.saveGame(GameSettings(stock.pkg))
        assertEquals(setOf(hades.pkg, other.pkg), reopen().value.games.keys)
        store.removeGame(hades.pkg)
        assertEquals(setOf(other.pkg), reopen().value.games.keys)
        store.deleteSetup(setup.id)
        assertEquals(emptyMap<String, GameSettings>(), reopen().value.games)
    }

    @Test fun savedSetupsCrud() {
        val store = PowerStore(prefs())
        val quiet = store.createSetup("Quiet", Limits(mapOf(0 to 1_497_600, 3 to 2_016_000, 7 to 2_304_000), 492_000))
        val cool = store.createSetup("Cool", Limits(mapOf(0 to 1_000_000)))
        assertEquals(listOf(quiet, cool), reopen().value.setups)
        assertNull(cool.gpuKhz)

        store.selectSetup(quiet.id)
        assertEquals(quiet.id, reopen().value.selectedSetup)
        store.selectSetup("nope")
        assertNull(reopen().value.selectedSetup)
        store.selectSetup(quiet.id)

        val renamed = quiet.copy(name = "Silent", gpuKhz = 295_000)
        store.updateSetup(renamed)
        assertEquals(listOf(renamed, cool), reopen().value.setups)

        store.deleteSetup(quiet.id)
        assertEquals(listOf(cool), reopen().value.setups)
        assertNull(reopen().value.selectedSetup)

        store.setCustomLimits(Limits(mapOf(0 to 1_200_000)))
        store.deleteAllSetups()
        assertEquals(emptyList<SavedSetup>(), reopen().value.setups)
        assertEquals(Limits(mapOf(0 to 1_200_000)), reopen().value.customLimits)
    }

    @Test fun setupsAndGamesRoundTripThroughJson() {
        val setups = listOf(
            SavedSetup("a", "Quiet \"one\"", mapOf(0 to 1_497_600, 7 to 2_304_000), 492_000),
            SavedSetup("b", "", emptyMap(), null),
        )
        assertEquals(setups, PowerJson.setups(PowerJson.setups(setups)))
        val games = listOf(
            GameSettings("a.b", mode = GameMode.Setup("a"), park = true),
            GameSettings("c.d", mode = GameMode.Stock),
            GameSettings("e.f", mode = GameMode.Of(PowerMode.BATTERY_SAVER), fan = FanMode.QUIET, share = FrameShare.QUARTER),
        )
        assertEquals(games, PowerJson.games(PowerJson.games(games)))
        // Per-game fans saved under older names migrate: Silent is Quiet, Smart is Auto, Sport is Performance,
        // and the never-shipped Longevity is Balanced.
        for ((old, now) in listOf("SILENT" to FanMode.QUIET, "SMART" to FanMode.AUTO, "SPORT" to FanMode.PERFORMANCE, "LONGEVITY" to FanMode.BALANCED)) {
            val json = PowerJson.games(listOf(GameSettings("g.h", fan = FanMode.QUIET))).replace("\"QUIET\"", "\"$old\"")
            assertEquals(now, PowerJson.games(json).single().fan)
        }
        assertEquals(emptyList<SavedSetup>(), PowerJson.setups("not json"))
    }

    @Test fun storedPerGameRefreshRatesAreIgnored() {
        assertEquals(
            listOf(
                GameSettings("a.b", fan = FanMode.PERFORMANCE),
                GameSettings("c.d"),
                GameSettings("e.f", fan = FanMode.PERFORMANCE, wattLimit = 10),
            ),
            PowerJson.games(
                """[
                    {"pkg":"a.b","fan":"SPORT","refreshHz":60},
                    {"pkg":"c.d","hz":120},
                    {"pkg":"e.f","fan":"PERFORMANCE","hz":60,"wattLimit":10}
                ]""",
            ),
        )
        prefs().edit().putString("games", """[{"pkg":"c.d","hz":120},{"pkg":"e.f","fan":"PERFORMANCE","hz":60}]""").commit()
        assertEquals(mapOf("e.f" to GameSettings("e.f", fan = FanMode.PERFORMANCE)), reopen().value.games)
        assertEquals(
            Ledger(fanDriven = true, fanBefore = 4),
            PowerJson.ledger("""{"fanDriven":true,"fanBefore":4,"refresh":{"peak":"120.0","min":"120.0"}}"""),
        )
    }

    @Test fun resetKeepsRateHeldMarkUntilReleased() {
        val store = PowerStore(prefs())
        store.rateHeld = true
        store.reset()
        assertTrue(store.rateHeld)
        assertTrue(reopen().rateHeld)
        store.rateHeld = false
        assertFalse(reopen().rateHeld)
    }

    /** A ledger from an older build may hold a mode the vendor set while power managed; Standard is put back instead. */
    @Test fun aLegacyPerformanceModeBecomesStandard() {
        assertEquals(Ledger(governors = mapOf(0 to "walt"), perfModeBefore = 0), PowerJson.ledger("""{"governors":{"0":"walt"},"perfModeBefore":2}"""))
        assertEquals(Ledger(), PowerJson.ledger("""{"governors":{}}"""))
        assertEquals(Ledger(perfModeBefore = 0), PowerJson.ledger(PowerJson.ledger(Ledger(perfModeBefore = 0))))
    }

    /** Android says only once that the tile was added, and a reset doesn't take the tile away. */
    @Test fun aResetRemembersTheQuickSettingsTile() {
        val store = PowerStore(prefs())
        store.setFanShift(10)
        store.tileAdded = true
        store.reset()
        assertTrue(store.tileAdded)
        assertTrue(reopen().tileAdded)
        assertEquals(PowerSettings(), reopen().value)

        store.tileAdded = false
        store.reset()
        assertFalse(reopen().tileAdded)
    }

    @Test fun aResetBeforePowerWasUsedRemembersTheTileToo() {
        PowerStore(prefs()).apply {
            setFanShift(10)
            tileAdded = true
        }
        VoimaPower.reset(context)
        assertTrue(reopen().tileAdded)
        assertEquals(PowerSettings(), reopen().value)
    }

    @Test fun ledgerPersists() {
        val store = PowerStore(prefs())
        store.editLedger { it.governor(0, "walt").frameCap("com.game.one").fan(4).offline(7).perfMode(2).perfMode(1) }
        val expected = Ledger(
            governors = mapOf(0 to "walt"), framePackages = setOf("com.game.one"), fanDriven = true, fanBefore = 4,
            offlineCores = setOf(7), perfModeBefore = 2,
        )
        assertEquals(expected, store.ledger)
        assertEquals(expected, reopen().ledger)
        assertEquals(PowerSettings(), reopen().value)

        store.editLedger { it.handedBack(it.handBackState()) }
        assertTrue(reopen().ledger.isEmpty)
    }
}
