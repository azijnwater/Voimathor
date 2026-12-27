package fi.voima.thor.replay

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.waitUntil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Whether a sound of our own would end up in a clip. */
@RunWith(RobolectricTestRunner::class)
class ReplayRunningTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    @Before fun fresh() {
        ctx.getSharedPreferences("voima_replay", Context.MODE_PRIVATE).edit().clear().commit()
        ReplaySettings.resetForTest()
    }

    @After fun clean() = fresh()

    @Test fun offIsNotRunning() = assertEquals(false, Replay.get(ctx).running)

    @Test fun onButNotLookedAtYetIsNotKnown() {
        val replay = Replay.get(ctx)
        replay.setEnabled(true)
        assertEquals(null, replay.running)
    }

    @Test fun recordingIsRunning() {
        val replay = Replay.get(ctx)
        replay.recordIntoForTest(SegmentRing.inMemory(1_000_000L))
        assertEquals(true, replay.running)
    }

    @Test fun pausedWithTheTopScreenOffIsNotRunning() {
        val replay = Replay.get(ctx)
        replay.setEnabled(true)
        replay.setTopScreenOn(false)
        waitUntil("replay to pause") { replay.status.value.state == ReplayState.Paused }
        assertEquals(false, replay.running)
    }
}
