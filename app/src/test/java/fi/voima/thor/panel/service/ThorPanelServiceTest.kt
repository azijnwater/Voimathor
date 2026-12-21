package fi.voima.thor.panel.service

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.root.ScreenRecordState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ThorPanelServiceTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        ThorPanelService.onForegroundStarted = null
        ThorPanelService.isRunning = false
    }

    @After
    fun tearDown() {
        ThorPanelService.onForegroundStarted = null
        ThorPanelService.isRunning = false
    }

    @Test
    fun idleNotificationIsOneLineVoimathorRunningWithNoBodyText() {
        ThorPanelService.ensureNotificationChannel(app)
        val nm = app.getSystemService(NotificationManager::class.java)
        val channel = nm.getNotificationChannel(ThorPanelService.CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertFalse(channel.canShowBadge())

        val notification = ThorPanelService.buildIdleNotification(app)
        assertEquals(
            ThorPanelService.IDLE_NOTIFICATION_TITLE,
            notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
        )
        assertNull(notification.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertTrue((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0)
        assertNotNull(notification.contentIntent)
    }

    @Test
    fun recordingNotificationHasChronometerAndStopAction() {
        val recState = ScreenRecordState(
            recording = true,
            targetMode = ScreenRecordState.RECORD_TARGET_BOTH,
            elapsedMs = 12_000L,
        )
        val notification = ThorPanelService.buildRecordingNotification(app, recState)
        assertTrue(notification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false))
        assertEquals(
            "Recording both screens",
            notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        )
        assertNotNull(notification.actions)
        assertEquals(1, notification.actions.size)
        assertEquals("Stop Recording", notification.actions[0].title?.toString())
    }

    @Test
    fun onCreateStartsForegroundAndInvokesOnForegroundStartedHook() {
        var hookContext: Context? = null
        ThorPanelService.onForegroundStarted = { ctx -> hookContext = ctx }

        val controller = Robolectric.buildService(ThorPanelService::class.java)
        val service = controller.create().get()
        try {
            assertTrue(ThorPanelService.isRunning)
            assertNotNull(hookContext)
            val shadowService = shadowOf(service)
            val fgNotification = shadowService.lastForegroundNotification
            assertNotNull(fgNotification)
            assertEquals(
                ThorPanelService.IDLE_NOTIFICATION_TITLE,
                fgNotification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            )
            assertNull(fgNotification.extras.getCharSequence(Notification.EXTRA_TEXT))
        } finally {
            controller.destroy()
        }
        assertFalse(ThorPanelService.isRunning)
    }

    @Test
    fun actionIntentParserMapsAllExplicitServiceActions() {
        assertEquals(PanelServiceAction.START, PanelServiceAction.fromIntent(Intent(ThorPanelService.ACTION_START)))
        assertEquals(PanelServiceAction.TOGGLE_OVERLAY, PanelServiceAction.fromIntent(Intent(ThorPanelService.ACTION_TOGGLE_OVERLAY)))
        assertEquals(PanelServiceAction.SHOW_OVERLAY, PanelServiceAction.fromIntent(Intent(ThorPanelService.ACTION_SHOW_OVERLAY)))
        assertEquals(PanelServiceAction.SHOW_MODE, PanelServiceAction.fromIntent(Intent(ThorPanelService.ACTION_SHOW_MODE)))
        assertEquals(PanelServiceAction.SHOW_SETTINGS, PanelServiceAction.fromIntent(Intent(ThorPanelService.ACTION_SHOW_SETTINGS)))
        assertEquals(PanelServiceAction.HIDE_OVERLAY, PanelServiceAction.fromIntent(Intent(ThorPanelService.ACTION_HIDE_OVERLAY)))
        assertEquals(PanelServiceAction.STOP_SCREEN_RECORD, PanelServiceAction.fromIntent(Intent(ThorPanelService.ACTION_STOP_SCREEN_RECORD)))
        assertEquals(PanelServiceAction.HARDWARE_KEY, PanelServiceAction.fromIntent(Intent(ThorPanelService.ACTION_HARDWARE_KEY)))
        assertNull(PanelServiceAction.fromIntent(Intent("fi.voima.thor.UNKNOWN")))
        assertNull(PanelServiceAction.fromIntent(null))
    }

    @Test
    fun startCommandOnRunningServiceReinvokesOnForegroundStartedHook() {
        var calls = 0
        ThorPanelService.onForegroundStarted = { calls++ }

        val controller = Robolectric.buildService(ThorPanelService::class.java)
        val service = controller.create().get()
        try {
            assertEquals(1, calls)
            service.onStartCommand(Intent(ThorPanelService.ACTION_START), 0, 1)
            assertEquals(2, calls)
        } finally {
            controller.destroy()
        }
    }
}
