package fi.voima.thor.replay

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReplayForegroundSeedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun seedSetsForegroundWhenNoLiveEventArrived() {
        val replay = Replay.get(context)
        replay.seedForegroundApp("com.example.gameA")
        assertEquals("com.example.gameA", replay.currentForegroundAppForTest())
    }

    @Test fun seedDoesNotResurrectExitedGameAfterLiveNullEvent() {
        val replay = Replay.get(context)
        replay.setForegroundApp("com.example.gameA")
        replay.setForegroundApp(null)

        // A stale VoimaPower snapshot from Replay.start() must not overwrite the live game exit.
        replay.seedForegroundApp("com.example.gameA")
        assertNull(replay.currentForegroundAppForTest())
    }

    @Test fun seedDoesNotOverwriteConcurrentForegroundSwitch() {
        val replay = Replay.get(context)
        replay.setForegroundApp("com.example.gameB")

        replay.seedForegroundApp("com.example.gameA")
        assertEquals("com.example.gameB", replay.currentForegroundAppForTest())
    }
}
