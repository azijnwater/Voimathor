package fi.voima.thor.panel.service

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import org.junit.After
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** What the panel does each time the screen goes off, which on a handheld is many times a day and right before sleep. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ScreenOffWorkTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val before = RootClient.shared.transport
    /** Who asked for a worker, one line for each start. */
    private val workerStarts = CopyOnWriteArrayList<String>()

    @After fun restore() { RootClient.shared.transport = before }

    private fun startsAtScreenOff(locked: Boolean): List<String> {
        shadowOf(ctx.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(locked)
        RootClient.shared.transport = RootTransport { command ->
            if ("launch_panel_worker" in command) {
                workerStarts += Thread.getAllStackTraces().values
                    .first { stack -> stack.any { it.className == RootClient::class.java.name && it.methodName == "runScript" || it.methodName.startsWith("runScript-") } }
                    .filter { "fi.voima" in it.className && ".root." !in it.className }.take(3)
                    .joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}" }
                throw IllegalStateException("no worker in this test")
            }
            null
        }
        val runtime = PanelRuntime.get(ctx)
        val service = Robolectric.buildService(ThorPanelService::class.java).create()
        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            val written = CountDownLatch(1)
            runtime.prefs.writeAsync { written.countDown() }
            assertTrue(written.await(20, TimeUnit.SECONDS))
        }
        try {
            // The start tries root again after 5 and 30 s; those reads are not the screen's.
            repeat(3) {
                settle()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(35))
            }
            settle()
            ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
            workerStarts.clear()
            ctx.sendOrderedBroadcast(Intent(Intent.ACTION_SCREEN_OFF), null)
            settle()
            return workerStarts.toList()
        } finally {
            service.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** Only a PIN or password is typed on the lock screen, so only then the keyboard has to be free. */
    @Test fun withoutAScreenLockNoRootProcessStarts() = assertEquals(emptyList<String>(), startsAtScreenOff(locked = false))

    @Test fun withAScreenLockTheKeyboardIsAskedAbout() = assertEquals(1, startsAtScreenOff(locked = true).size)
}
