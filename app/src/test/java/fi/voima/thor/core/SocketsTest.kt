package fi.voima.thor.core

import android.net.LocalSocket
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
class SocketsTest {
    private class Socket(private val broken: Boolean = false) : LocalSocket() {
        val calls = mutableListOf<String>()
        override fun shutdownInput() = record("input")
        override fun shutdownOutput() = record("output")
        override fun close() { calls += "close" }

        private fun record(call: String) {
            calls += call
            if (broken) throw IOException("not connected")
        }
    }

    @Test fun `hanging up ends both directions before it closes`() {
        assertEquals(listOf("input", "output", "close"), Socket().apply { hangUp() }.calls)
    }

    @Test fun `a socket that is gone already is still closed`() {
        assertEquals(listOf("input", "output", "close"), Socket(broken = true).apply { hangUp() }.calls)
    }
}
