package fi.voima.thor.panel.root

import android.os.Binder
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelWorkerClientTest {

    @Test
    fun binderWithNoSpawnWaitingIsRejectedSoTheWorkerExits() {
        // A worker that hands off after its spawn gave up must not be published to later callers.
        assertFalse(PanelWorkerClient.onBinderReceived(Binder()))
    }
}
