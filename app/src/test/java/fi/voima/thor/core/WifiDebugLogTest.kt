package fi.voima.thor.core

import org.junit.Assert.assertEquals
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
}
