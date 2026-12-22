package fi.voima.thor.power.games

import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.store.SavedSetup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BannerTest {
    private val hades = GameSettings("com.hades", mode = GameMode.Of(PowerMode.AUTO), share = FrameShare.HALF, fan = FanMode.PERFORMANCE)
    private val s = PowerSettings(perGame = true, games = mapOf(hades.pkg to hades))
    private val names = mapOf("com.hades" to "Hades")
    private fun text(before: String?, after: String?, settings: PowerSettings = s, hz: Int? = 120) =
        Banner.text(before, after, settings, hz) { names[it] ?: it }

    @Test fun aGameWithItsOwnSettingsNamesWhatApplies() {
        assertEquals("Hades · Auto 60 fps · Fan Performance", text(null, "com.hades"))
    }

    @Test fun leavingItSaysWhatAppliesAgain() {
        assertEquals("Back to Auto 120 fps", text("com.hades", null))
        assertEquals("Back to Auto 120 fps", text("com.hades", "com.other"))
    }

    @Test fun gamesWithoutTheirOwnSettingsShowNothing() {
        assertNull(text(null, "com.other"))
        assertNull(text("com.other", null))
    }

    @Test fun offWhenTheBannerOrPerGameIsOff() {
        assertNull(text(null, "com.hades", s.copy(banner = false)))
        assertNull(text(null, "com.hades", s.copy(perGame = false)))
    }

    @Test fun otherModes() {
        val setup = SavedSetup("q", "Quiet", emptyMap(), null)
        val g = GameSettings("com.g", mode = GameMode.Setup("q"))
        val st = PowerSettings(perGame = true, mode = PowerMode.BATTERY_SAVER, setups = listOf(setup), games = mapOf(g.pkg to g))
        assertEquals("com.g · Quiet", text(null, "com.g", st))
        assertEquals("Back to Battery saver", text("com.g", null, st))
        val stock = st.copy(games = mapOf("com.g" to GameSettings("com.g", mode = GameMode.Stock)))
        assertEquals("com.g · Stock", text(null, "com.g", stock))
    }

    @Test fun aShareNotOfferedRunsAsTheNearestFasterOne() {
        val g = hades.copy(share = FrameShare.QUARTER, fan = null)
        assertEquals("Hades · Auto 30 fps", text(null, "com.hades", s.copy(games = mapOf(g.pkg to g)), hz = 60))
    }
}
