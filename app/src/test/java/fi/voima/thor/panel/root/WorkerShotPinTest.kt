package fi.voima.thor.panel.root

import java.time.Duration
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** The worker stays for a screenshot that isn't saved yet, also when the screen goes off. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WorkerShotPinTest {
    private val shots = PanelWorkerMain.shots

    @After fun letGo() {
        shots.remove(1)
        shots.remove(2)
    }

    private fun later(seconds: Long) = ShadowSystemClock.advanceBy(Duration.ofSeconds(seconds))

    @Test fun aScreenshotKeepsTheWorkerUntilItIsSaved() {
        assertFalse(PanelWorkerMain.isPinned())
        shots.keep(1, emptyList())
        later(30)
        assertTrue(PanelWorkerMain.isPinned())
        shots.remove(1)
        assertFalse(PanelWorkerMain.isPinned())
    }

    @Test fun aSaveThatHangsDoesNotKeepTheWorkerForGood() {
        shots.keep(1, emptyList())
        later(50)
        shots.keep(2, emptyList())
        later(50)
        assertTrue("the second one still has time", PanelWorkerMain.isPinned())
        later(11)
        assertFalse(PanelWorkerMain.isPinned())
    }
}
