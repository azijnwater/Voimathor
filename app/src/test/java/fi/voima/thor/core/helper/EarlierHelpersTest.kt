package fi.voima.thor.core.helper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EarlierHelpersTest {
    @get:Rule val proc = TemporaryFolder()
    private var clock = 0L
    private var sleeps = 0

    private fun process(pid: Int, start: Long, vararg args: String) {
        val dir = File(proc.root, "$pid").apply { mkdirs() }
        File(dir, "cmdline").writeText(args.joinToString("\u0000", postfix = "\u0000"))
        File(dir, "stat").writeText("$pid (app process) S 1 " + "0 ".repeat(17) + "$start 0 0\n")
    }

    private fun helper(pid: Int, start: Long, uid: Int = UID) =
        process(pid, start, "app_process", "/system/bin", HelperMain::class.java.name, "voima_helper_ab", "$uid")

    private fun await(pid: Int = OWN, onSleep: () -> Unit = {}) =
        EarlierHelpers(UID, pid, proc.root).awaitGone(1_000, { clock }) { clock += it; sleeps++; onSleep() }

    @Test fun waitsUntilTheOldHelperIsGone() {
        helper(100, start = 5_000)
        helper(OWN, start = 9_000)
        assertTrue(await { if (sleeps == 3) File(proc.root, "100").deleteRecursively() })
        assertEquals(3, sleeps)
    }

    @Test fun givesUpOnOneThatHangs() {
        helper(100, start = 5_000)
        helper(OWN, start = 9_000)
        assertFalse(await())
        assertEquals(1_000L, clock)
    }

    @Test fun startsAtOnceWithoutAnother() {
        helper(OWN, start = 9_000)
        process(100, 5_000, "app_process", "/system/bin", "fi.voima.thor.replay.CaptureMain", "$UID")
        helper(101, start = 5_000, uid = UID + 1)
        assertTrue(await())
        assertEquals(0, sleeps)
    }

    @Test fun ofTwoThatStartTogetherOnlyOneWaits() {
        helper(OWN, start = 9_000)
        helper(OWN + 1, start = 9_000)
        assertTrue(await())
        assertFalse(await(OWN + 1))
    }

    /** A process id can start again from low numbers, so the start time decides. */
    @Test fun aNewerHelperWithALowerNumberIsNotWaitedFor() {
        helper(OWN, start = 9_000)
        helper(100, start = 9_500)
        assertTrue(await())
        assertEquals(0, sleeps)
    }

    private companion object {
        const val UID = 10_162
        const val OWN = 4_000
    }
}
