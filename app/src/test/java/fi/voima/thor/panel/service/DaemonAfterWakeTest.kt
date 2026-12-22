package fi.voima.thor.panel.service

import android.app.Application
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.root.PanelDaemonClient
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The daemon runs outside the app and can end on its own. Here it never answers, as after it ended. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DaemonAfterWakeTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val runtime = PanelRuntime.get(app)

    private fun finishWrites() {
        val done = CountDownLatch(1)
        runtime.prefs.writeAsync(done::countDown)
        assertTrue(done.await(20, TimeUnit.SECONDS))
    }

    private fun screenOn() {
        shadowOf(app).registeredReceivers
            .filter { it.intentFilter.hasAction(Intent.ACTION_SCREEN_ON) }
            .forEach { it.broadcastReceiver.onReceive(app, Intent(Intent.ACTION_SCREEN_ON)) }
        shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)
        finishWrites()
    }

    @Test fun wakingTheThorStartsADaemonThatIsGone() {
        val service = Robolectric.buildService(ThorPanelService::class.java).create()
        try {
            finishWrites()
            val before = runtime.bridge.daemon.startAttempts
            ShadowSystemClock.advanceBy(Duration.ofSeconds(2)) // tries are 1.5 s apart
            screenOn()
            assertEquals("one try per wake", before + 1, runtime.bridge.daemon.startAttempts)
        } finally {
            service.destroy()
        }
    }

    /** The client's own flag, as it goes when a call finds the daemon gone. */
    @Suppress("UNCHECKED_CAST")
    private fun daemonConnected(on: Boolean) {
        val field = PanelDaemonClient::class.java.getDeclaredField("_connection").apply { isAccessible = true }
        (field.get(runtime.bridge.daemon) as MutableStateFlow<Boolean>).value = on
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun aDaemonThatEndsWhileTheScreenIsOnIsStartedAgainButNotInALoop() {
        val service = Robolectric.buildService(ThorPanelService::class.java).create()
        try {
            repeat(6) {
                finishWrites()
                shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.SECONDS)
            }
            finishWrites()
            val before = runtime.bridge.daemon.startAttempts

            daemonConnected(true)
            daemonConnected(false)
            shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)
            finishWrites()
            assertEquals(before + 1, runtime.bridge.daemon.startAttempts)

            daemonConnected(true)
            daemonConnected(false)
            shadowOf(Looper.getMainLooper()).idleFor(4, TimeUnit.SECONDS)
            finishWrites()
            assertEquals("the second loss waits", before + 1, runtime.bridge.daemon.startAttempts)
        } finally {
            daemonConnected(false)
            service.destroy()
        }
    }

    /** Root can answer late after a start. Two more tries, then it waits for the next wake. */
    @Test fun aStartThatFailsIsTriedAgainTwice() {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        val before = runtime.bridge.daemon.startAttempts
        val service = Robolectric.buildService(ThorPanelService::class.java).create()
        try {
            repeat(6) {
                finishWrites()
                shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.SECONDS)
            }
            finishWrites()
            assertEquals(before + 3, runtime.bridge.daemon.startAttempts)
        } finally {
            service.destroy()
        }
    }
}
