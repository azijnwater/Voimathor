package fi.voima.thor.power.overlay

import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.store.Priority
import fi.voima.thor.power.store.QuickMenuScope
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
    private val thisGame = PowerSettings(quickMenuScope = QuickMenuScope.THIS_GAME)
    private val allGames = PowerSettings(quickMenuScope = QuickMenuScope.ALL_GAMES)

    private fun rows(s: PowerSettings) = QuickMenu.rows(s, GAME, 120)
    private fun row(s: PowerSettings, id: QuickRowId) = rows(s).single { it.id == id }
    private fun writes(s: PowerSettings, id: QuickRowId, label: String) =
        row(s, id).choices.single { it.label == label }.writes

    @Test fun autoShowsEveryRowInOrder() {
        assertEquals(QuickRowId.entries.toList(), rows(thisGame).map { it.id })
        assertEquals(
            listOf(QuickRowId.SCOPE, QuickRowId.MODE, QuickRowId.FAN, QuickRowId.OVERLAY),
            rows(allGames.copy(mode = PowerMode.MAX)).map { it.id },
        )
    }

    @Test fun autoRowsFollowTheModeInTheScope() {
        val gameMax = thisGame.copy(perGame = true, games = mapOf(GAME to GameSettings(GAME, mode = GameMode.Of(PowerMode.MAX))))
        assertEquals(4, rows(gameMax).size)
        assertEquals(7, rows(gameMax.copy(quickMenuScope = QuickMenuScope.ALL_GAMES)).size)
    }

    @Test fun scopeRow() {
        assertEquals("This game", row(thisGame, QuickRowId.SCOPE).value)
        assertEquals(listOf(PowerWrite.Scope(QuickMenuScope.ALL_GAMES)), writes(thisGame, QuickRowId.SCOPE, "All games"))
        assertEquals(listOf(PowerWrite.Scope(QuickMenuScope.THIS_GAME)), writes(allGames, QuickRowId.SCOPE, "This game"))
    }

    @Test fun modeInThisGameWritesTheGamesEntryAndTurnsPerGameOn() {
        val r = row(thisGame, QuickRowId.MODE)
        assertEquals(listOf("Auto", "Battery saver", "Balanced", "Max", "Custom", "Stock"), r.choices.map { it.label })
        assertEquals("Auto", r.value)
        assertEquals(
            listOf(PowerWrite.Game(GameSettings(GAME, mode = GameMode.Stock)), PowerWrite.PerGameOn),
            writes(thisGame, QuickRowId.MODE, "Stock"),
        )
        val on = thisGame.copy(perGame = true, games = mapOf(GAME to GameSettings(GAME, fan = FanMode.PERFORMANCE)))
        assertEquals(
            listOf(PowerWrite.Game(GameSettings(GAME, fan = FanMode.PERFORMANCE, mode = GameMode.Of(PowerMode.MAX)))),
            writes(on, QuickRowId.MODE, "Max"),
        )
    }

    @Test fun modeInThisGameShowsTheGamesSavedSetup() {
        val s = thisGame.copy(
            perGame = true,
            setups = listOf(SavedSetup("q", "Quiet", emptyMap(), null)),
            games = mapOf(GAME to GameSettings(GAME, mode = GameMode.Setup("q"))),
        )
        assertEquals("Quiet", row(s, QuickRowId.MODE).value)
    }

    @Test fun modeInAllGamesWritesTheGlobalMode() {
        val r = row(allGames, QuickRowId.MODE)
        assertEquals(listOf("Auto", "Battery saver", "Balanced", "Max", "Custom"), r.choices.map { it.label })
        assertEquals(listOf(PowerWrite.Mode(PowerMode.BATTERY_SAVER)), writes(allGames, QuickRowId.MODE, "Battery saver"))
    }

    @Test fun targetFps() {
        val r = row(thisGame, QuickRowId.TARGET)
        assertEquals(listOf("30 fps", "40 fps", "60 fps", "120 fps"), r.choices.map { it.label })
        assertEquals(
            listOf(PowerWrite.Game(GameSettings(GAME, share = FrameShare.HALF)), PowerWrite.PerGameOn),
            writes(thisGame, QuickRowId.TARGET, "60 fps"),
        )
        assertEquals(listOf(PowerWrite.Share(FrameShare.THIRD)), writes(allGames, QuickRowId.TARGET, "40 fps"))
        assertEquals("60 fps", row(allGames.copy(frameShare = FrameShare.HALF), QuickRowId.TARGET).value)
    }

    @Test fun targetShowsTheRunningShareAtSixtyHertz() {
        val r = QuickMenu.rows(allGames.copy(frameShare = FrameShare.QUARTER), GAME, 60).single { it.id == QuickRowId.TARGET }
        assertEquals(listOf("30 fps", "60 fps"), r.choices.map { it.label })
        assertEquals("30 fps", r.value)
    }

    @Test fun priority() {
        assertEquals(
            listOf(PowerWrite.Game(GameSettings(GAME, priority = Priority.SMOOTH)), PowerWrite.PerGameOn),
            writes(thisGame, QuickRowId.PRIORITY, "Smooth"),
        )
        assertEquals(listOf(PowerWrite.SetPriority(Priority.BALANCED)), writes(allGames, QuickRowId.PRIORITY, "Balanced"))
    }

    @Test fun park() {
        assertEquals("On", row(thisGame, QuickRowId.PARK).value)
        assertEquals(
            listOf(PowerWrite.Game(GameSettings(GAME, park = false)), PowerWrite.PerGameOn),
            writes(thisGame, QuickRowId.PARK, "Off"),
        )
        assertEquals(listOf(PowerWrite.Park(false)), writes(allGames, QuickRowId.PARK, "Off"))
    }

    @Test fun fanAlwaysWritesTheGlobalFan() {
        assertNull(row(thisGame, QuickRowId.FAN).selected)
        assertEquals("Thor's own", row(thisGame, QuickRowId.FAN).value)
        assertEquals(listOf(PowerWrite.Fan(FanMode.PERFORMANCE)), writes(thisGame, QuickRowId.FAN, "Performance"))
        assertEquals(listOf(PowerWrite.Fan(FanMode.QUIET)), writes(allGames, QuickRowId.FAN, "Quiet"))
        assertEquals(listOf("Auto", "Quiet", "Balanced", "Performance", "Custom"), row(allGames, QuickRowId.FAN).choices.map { it.label })
    }

    @Test fun overlay() {
        assertEquals("Hide", row(thisGame, QuickRowId.OVERLAY).value)
        assertEquals(
            listOf(PowerWrite.Game(GameSettings(GAME, overlay = true)), PowerWrite.PerGameOn),
            writes(thisGame, QuickRowId.OVERLAY, "Show"),
        )
        assertEquals(listOf(PowerWrite.Overlay(true)), writes(allGames, QuickRowId.OVERLAY, "Show"))
        val own = thisGame.copy(perGame = true, overlay = true, games = mapOf(GAME to GameSettings(GAME, overlay = false)))
        assertEquals("Hide", row(own, QuickRowId.OVERLAY).value)
    }

    @Test fun aGamesOwnEntryShowsOnlyWhilePerGameSettingsAreOn() {
        val own = GameSettings(
            GAME, mode = GameMode.Of(PowerMode.MAX), share = FrameShare.HALF, priority = Priority.SMOOTH, park = false, overlay = true,
        )
        val s = thisGame.copy(games = mapOf(GAME to own))
        assertEquals(rows(thisGame).map { it.value }, rows(s).map { it.value })
        assertEquals(
            listOf(PowerWrite.Game(own.copy(mode = GameMode.Of(PowerMode.BALANCED))), PowerWrite.PerGameOn),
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
