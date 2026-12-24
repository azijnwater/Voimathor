package fi.voima.thor.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test fun threadNamesAreBoundedAndScrubbedOnDiskIncludingOlderEntries() {
        val file = tmp.root.resolve("crashes.txt")
        file.writeText("10\nsync person@example.org\njava.lang.Error\nold trace")
        val name = "worker 192.168.1.23 " + "x".repeat(275) + " private@example.org"
        store().record(name, IllegalStateException("failed"))

        assertEquals(listOf("worker <ip> " + "x".repeat(275), "sync <email>"), store().all().map { it.thread })
        val saved = file.readText()
        assertTrue("the stored names still contain private data", "@" !in saved && "192.168" !in saved && "private" !in saved)
    }

    @Test fun aLongMessageCannotLeavePartOfAnAddressInTheCrashFile() {
        val padding = "x".repeat(260)
        store().record("main", IllegalStateException("$padding private@example.org"))
        assertEquals("java.lang.IllegalStateException: $padding", store().all().single().trace.lines().first())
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

    @Test fun twoCrashesInAMinutePassQuietlyAndTheThirdDoesNot() {
        assertFalse("nothing saved, so nothing counts them", store().endsQuietly())
        fun crash() = store().record("main", IllegalStateException("x"))
        crash(); assertTrue(store().endsQuietly())
        now += 10_000; crash(); assertTrue(store().endsQuietly())
        now += 10_000; crash(); assertFalse(store().endsQuietly())
        now += 60_001; crash(); assertTrue(store().endsQuietly())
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

    @Test fun anIpAddressAcrossTheLineLimitIsOmitted() {
        val padding = "x".repeat(252)
        store().record("main", IllegalStateException("$padding host 192.168.42.199"))
        assertEquals("java.lang.IllegalStateException: $padding host", store().all().single().trace.lines().first())
    }

    @Test fun failedMoveDeletesTemporaryFile() {
        val target = tmp.root.resolve("crashes-dir").apply { mkdirs() }
        target.resolve("keep").writeText("non-empty")
        val tmpFile = tmp.root.resolve("crashes-dir.tmp")

        CrashStore(target) { now }.record("main", IllegalStateException("boom"))

        assertTrue("temporary crash file should be removed when move fails", !tmpFile.exists())
    }
}
