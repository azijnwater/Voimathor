package fi.voima.thor.panel.root

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelWorkerPartsTest {
    /** Writes [output] and ends with [code]; with a null [code] it writes nothing and runs until it is killed. */
    private class FakeProcess(private val output: ByteArray, private val code: Int?) : Process() {
        private val killed = CountDownLatch(1)
        val wasKilled get() = killed.count == 0L

        override fun getInputStream(): InputStream = if (code != null) ByteArrayInputStream(output) else object : InputStream() {
            override fun read(): Int { killed.await(); return -1 }
        }
        override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()
        override fun getErrorStream(): InputStream = InputStream.nullInputStream()
        override fun waitFor(): Int { if (code == null) killed.await(); return exitValue() }
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = code != null || killed.await(timeout, unit)
        override fun exitValue(): Int = code ?: if (wasKilled) 137 else throw IllegalThreadStateException()
        override fun destroy() = killed.countDown()
        override fun destroyForcibly(): Process { killed.countDown(); return this }
    }

    @Test fun aCommandsOutputIsReadWhole() {
        assertArrayEquals(byteArrayOf(1, 2, 3), FakeProcess(byteArrayOf(1, 2, 3), 0).outputWithin(1_000))
        assertNull("a failed command", FakeProcess(byteArrayOf(1), 1).outputWithin(1_000))
    }

    @Test(timeout = 10_000) fun aCommandThatHangsIsKilled() {
        val hung = FakeProcess(ByteArray(0), null)
        assertNull(hung.outputWithin(100))
        assertTrue(hung.wasKilled)
    }

    @Test fun aLateReportOfTheLastGameIsNotTheNextOnesFps() {
        var now = 1_000L
        val fps = TaskFps { now }
        assertEquals(-1f, fps.read())
        fps.follow(7)
        fps.report(7, 60f)
        assertEquals(60f, fps.read())

        fps.follow(8)
        fps.report(7, 60f)
        assertEquals("nothing drawn yet", 0f, fps.read())
        fps.report(8, 30f)
        assertEquals(30f, fps.read())
        now += 1_601
        assertEquals("a still screen reports nothing", 0f, fps.read())

        fps.follow(-1)
        fps.report(8, 30f)
        assertEquals(-1f, fps.read())
    }
}
