package fi.voima.thor.panel.service

import fi.voima.thor.core.root.RootException
import fi.voima.thor.core.root.SuTransport
import fi.voima.thor.power.device.InputDeviceList
import fi.voima.thor.power.device.InputRecord
import fi.voima.thor.waitUntil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

/** The AYN button on LineageOS, with a stand-in for `su`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ThorOsButtonWatcherTest {
    private val scope = CoroutineScope(SupervisorJob())
    @Volatile private var allowed = false
    @Volatile private var refusedExit = 1
    private val tries = AtomicInteger()
    private val presses = AtomicInteger()

    private class Su(private val output: ByteArray, private val exit: Int) : Process() {
        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
        override fun getInputStream(): InputStream = ByteArrayInputStream(output)
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun waitFor() = exit
        override fun exitValue() = exit
        override fun destroy() = Unit
    }

    private val press = InputRecord.key(InputDeviceList.KEY_F24, down = true).bytes()
    private val button = ThorOsButtonWatcher(
        open = {
            val su = if (allowed) Su(press, 0) else Su(ByteArray(0), refusedExit)
            tries.incrementAndGet()
            su
        },
        onPress = { presses.incrementAndGet() },
    )

    @After fun stop() {
        button.stop()
        scope.cancel()
    }

    private fun checkRoot(output: String, exit: Int = 0) =
        SuTransport(open = { Su(output.toByteArray(), exit) }).call("id -u")

    @Test fun rootAllowedAfterItGaveUpBringsTheButtonBack() {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        button.start(scope)
        for (refused in 1..3) {
            waitUntil("try $refused") { tries.get() == refused }
            if (refused < 3) checkRoot("0\n")
        }
        assertThrows(RootException::class.java) { checkRoot("", exit = 1) }
        checkRoot("2000\n")
        Thread.sleep(200)
        assertEquals("without root it asks no more", 3, tries.get())

        allowed = true
        checkRoot("0\n")
        waitUntil("the button") { presses.get() == 1 }
        assertEquals(4, tries.get())
    }

    @Test fun aReaderThatEndsWithoutAnErrorOrAPressGivesUpToo() {
        refusedExit = 0
        button.start(scope)
        for (ended in 1..3) {
            waitUntil("try $ended") { tries.get() == ended }
            if (ended < 3) checkRoot("0\n")
        }
        // Longer than the pause before a reader that worked is started again.
        Thread.sleep(3500)
        assertEquals("it asks no more", 3, tries.get())
    }

    @Test fun aStoppedReaderIsNotCalledBack() {
        button.start(scope)
        button.stop()
        assertNull(SuTransport.onRoot)
    }
}
