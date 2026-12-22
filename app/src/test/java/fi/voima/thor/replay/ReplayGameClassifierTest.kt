package fi.voima.thor.replay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Unit tests for [ReplayGameClassifier] and [ReplayTileLook] in [ReplayMode.GAMES_ONLY]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ReplayGameClassifierTest {
    private val self = "fi.voima.thor"
    private val homes = setOf("com.cocoon.launcher", "com.android.launcher3")
    private val userGames = setOf("org.emulator.custom", "com.indie.port")

    private fun check(pkg: String?): Boolean = ReplayGameClassifier.isGame(
        pkg = pkg,
        selfPackage = self,
        homePackages = homes,
        userGames = userGames + "com.cocoon.launcher", // a launcher never counts, even if listed
    )

    @Test fun excludesNullSelfAndLaunchersEvenIfListed() {
        assertFalse(check(null))
        assertFalse(check(""))
        assertFalse(check(self))
        assertFalse(check("com.cocoon.launcher"))
        assertFalse(check("com.android.launcher3"))
    }

    @Test fun includesOnlyYourGames() {
        assertTrue(check("org.emulator.custom"))
        assertTrue(check("com.indie.port"))
        // An app Android tags as a game still needs to be in Your games.
        assertFalse(check("com.android.nativegame"))
    }

    @Test fun excludesOrdinaryNonGameApps() {
        assertFalse(check("com.android.chrome"))
        assertFalse(check("com.google.android.youtube"))
        assertFalse(check("com.discord"))
    }

    @Test fun waitingForGameTileIsUnlitAndOffersNoSaveChoices() {
        val prefs = ReplayPrefs(enabled = true, mode = ReplayMode.GAMES_ONLY, length = ClipLength.M1)
        val status = ReplayStatus(ReplayState.WaitingForGame, saving = false)
        assertEquals(ReplayTileLook("Replay ready", false), ReplayTileLook.of(status, prefs))
        assertEquals(emptyList<ClipLength>(), ReplayTileLook.saveChoices(status, prefs))
    }

    @Test fun modeChangePreservesSameCaptureAs() {
        val a = ReplayPrefs(enabled = true, mode = ReplayMode.ALWAYS)
        val b = a.copy(mode = ReplayMode.GAMES_ONLY)
        assertTrue(a.sameCaptureAs(b))
    }
}
