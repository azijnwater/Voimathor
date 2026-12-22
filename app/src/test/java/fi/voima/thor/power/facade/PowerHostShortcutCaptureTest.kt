package fi.voima.thor.power.facade

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.helper.HelperClient
import fi.voima.thor.core.helper.HelperConnector
import fi.voima.thor.core.helper.HelperOwner
import fi.voima.thor.core.helper.PipeLink
import fi.voima.thor.core.helper.Request
import fi.voima.thor.core.helper.Wire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PowerHostShortcutCaptureTest {
    @Test fun resetStopsActiveCaptureAndIgnoresALateChord() {
        val link = PipeLink()
        val requests = LinkedBlockingQueue<Request>()
        val helper = thread(isDaemon = true) {
            link.helperIn.bufferedReader().useLines { lines ->
                for (line in lines) {
                    requests.add(Request.decode(line))
                    link.helperOut.write((Wire.ok() + "\n").toByteArray())
                    link.helperOut.flush()
                }
            }
        }
        val client = HelperClient(HelperConnector { link }, schedule = { _, start -> start() })
        client.start(HelperOwner.POWER)
        try {
            val host = PowerHost(ApplicationProvider.getApplicationContext<Context>(), client)
            assertTrue(host.captureShortcut())
            assertEquals(Request.Capture(true), requests.poll(5, TimeUnit.SECONDS))
            assertTrue(host.capturing.value)
            host.reset()
            assertFalse(host.capturing.value)
            assertEquals(Request.Capture(false), requests.poll(5, TimeUnit.SECONDS))

            val afterReset = host.core.store.value.shortcut
            host.onChordPush(listOf(304, 305))
            assertEquals(afterReset, host.core.store.value.shortcut)

            assertTrue(host.captureShortcut())
            assertEquals(Request.Capture(true), requests.poll(5, TimeUnit.SECONDS))
            host.onChordPush(listOf(314, 315))
            assertEquals(listOf(314, 315), host.core.store.value.shortcut)
            assertFalse(host.capturing.value)
        } finally {
            client.stop(HelperOwner.POWER)
            helper.join(5_000)
        }
    }

    @Test fun aLateFailureOfAnEarlierAttemptLeavesTheNewOneWaiting() {
        val link = PipeLink()
        val requests = LinkedBlockingQueue<Request>()
        val answers = LinkedBlockingQueue<String>()
        val helper = thread(isDaemon = true) {
            link.helperIn.bufferedReader().useLines { lines ->
                for (line in lines) {
                    val request = Request.decode(line)
                    requests.add(request)
                    val answer = if (request == Request.Capture(true)) answers.poll(5, TimeUnit.SECONDS) else null
                    link.helperOut.write(((answer ?: Wire.ok()) + "\n").toByteArray())
                    link.helperOut.flush()
                }
            }
        }
        val client = HelperClient(HelperConnector { link }, schedule = { _, start -> start() })
        client.start(HelperOwner.POWER)
        try {
            val host = PowerHost(ApplicationProvider.getApplicationContext<Context>(), client)
            assertTrue(host.captureShortcut())
            assertEquals(Request.Capture(true), requests.poll(5, TimeUnit.SECONDS))
            assertTrue(host.captureShortcut())

            answers.add(Wire.err("late"))
            // The second request leaves the queue only after the first one's failure was handled.
            assertEquals(Request.Capture(true), requests.poll(5, TimeUnit.SECONDS))
            assertTrue("the newer attempt still waits", host.capturing.value)
            answers.add(Wire.ok())

            host.onChordPush(listOf(314, 315))
            assertEquals(listOf(314, 315), host.core.store.value.shortcut)
            assertFalse(host.capturing.value)
        } finally {
            client.stop(HelperOwner.POWER)
            helper.join(5_000)
        }
    }
}
