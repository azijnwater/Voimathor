package fi.voima.thor.core.root

import fi.voima.thor.waitUntil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class RootClientTest {
    @get:Rule val tmp = TemporaryFolder()

    private val calls = mutableListOf<String>()
    private fun client(reply: (String) -> String?) = RootClient(RootTransport { cmd ->
        synchronized(calls) { calls += cmd }
        reply(cmd)?.toByteArray()
    })

    @Test fun replyIsTheCommandsOutputAndLiteralNullMeansNone() {
        val root = client { if (it == "echo hi") "hi\n" else "null" }
        assertEquals("hi", root.exec("echo hi").getOrThrow())
        assertNull(root.exec("true").getOrThrow())
        assertTrue(root.exec("true").isSuccess)
        assertNull(client { null }.exec("x").getOrThrow())
    }

    @Test fun transportFailureIsAFailedResult() {
        val root = RootClient(RootTransport { throw RootException("PServerBinder is not running") })
        val r = root.exec("id")
        assertTrue(r.isFailure)
        assertEquals("PServerBinder is not running", r.exceptionOrNull()?.message)
        assertNull(root.run("id"))
        assertFalse(root.available())
    }

    @Test fun availableWhenRootAnswersAsUidZero() {
        assertTrue(client { if (it == "id -u") "0\n" else null }.available())
        assertFalse(client { "2000" }.available())
    }

    @Test fun aHungCallTimesOutAndLaterCallsFailFastUntilItReturns() {
        val release = CountDownLatch(1)
        val transportCalls = AtomicInteger()
        val root = RootClient(RootTransport { cmd ->
            transportCalls.incrementAndGet()
            if (cmd == "hang") release.await()
            "ok".toByteArray()
        }, timeoutMs = 200)
        assertTrue(root.exec("hang").isFailure)

        val second = root.exec("echo ok")
        assertTrue(second.isFailure)
        assertEquals("the second call never reached the transport", 1, transportCalls.get())
        assertEquals("an earlier root call is still hung", second.exceptionOrNull()?.message)

        release.countDown()
        waitUntil("calls to go through again") { root.exec("echo ok").getOrNull() == "ok" }
    }

    @Test fun callsNeverOverlap() {
        val inFlight = AtomicInteger()
        val maxInFlight = AtomicInteger()
        val root = RootClient(RootTransport {
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
            Thread.sleep(2) // Long enough for another call to overlap.
            inFlight.decrementAndGet()
            "x".toByteArray()
        })
        val pool = Executors.newFixedThreadPool(4)
        repeat(10) { pool.submit { root.exec("x") } }
        pool.shutdown()
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        assertEquals(1, maxInFlight.get())
    }

    @Test fun runAllPacksStatementsIntoChunksOfAtMost200Characters() {
        val root = client { "null" }
        val statements = (1..30).map { "echo statement-number-$it > /dev/null" }
        assertTrue(root.runAll(statements))
        assertTrue(calls.size > 1)
        assertTrue(calls.all { it.length <= RootClient.CHUNK })
        assertEquals(statements, calls.flatMap { it.split("; ") })
    }

    @Test fun aStatementLongerThanTheLimitGoesAlone() {
        val long = "x".repeat(250)
        assertEquals(listOf("a", long, "b"), RootClient.pack(listOf("a", long, "b")))
        assertEquals(listOf("a; b"), RootClient.pack(listOf("a", "b")))
        assertEquals(emptyList<String>(), RootClient.pack(emptyList()))
    }

    @Test fun runAllStopsAtTheFirstFailedCall() {
        var n = 0
        val root = RootClient(RootTransport { if (++n == 2) throw RootException("broken") else null })
        assertFalse(root.runAll(List(40) { "echo statement-$it-padding-padding-padding" }))
        assertEquals(2, n)
    }

    @Test fun quoteWrapsInSingleQuotesAndEscapesThem() {
        assertEquals("'abc'", RootClient.quote("abc"))
        assertEquals("'it'\\''s'", RootClient.quote("it's"))
        assertEquals("'#ff0000ff,#ff00ff00'", RootClient.quote("#ff0000ff,#ff00ff00"))
    }

    @Test fun runScriptWritesAnExecutableFileAndRunsItWithSh() {
        val dir = tmp.newFolder("scripts")
        val root = client { "done" }
        assertEquals("done", root.runScript(dir, "apply.sh", "echo a\necho b\n").getOrThrow())
        val file = dir.resolve("apply.sh")
        assertEquals("echo a\necho b\n", file.readText())
        assertTrue(file.canExecute())
        assertEquals("sh '${file.absolutePath}'", calls.single())
    }

    @Test fun anUntriedRootServiceGetsOnlyTheProbeUntilItAnswersAsRoot() {
        val sent = mutableListOf<String>()
        var uid = "nonsense"
        val root = RootClient(ProbedTransport { cmd ->
            sent += cmd
            (if (cmd == "id -u") uid else "done").toByteArray()
        })
        assertTrue(root.exec("settings put system x 1").isFailure)
        assertEquals(listOf("id -u"), sent)
        uid = "0\n"
        assertEquals("done", root.exec("settings put system x 1").getOrThrow())
        assertEquals("done", root.exec("ls").getOrThrow())
        assertEquals(listOf("id -u", "id -u", "settings put system x 1", "ls"), sent)
    }
}
