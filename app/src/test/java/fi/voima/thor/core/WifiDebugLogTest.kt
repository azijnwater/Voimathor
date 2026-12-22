package fi.voima.thor.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiDebugLogTest {
    @Test
    fun applyRunsStopAndStartSetpropCommands() {
        val commands = mutableListOf<String>()
        val root = fi.voima.thor.core.root.RootExec { cmd ->
            commands += cmd
            Result.success(null)
        }

        assertTrue(WifiDebugLog.apply(stop = true, root = root))
        assertTrue(WifiDebugLog.apply(stop = false, root = root))
        assertEquals(
            listOf("setprop ctl.stop vendor.cnss_diag", "setprop ctl.start vendor.cnss_diag"),
            commands,
        )
    }

    @Test
    fun statusFallsBackToRootGetprop() {
        val root = fi.voima.thor.core.root.RootExec { cmd ->
            assertEquals("getprop init.svc.vendor.cnss_diag", cmd)
            Result.success("stopped\n")
        }
        assertEquals("stopped", WifiDebugLog.status(root))
    }

    @Test
    fun aLateRootIsTriedAgainWithTheChoiceOfThatMoment() {
        val commands = mutableListOf<String>()
        val pauses = mutableListOf<Long>()
        var stop = true
        val root = fi.voima.thor.core.root.RootExec { cmd ->
            commands += cmd
            if (commands.size < 3) Result.failure(IllegalStateException("root is not up")) else Result.success(null)
        }
        val applied = WifiDebugLog.applyWithRetries({ stop }, root, listOf(1L, 2L, 3L)) { ms ->
            pauses += ms
            if (ms == 2L) stop = false
        }
        assertTrue(applied)
        assertEquals(listOf(1L, 2L), pauses)
        assertEquals(listOf(WifiDebugLog.CMD_STOP, WifiDebugLog.CMD_STOP, WifiDebugLog.CMD_START), commands)
    }

    @Test
    fun aRootThatNeverAnswersEndsTheRetries() {
        var tries = 0
        val root = fi.voima.thor.core.root.RootExec { tries++; Result.failure(IllegalStateException("no root")) }
        assertFalse(WifiDebugLog.applyWithRetries({ true }, root, listOf(1L, 2L)) {})
        assertEquals(3, tries)
    }
}
