package fi.voima.thor.panel.service

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AynKeyReceiverTest {

    private lateinit var app: Application
    private lateinit var receiver: AynKeyReceiver

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        receiver = AynKeyReceiver()
        // The panel answers the AYN button only on a Thor.
        ShadowBuild.setModel("AYN Thor")
        ShadowBuild.setSystemOnChipModel("QCS8550")
        ThorPanelService.isRunning = false
        DirectBootOnboarding.setDone(app, false)
        shadowOf(app).clearStartedServices()
    }

    @After
    fun tearDown() {
        ThorPanelService.isRunning = false
        DirectBootOnboarding.setDone(app, false)
    }

    @Test
    fun ignoresEventWhenOnboardingNotDone() {
        val intent = Intent(ThorPanelService.ACTION_AYN_BUTTON_KEY_EVENT).apply {
            putExtra(ThorPanelService.EXTRA_KEY_ACTION_DOWN, false)
            putExtra(ThorPanelService.EXTRA_KEY_IS_LONG_PRESS, false)
        }
        receiver.onReceive(app, intent)
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun ignoresUnrelatedActions() {
        DirectBootOnboarding.setDone(app, true)
        receiver.onReceive(app, Intent("fi.voima.thor.UNRELATED"))
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun skipsForwardingWhenServiceIsAlreadyRunning() {
        DirectBootOnboarding.setDone(app, true)
        ThorPanelService.isRunning = true

        val intent = Intent(ThorPanelService.ACTION_AYN_BUTTON_KEY_EVENT).apply {
            putExtra(ThorPanelService.EXTRA_KEY_ACTION_DOWN, false)
            putExtra(ThorPanelService.EXTRA_KEY_IS_LONG_PRESS, false)
        }
        receiver.onReceive(app, intent)
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun forwardsExtrasWhenStoppedAndOnboardingDone() {
        DirectBootOnboarding.setDone(app, true)
        ThorPanelService.isRunning = false

        val intent = Intent(ThorPanelService.ACTION_AYN_BUTTON_KEY_EVENT).apply {
            putExtra(ThorPanelService.EXTRA_KEY_ACTION_DOWN, true)
            putExtra(ThorPanelService.EXTRA_ALT_IS_LONG_PRESS, true)
        }
        receiver.onReceive(app, intent)

        val started = shadowOf(app).nextStartedService
        assertNotNull(started)
        assertEquals(ThorPanelService::class.java.name, started.component?.className)
        assertEquals(ThorPanelService.ACTION_HARDWARE_KEY, started.action)
        assertTrue(started.getBooleanExtra(ThorPanelService.EXTRA_KEY_ACTION_DOWN, false))
        assertTrue(started.getBooleanExtra(ThorPanelService.EXTRA_KEY_IS_LONG_PRESS, false))
    }

    @Test
    fun defaultsMissingExtrasToFalse() {
        DirectBootOnboarding.setDone(app, true)
        ThorPanelService.isRunning = false

        receiver.onReceive(app, Intent(ThorPanelService.ACTION_AYN_BUTTON_KEY_EVENT))

        val started = shadowOf(app).nextStartedService
        assertNotNull(started)
        assertFalse(started.getBooleanExtra(ThorPanelService.EXTRA_KEY_ACTION_DOWN, true))
        assertFalse(started.getBooleanExtra(ThorPanelService.EXTRA_KEY_IS_LONG_PRESS, true))
    }
}
