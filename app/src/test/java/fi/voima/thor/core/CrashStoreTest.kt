package fi.voima.thor.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CrashStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private var now = 100L
    private fun store() = CrashStore(tmp.root.resolve("crashes.txt")) { now }

    @Test fun noFileMeansNoCrashes() {
        assertEquals(emptyList<Crash>(), store().all())
    }

    @Test fun keepsTheLastThreeNewestFirstAcrossReloads() {
        listOf("one", "two", "three", "four").forEach {
            store().record("main", IllegalStateException(it))
            now += 1_000
        }
        val crashes = store().all()
        assertEquals(listOf(3_100L, 2_100L, 1_100L), crashes.map { it.atMs })
        assertEquals(listOf("four", "three", "two"), crashes.map { it.trace.lines().first().substringAfter(": ") })
        assertTrue(crashes.all { it.thread == "main" && it.exception == "java.lang.IllegalStateException" })
    }

    @Test fun capsTheTraceAndScrubsTheMessageAndKeepsTheCause() {
        val cause = RuntimeException("mail me at someone@example.com")
        val error = IllegalArgumentException("bad file /sdcard/Download/secret.txt", cause)
        error.stackTrace = Array(60) { StackTraceElement("fi.voima.thor.X", "f$it", "X.kt", it) }
        store().record("DefaultDispatcher-worker-1\nsecond line", error)
        val crash = store().all().single()
        val lines = crash.trace.lines()
        assertEquals(CrashStore.MAX_FRAMES, lines.size)
        assertEquals("java.lang.IllegalArgumentException: bad file <path>", lines.first())
        assertEquals("  at fi.voima.thor.X.f0(X.kt:0)", lines[1])
        assertEquals("DefaultDispatcher-worker-1 second line", crash.thread)

        val short = IllegalStateException("outer", cause).apply { stackTrace = arrayOf(StackTraceElement("A", "b", "A.kt", 1)) }
        store().record("main", short)
        val trace = store().all().first().trace
        assertTrue(trace, "Caused by: java.lang.RuntimeException: mail me at <email>" in trace)
    }
}
