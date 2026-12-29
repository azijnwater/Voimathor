package fi.voima.thor.power.helper

import fi.voima.thor.power.games.RateHoldCleanup
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenHoldTest {
    private val modes = listOf(ScreenMode(0, 60f), ScreenMode(1, 120f))

    private class FakeModes(
        private val list: List<ScreenMode>,
        var current: ModeSpecs,
        var reportedActiveHz: Float? = null,
        var ignoreFirstSetSpecs: Boolean = false,
        var stuckActiveHz: Float? = null,
    ) : ScreenModes {
        val forced = mutableListOf<Int>()
        val setCalls = mutableListOf<ModeSpecs>()

        override fun modes() = list
        override fun specs() = current
        override fun activeHz(): Float? = stuckActiveHz ?: reportedActiveHz ?: list.firstOrNull { it.id == current.mode }?.hz
        override fun setSpecs(specs: ModeSpecs): Boolean {
            setCalls += specs
            if (ignoreFirstSetSpecs && setCalls.size == 1) return true
            current = specs
            reportedActiveHz = list.firstOrNull { it.id == specs.mode }?.hz
            return true
        }
        override fun force(id: Int): Boolean {
            forced += id
            return true
        }
    }

    @Test fun releaseClearsOverrideAndRestoresGeneralSetting() {
        val screen = FakeModes(modes, ModeSpecs(1, false, 120f, 120f))
        val hold = ScreenHold(screen) { 60f to 60f }
        assertTrue(hold.release())
        assertEquals(listOf(-1), screen.forced)
        assertEquals(ModeSpecs(0, false, 60f, 60f), screen.current)
    }

    @Test fun releaseRetriesWhenFirstAttemptDoesNotTakeEffect() {
        val screen = FakeModes(modes, ModeSpecs(1, false, 120f, 120f), ignoreFirstSetSpecs = true)
        val hold = ScreenHold(screen) { 60f to 60f }
        assertTrue(hold.release())
        assertEquals(listOf(-1, -1), screen.forced)
        assertEquals(2, screen.setCalls.size)
        assertEquals(ModeSpecs(0, false, 60f, 60f), screen.current)
    }

    @Test fun releaseReturnsFalseWhenSurfaceFlingerStaysAtForcedRate() {
        val screen = FakeModes(modes, ModeSpecs(1, false, 120f, 120f), stuckActiveHz = 120f)
        val hold = ScreenHold(screen) { 60f to 60f }
        assertFalse(hold.release())
        assertEquals(listOf(-1, -1), screen.forced)
    }

    @Test fun startupCleanupSkipsWhenNotMarked() = runBlocking {
        var calls = 0
        val cleanup = RateHoldCleanup(marked = { false }, clear = { error("should not clear") }, release = { calls++; true })
        assertTrue(cleanup.runUntilClear())
        assertEquals(0, calls)
    }

    @Test fun startupCleanupRetriesUntilVerifiedThenClearsMark() = runBlocking {
        var marked = true
        var attempts = 0
        val waits = mutableListOf<Long>()
        val cleanup = RateHoldCleanup(
            marked = { marked },
            clear = { marked = false },
            release = { ++attempts >= 3 },
            waitMs = { waits += it },
        )
        assertTrue(cleanup.runUntilClear())
        assertFalse(marked)
        assertEquals(3, attempts)
        assertEquals(listOf(1_000L, 3_000L), waits)
    }
}
