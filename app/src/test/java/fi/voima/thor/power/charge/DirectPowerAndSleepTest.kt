package fi.voima.thor.power.charge

import android.app.Application
import android.content.Intent
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.BinderTransport
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.sleep.Item
import fi.voima.thor.sleep.SleepSettings
import fi.voima.thor.sleep.VoimaSleep
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import java.time.Duration
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The screen goes off on the charger with Direct Power Supply on: the app's own limit, sleep, lid guard and panel at once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DirectPowerAndSleepTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val rootCmds: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val runtime get() = PanelRuntime.get(app)
    private val host get() = VoimaSleep.host(app)

    private var directPower: Boolean
        get() = Settings.System.getInt(app.contentResolver, DIRECT, -1) == 1
        set(on) { Settings.System.putInt(app.contentResolver, DIRECT, if (on) 1 else 0) }
    private val interrupted get() = runtime.prefs.chargingSeparationInterrupted

    @Before fun setUp() {
        // On an unknown device root may not write the setting.
        ShadowBuild.setModel("AYN Thor")
        ShadowBuild.setSystemOnChipModel("QCS8550")
        RootClient.shared.transport = RootTransport { cmd ->
            rootCmds += cmd
            Regex("settings put system $DIRECT '?([01])").find(cmd)?.let { directPower = it.groupValues[1] == "1" }
            when {
                cmd == "echo 1" -> "1"
                cmd.startsWith("dumpsys deviceidle force-idle deep") -> "Now forced in to deep idle mode"
                else -> ""
            }.toByteArray()
        }
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        directPower = false
        @Suppress("DEPRECATION")
        app.sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, 85).putExtra(BatteryManager.EXTRA_SCALE, 100)
                .putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_AC),
        )
        VoimaSleep.reset(app)
        ChargeLimiter.get(app).start()
        settle()
    }

    @After fun tearDown() {
        screen(on = true)
        ChargeLimiter.get(app).setCap(ChargeCap.OFF)
        settle()
        VoimaSleep.reset(app)
        settle()
        RootClient.shared.transport = BinderTransport
    }

    private fun settle() = repeat(3) {
        shadowOf(Looper.getMainLooper()).idle()
        val done = CountDownLatch(2)
        runtime.prefs.writeAsync { done.countDown() }
        Handler(host.lidLooper).post { Handler(host.cycleLooper).post { done.countDown() } }
        assertTrue(done.await(20, TimeUnit.SECONDS))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun pass(ms: Long) = repeat((ms / 250).toInt()) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250))
        shadowOf(host.lidLooper).idle()
        settle()
    }

    private fun screen(on: Boolean) {
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(on)
        app.sendBroadcast(Intent(if (on) Intent.ACTION_SCREEN_ON else Intent.ACTION_SCREEN_OFF))
        settle()
    }

    private fun lid(close: Boolean) {
        Handler(host.lidLooper).post { host.lidGuard.lidChanged(close) }
        settle()
    }

    private fun sleepWith(settings: SleepSettings) {
        VoimaSleep.replaceSettings(app, settings.copy(enabled = true, deepDoze = true, locationOff = false))
        settle()
    }

    private fun waitForOff() {
        repeat(40) { if (!interrupted) pass(250) }
        assertTrue("never off in between", interrupted && !directPower)
    }

    private fun count(part: String) = synchronized(rootCmds) { rootCmds.count { part in it } }

    private fun assertOnAgain() {
        assertTrue("the setting", directPower)
        assertFalse(interrupted)
    }

    @Test fun theSleepGoesOnWhileItIsTurnedOffAndOn() {
        sleepWith(SleepSettings())
        ChargeLimiter.get(app).setCap(ChargeCap.P80)
        settle()
        assertTrue("the limit is reached", directPower)
        screen(on = false)
        assertEquals(1, count("force-idle deep"))
        waitForOff()
        pass(30_000)
        assertOnAgain()
        assertTrue(host.record.active)
        assertTrue(Item.DEEP_DOZE in host.record.changes)
        screen(on = true)
        assertOnAgain()
        assertFalse(host.record.active)
        assertTrue("sleep gave everything back", host.record.changes.isEmpty())
    }

    @Test fun aWakeInTheMiddleGivesBothBack() {
        sleepWith(SleepSettings())
        directPower = true
        settle()
        screen(on = false)
        waitForOff()
        screen(on = true)
        assertOnAgain()
        assertTrue(host.record.changes.isEmpty())
        pass(30_000)
        assertOnAgain()
    }

    @Test fun aClosedLidThatPausesItInTheMiddleKeepsItOffUntilItOpens() {
        sleepWith(SleepSettings(lidCharge = true))
        directPower = true
        settle()
        screen(on = false)
        waitForOff()
        lid(close = true)
        pass(30_000)
        assertFalse("on under the closed lid", directPower)
        assertTrue(Item.CHARGING_SEPARATION in host.record.changes)
        assertFalse(interrupted)
        lid(close = false)
        assertOnAgain()
        screen(on = true)
        assertOnAgain()
    }

    /** The second look 2 s after the lid closed sends the screen off once more. Only that screen-off counts then. */
    @Test fun theSecondLookAtAClosedLidLeavesItOn() {
        sleepWith(SleepSettings(lidStayAsleep = true))
        ChargeLimiter.get(app).setCap(ChargeCap.P80)
        settle()
        lid(close = true)
        screen(on = false)
        pass(500)
        screen(on = true)
        assertEquals("too soon after the last key", 1, count("input keyevent 223"))
        pass(2_500)
        assertEquals(2, count("input keyevent 223"))
        screen(on = false)
        waitForOff()
        pass(30_000)
        assertOnAgain()
        assertTrue("the same sleep goes on", host.record.active)
        lid(close = false)
        assertOnAgain()
    }

    private companion object {
        const val DIRECT = "is_charging_separation"
    }
}
