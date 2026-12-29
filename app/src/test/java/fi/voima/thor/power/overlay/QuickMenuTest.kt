package fi.voima.thor.power.overlay

import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.store.Priority
import fi.voima.thor.power.store.SavedSetup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class QuickMenuTest {
    private val base = PowerSettings(perGame = true)
    private val off = PowerSettings(perGame = false)

    private fun rows(s: PowerSettings) = QuickMenu.rows(s, GAME, 120)
    private fun row(s: PowerSettings, id: QuickRowId) = rows(s).single { it.id == id }
    private fun writes(s: PowerSettings, id: QuickRowId, label: String) =
        row(s, id).choices.single { it.label == label }.writes
    private fun own(g: GameSettings) = base.copy(perGame = true, games = mapOf(GAME to g))

    @Test fun autoShowsEveryRowInOrder() {
        assertEquals(QuickRowId.entries.toList(), rows(base).map { it.id })
        val short = listOf(QuickRowId.MODE, QuickRowId.FAN, QuickRowId.OVERLAY)
        assertEquals(short, rows(base.copy(mode = PowerMode.MAX)).map { it.id })
        assertEquals("by the game's own mode", short, rows(own(GameSettings(GAME, mode = GameMode.Of(PowerMode.MAX)))).map { it.id })
    }

    /** With Per-game settings on, the general settings are never changed from inside a game. */
    @Test fun everyChoiceIsForThisGameOnlyWhenPerGameIsOn() {
        for (s in listOf(base, own(GameSettings(GAME, mode = GameMode.Of(PowerMode.AUTO), fan = FanMode.QUIET)))) {
            val writes = rows(s).flatMap { r -> r.choices.flatMap { it.writes } }
            assertEquals(emptyList<PowerWrite>(), writes.filterNot { it is PowerWrite.Game })
        }
    }

    /** With Per-game settings off, choices in a game change the general settings and never turn Per-game settings on. */
    @Test fun perGameOffChangesGeneralSettingsAndLeavesSavedGameAlone() {
        val saved = GameSettings(GAME, mode = GameMode.Of(PowerMode.MAX), fan = FanMode.PERFORMANCE, share = FrameShare.HALF, priority = Priority.SMOOTH, park = false, overlay = true)
        val s = off.copy(games = mapOf(GAME to saved))
        assertEquals(
            listOf("Auto", "120 fps", "Battery", "On", "Thor's own", "Hide"),
            rows(s).map { it.value },
        )
        assertEquals(listOf("Auto", "Battery saver", "Balanced", "Max"), row(s, QuickRowId.MODE).choices.map { it.label })
        assertEquals(listOf(PowerWrite.Mode(PowerMode.MAX)), writes(s, QuickRowId.MODE, "Max"))
        assertEquals(listOf(PowerWrite.Fan(FanMode.QUIET)), writes(s, QuickRowId.FAN, "Quiet"))
        assertEquals(listOf(PowerWrite.Share(FrameShare.HALF)), writes(s, QuickRowId.TARGET, "60 fps"))
        assertEquals(listOf(PowerWrite.SetPriority(Priority.SMOOTH)), writes(s, QuickRowId.PRIORITY, "Smooth"))
        assertEquals(listOf(PowerWrite.Park(false)), writes(s, QuickRowId.PARK, "Off"))
        assertEquals(listOf(PowerWrite.Overlay(true)), writes(s, QuickRowId.OVERLAY, "Show"))

        assertEquals(listOf(PowerWrite.Mode(PowerMode.BALANCED)), QuickMenu.modeWrites(s, GAME, PowerMode.BALANCED))
        assertEquals(listOf(PowerWrite.Fan(FanMode.QUIET)), QuickMenu.fanWrites(s, GAME, FanMode.QUIET))
        assertEquals(listOf(PowerWrite.FanSpeed(55, true)), QuickMenu.fanSpeedWrites(s, GAME, 55, save = true))
        assertEquals(listOf(PowerWrite.Share(FrameShare.THIRD)), QuickMenu.shareWrites(s, GAME, FrameShare.THIRD))
        assertEquals(listOf(PowerWrite.Overlay(true)), QuickMenu.overlayTileWrites(s, GAME, true))
    }

    @Test fun aGameWithoutItsOwnFollowsTheGeneralSettings() {
        assertEquals(
            listOf("Use global (Auto)", "Use global (120 fps)", "Use global (Battery)", "Use global (On)", "Use global (Thor's own)", "Use global (Hide)"),
            rows(base).map { it.value },
        )
    }

    @Test fun theFirstChoiceOfARowGoesBackToTheGeneralSetting() {
        val g = GameSettings(GAME, GameMode.Of(PowerMode.AUTO), FanMode.CUSTOM, FrameShare.HALF, false, Priority.SMOOTH, true, fanSpeed = 40)
        val back = rows(own(g)).associate { r -> r.id to (r.choices.first().writes.single() as PowerWrite.Game).settings }
        assertEquals(
            mapOf(
                QuickRowId.MODE to g.copy(mode = null), QuickRowId.TARGET to g.copy(share = null), QuickRowId.PRIORITY to g.copy(priority = null),
                QuickRowId.PARK to g.copy(park = null), QuickRowId.FAN to g.copy(fan = null, fanSpeed = null), QuickRowId.OVERLAY to g.copy(overlay = null),
            ),
            back,
        )
    }

    @Test fun modeWritesTheGamesEntryWhenPerGameIsOn() {
        assertEquals(
            listOf("Use global (Auto)", "Auto", "Battery saver", "Balanced", "Max", "Stock"),
            row(base, QuickRowId.MODE).choices.map { it.label },
        )
        // Custom appears once the player has custom limits, a saved setup, or Custom active.
        val withSetup = base.copy(setups = listOf(SavedSetup("q", "Quiet", emptyMap(), null)))
        assertEquals(
            listOf("Use global (Auto)", "Auto", "Battery saver", "Balanced", "Max", "Custom", "Stock"),
            row(withSetup, QuickRowId.MODE).choices.map { it.label },
        )
        assertEquals(
            listOf(PowerWrite.Game(GameSettings(GAME, mode = GameMode.Stock))),
            writes(base, QuickRowId.MODE, "Stock"),
        )
        assertEquals(
            listOf(PowerWrite.Game(GameSettings(GAME, fan = FanMode.PERFORMANCE, mode = GameMode.Of(PowerMode.MAX)))),
            writes(own(GameSettings(GAME, fan = FanMode.PERFORMANCE)), QuickRowId.MODE, "Max"),
        )
    }

    @Test fun modeShowsTheGamesSavedSetup() {
        val s = own(GameSettings(GAME, mode = GameMode.Setup("q"))).copy(setups = listOf(SavedSetup("q", "Quiet", emptyMap(), null)))
        assertEquals("Quiet", row(s, QuickRowId.MODE).value)
    }

    @Test fun targetShowsTheRunningShareAtSixtyHertz() {
        val s = own(GameSettings(GAME, share = FrameShare.THIRD))
        val r = QuickMenu.rows(s, GAME, 60).single { it.id == QuickRowId.TARGET }
        assertEquals(listOf("Use global (60 fps)", "30 fps", "60 fps"), r.choices.map { it.label })
        assertEquals("60 fps", r.value)
        assertEquals("40 fps", row(s, QuickRowId.TARGET).value)
    }

    @Test fun fanIsTheGamesOwn() {
        val general = base.copy(fanMode = FanMode.QUIET)
        assertEquals("Use global (Quiet)", row(general, QuickRowId.FAN).value)
        assertEquals(
            listOf(PowerWrite.Game(GameSettings(GAME, fan = FanMode.PERFORMANCE))),
            writes(general, QuickRowId.FAN, "Performance"),
        )
        // Off is only on the panel, and shows here once it is picked there.
        assertEquals("Off", row(own(GameSettings(GAME, fan = FanMode.OFF)), QuickRowId.FAN).value)
        assertNull(row(general, QuickRowId.FAN).choices.firstOrNull { it.label == "Off" })
        // Custom is hidden until the player has a custom fan; Thor's own follows showThorsOwnFan.
        assertNull(row(general, QuickRowId.FAN).choices.firstOrNull { it.label == "Custom" })
        assertEquals("Thor's own", row(general, QuickRowId.FAN).choices.last().label)
        assertNull(row(general.copy(showThorsOwnFan = false), QuickRowId.FAN).choices.firstOrNull { it.label == "Thor's own" })
        assertEquals("Thor's own", row(own(GameSettings(GAME, fan = FanMode.STOCK)).copy(showThorsOwnFan = false), QuickRowId.FAN).value)
    }

    @Test fun theOverlayTileChangesWhatCountsInThisGame() {
        assertEquals(listOf(PowerWrite.Overlay(true)), QuickMenu.overlayTileWrites(base, GAME, true))
        val g = GameSettings(GAME, overlay = true)
        assertEquals(listOf(PowerWrite.Game(g.copy(overlay = false))), QuickMenu.overlayTileWrites(own(g), GAME, false))
        assertEquals(true, QuickMenu.scopedOverlay(own(g), GAME))
        assertEquals(false, QuickMenu.scopedOverlay(own(g), null))
    }

    @Test fun aGamesOwnEntryShowsOnlyWhilePerGameSettingsAreOn() {
        val g = GameSettings(GAME, mode = GameMode.Of(PowerMode.MAX), share = FrameShare.HALF, priority = Priority.SMOOTH, park = false, overlay = true)
        val s = own(g).copy(perGame = false)
        assertEquals(rows(off).map { it.value }, rows(s).map { it.value })
        assertEquals(
            listOf(PowerWrite.Mode(PowerMode.BALANCED)),
            writes(s, QuickRowId.MODE, "Balanced"),
        )
    }

    @Test fun stepStopsAtTheEndsAndCycleWraps() {
        val r = QuickRow(QuickRowId.PARK, "x", listOf(QuickChoice("a", emptyList()), QuickChoice("b", emptyList())), 1)
        assertNull(r.step(1))
        assertEquals(0, r.step(-1))
        assertEquals(0, r.cycle())
        val none = r.copy(selected = null)
        assertEquals(0, none.step(1))
        assertEquals(1, none.step(-1))
        assertEquals(0, none.cycle())
    }
}
