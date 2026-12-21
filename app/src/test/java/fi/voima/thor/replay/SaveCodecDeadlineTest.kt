package fi.voima.thor.replay

import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class SaveCodecDeadlineTest {

    @Test
    fun throwsIOExceptionWhenNoProgressWithinTimeout() {
        var now = 1_000L
        val deadline = NoProgressDeadline(timeoutMs = 5_000L, nowMs = { now })

        now = 5_999L
        deadline.check("test-stage")

        now = 6_000L
        assertThrows(IOException::class.java) {
            deadline.check("test-stage")
        }
    }

    @Test
    fun noteProgressResetsDeadline() {
        var now = 0L
        val deadline = NoProgressDeadline(timeoutMs = 5_000L, nowMs = { now })

        now = 4_000L
        deadline.noteProgress()
        now = 8_999L
        deadline.check("test-stage")

        now = 9_000L
        assertThrows(IOException::class.java) {
            deadline.check("test-stage")
        }
    }
}
