package fi.voima.thor.sleep

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.BinderTransport
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.waitUntil
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowBuild
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Collections

/** The facade as the app wires it: the clock hooks reach the app, and nothing runs before setup is finished. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class VoimaSleepTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val power = ctx.getSystemService(PowerManager::class.java)
    private val calls: MutableList<Pair<String, Context>> = Collections.synchronizedList(mutableListOf())
    private val appSleep = VoimaSleep.onSleepStarted
    private val appWake = VoimaSleep.onRealWake

    @Before fun setUp() {
        // Sleep starts only on a Thor.
        ShadowBuild.setModel("AYN Thor")
        ShadowBuild.setSystemOnChipModel("QCS8550")
        RootClient.shared.transport = RootTransport { null }
        VoimaSettings.resetForTest()
        shadowOf(power).setIsInteractive(true)
        @Suppress("DEPRECATION")
        ctx.sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, 80).putExtra(BatteryManager.EXTRA_SCALE, 100),
        )
    }

    @After fun tearDown() {
        VoimaSleep.onSleepStarted = appSleep
        VoimaSleep.onRealWake = appWake
        RootClient.shared.transport = BinderTransport
        VoimaSettings.resetForTest()
    }

    @Test fun theAppRegistersTheClockHooks() {
        // VoimaApp.onCreate ran for this test's application.
        assertNotNull(appSleep)
        assertNotNull(appWake)
    }

    @Test fun hooksFireWithTheApplicationOnlyOnceSetupIsFinished() {
        VoimaSleep.onSleepStarted = { calls += "sleep" to it }
        VoimaSleep.onRealWake = { calls += "wake" to it }

        // With no root here a switch would wait out its confirm and outlast the wait.
        VoimaSleep.setLocationOff(ctx, false)
        VoimaSleep.setWifiOff(ctx, false)
        VoimaSleep.setBluetoothOff(ctx, false)
        VoimaSleep.setBatterySaverOn(ctx, false)
        VoimaSleep.setDeepDoze(ctx, false)
        // Before setup the switch only stores the choice: a screen-off does nothing.
        VoimaSleep.setEnabled(ctx, true)
        VoimaSleep.start(ctx)
        screen(on = false)
        screen(on = true)
        settle()
        assertTrue(calls.toString(), calls.isEmpty())

        VoimaSettings.get(ctx).update { it.copy(onboardingDone = true) }
        VoimaSleep.start(ctx)
        settle()
        screen(on = false)
        waitUntil("sleep", between = ::idle) { calls.any { it.first == "sleep" } }
        screen(on = true)
        waitUntil("the wake", between = ::idle) { calls.any { it.first == "wake" } }

        assertEquals(listOf("sleep", "wake"), calls.map { it.first })
        calls.forEach { assertSame(ctx.applicationContext, it.second) }
    }

    private fun screen(on: Boolean) {
        shadowOf(power).setIsInteractive(on)
        ctx.sendBroadcast(Intent(if (on) Intent.ACTION_SCREEN_ON else Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Waits until both sleep threads have handled everything posted so far, lid first. */
    private fun settle() {
        idle()
        val host = VoimaSleep.host(ctx)
        val done = CountDownLatch(1)
        Handler(host.lidLooper).post { Handler(host.cycleLooper).post { done.countDown() } }
        assertTrue("sleep threads stuck", done.await(10, TimeUnit.SECONDS))
        idle()
    }
}
