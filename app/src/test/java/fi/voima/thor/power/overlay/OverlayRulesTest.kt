package fi.voima.thor.power.overlay

import android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
import android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.OverlayPosition
import fi.voima.thor.power.store.PowerSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayRulesTest {
    private fun visible(s: PowerSettings, game: String? = GAME, grant: Boolean = true, preview: Boolean = false) =
        OverlayRules.overlayVisible(powerState(s, game, grant), preview)

    @Test fun showsWithTheSwitchAndAGameInFront() {
        assertTrue(visible(PowerSettings(overlay = true)))
        assertFalse(visible(PowerSettings(overlay = false)))
        assertFalse(visible(PowerSettings(overlay = true), game = null))
        assertFalse(visible(PowerSettings(overlay = true), grant = false))
    }

    @Test fun aGamesOwnFieldWinsOverTheSwitch() {
        val show = PowerSettings(perGame = true, overlay = false, games = mapOf(GAME to GameSettings(GAME, overlay = true)))
        val hide = PowerSettings(perGame = true, overlay = true, games = mapOf(GAME to GameSettings(GAME, overlay = false)))
        assertTrue(visible(show))
        assertFalse(visible(hide))
        assertFalse(visible(show.copy(perGame = false)))
        assertTrue(visible(hide.copy(perGame = false)))
    }

    @Test fun previewShowsWithoutAGameButNeedsTheGrant() {
        assertTrue(visible(PowerSettings(overlay = false), game = null, preview = true))
        assertFalse(visible(PowerSettings(overlay = true), game = null, grant = false, preview = true))
    }

    @Test fun shortcutIsWatchedWhileQuickMenuIsOnAndAGameIsInFront() {
        val s = PowerSettings(quickMenu = true, shortcut = listOf(314, 315))
        assertEquals(setOf(314, 315), OverlayRules.shortcutToWatch(powerState(s)))
        assertEquals(emptySet<Int>(), OverlayRules.shortcutToWatch(powerState(s, game = null)))
        assertEquals(emptySet<Int>(), OverlayRules.shortcutToWatch(powerState(s.copy(quickMenu = false))))
    }

    @Test fun quickMenuNeedsTheSwitchAGameAndTheGrant() {
        val s = PowerSettings(quickMenu = true)
        assertTrue(OverlayRules.quickMenuAllowed(powerState(s)))
        assertFalse(OverlayRules.quickMenuAllowed(powerState(s, game = null)))
        assertFalse(OverlayRules.quickMenuAllowed(powerState(s.copy(quickMenu = false))))
        assertFalse(OverlayRules.quickMenuAllowed(powerState(s, overlayGrant = false)))
    }

    @Test fun keepsTheOverlayOnScreen() {
        assertEquals(OverlayPosition(1720, 0), OverlayRules.keepOnScreen(OverlayPosition(1900, -40), 200, 60, 1920, 1080))
        assertEquals(OverlayPosition(0, 1020), OverlayRules.keepOnScreen(OverlayPosition(-5, 2000), 200, 60, 1920, 1080))
        assertEquals(OverlayPosition(300, 400), OverlayRules.keepOnScreen(OverlayPosition(300, 400), 200, 60, 1920, 1080))
        assertEquals(OverlayPosition(0, 0), OverlayRules.keepOnScreen(OverlayPosition(50, 50), 3000, 2000, 1920, 1080))
    }

    @Test fun comboGateIgnoresASecondFireWithin500Ms() {
        val g = ComboGate()
        assertTrue(g.accept(1000))
        assertFalse(g.accept(1499))
        assertTrue(g.accept(1500))
    }

    @Test fun windowFlags() {
        val overlay = WindowSpec.overlay(10, 20, preview = false).flags(shown = true)
        assertTrue(overlay and FLAG_NOT_FOCUSABLE != 0)
        assertTrue(overlay and FLAG_NOT_TOUCHABLE != 0)
        assertTrue(overlay and FLAG_LAYOUT_NO_LIMITS != 0)
        val preview = WindowSpec.overlay(10, 20, preview = true).flags(shown = true)
        assertEquals(0, preview and FLAG_NOT_TOUCHABLE)
        assertTrue(preview and FLAG_NOT_FOCUSABLE != 0)

        val banner = WindowSpec.banner(60).flags(shown = true)
        assertTrue(banner and FLAG_NOT_FOCUSABLE != 0)
        assertTrue(banner and FLAG_NOT_TOUCHABLE != 0)

        val menu = WindowSpec.quickMenu
        assertEquals(0, menu.flags(shown = true) and FLAG_NOT_FOCUSABLE)
        assertTrue(menu.flags(shown = true) and FLAG_DIM_BEHIND != 0)
        val hidden = menu.flags(shown = false)
        assertTrue(hidden and FLAG_NOT_FOCUSABLE != 0)
        assertTrue(hidden and FLAG_NOT_TOUCHABLE != 0)
        assertEquals(0, hidden and FLAG_DIM_BEHIND)
    }

    @Test fun onlyNoticesStayOutOfCaptures() {
        assertFalse(WindowSpec.inCaptures(WindowSpec.banner(60).title))
        assertTrue(WindowSpec.inCaptures(WindowSpec.overlay(10, 20, preview = false).title))
        assertTrue(WindowSpec.inCaptures(WindowSpec.quickMenu.title))
        assertTrue(WindowSpec.inCaptures(null))
    }
}
