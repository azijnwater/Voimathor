package fi.voima.thor.panel.service

import android.app.Application
import android.app.NotificationManager
import android.os.Binder
import android.os.Looper
import android.os.Parcel
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.panel.root.PanelWorkerClient
import fi.voima.thor.panel.root.ScreenRecordState
import fi.voima.thor.panel.root.WorkerProtocol
import fi.voima.thor.waitUntil
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** The recording notification counts by itself, so following a recording must not post it again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RecordingNotificationTest {
    private class RecordingWorker : Binder() {
        val polls = AtomicInteger()
        @Volatile var recording = false

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            data.enforceInterface(WorkerProtocol.DESCRIPTOR)
            reply?.writeNoException()
            when (code) {
                WorkerProtocol.TX_PING -> reply?.writeInt(WorkerProtocol.PROTOCOL_VERSION)
                WorkerProtocol.TX_REGISTER_CLIENT -> reply?.writeInt(1)
                WorkerProtocol.TX_START_SCREEN_RECORD -> {
                    recording = true
                    reply?.writeInt(1)
                    reply?.let(::writeState)
                }
                WorkerProtocol.TX_GET_SCREEN_RECORD_STATE -> {
                    polls.incrementAndGet()
                    reply?.let(::writeState)
                }
                else -> reply?.writeInt(0)
            }
            return true
        }

        private fun writeState(reply: Parcel) {
            reply.writeInt(if (recording) 1 else 0)
            reply.writeInt(ScreenRecordState.RECORD_TARGET_TOP)
            reply.writeLong(polls.get() * 2_000L)
            reply.writeString(null)
            reply.writeString(null)
            reply.writeInt(1)
            reply.writeInt(1)
        }
    }

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val worker = RecordingWorker()
    private val client = PanelWorkerClient(app, RootClient(transport = { PanelWorkerClient.onBinderReceived(worker); null }))

    @After fun dropWorker() {
        ThorPanelService.recordingPollIntervalMs = ThorPanelService.RECORDING_POLL_INTERVAL_MS
        client.shutdown()
    }

    private fun until(what: String, done: () -> Boolean) {
        waitUntil(what, seconds = 20, between = shadowOf(Looper.getMainLooper())::idle, done = done)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun posted() = shadowOf(app.getSystemService(NotificationManager::class.java))
        .getNotification(ThorPanelService.NOTIFICATION_ID)

    @Test fun followingARecordingLeavesItsNotificationAlone() {
        ThorPanelService.recordingPollIntervalMs = 25L
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        assertNotNull(client.ensureConnected())
        val runtime = PanelRuntime.get(app)
        val service = Robolectric.buildService(ThorPanelService::class.java).create()
        try {
            runtime.callbacks.onStartScreenRecord(ScreenRecordState.RECORD_TARGET_TOP)
            until("the recording to start") { runtime.recordingState.value.recording }
            val atStart = posted()
            assertEquals("Screen Recording", shadowOf(atStart).contentTitle.toString())

            until("two polls") { runtime.recordingState.value.elapsedMs >= 4_000L }
            assertSame("the notification posted at the start", atStart, posted())

            worker.recording = false
            until("the stop") { !runtime.recordingState.value.recording }
            assertEquals(ThorPanelService.IDLE_NOTIFICATION_TITLE, shadowOf(posted()).contentTitle.toString())
        } finally {
            service.destroy()
        }
    }
}
