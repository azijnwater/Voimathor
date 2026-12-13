package fi.voima.thor.panel.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchdogPolicyTest {

    @Test
    fun restartGraceWaitsFullThreeSeconds() {
        val tracker = WatchdogTracker()
        tracker.onConnected(1_000L)
        tracker.onDisconnected(10_000L)

        val wait = tracker.evaluateDisconnect(
            nowMs = 11_500L,
            interactive = true,
            replaceStockPreferred = true,
            packageInstalledAndEnabled = true,
        )
        assertEquals(WatchdogAction.Wait(1_500L), wait)

        val respawn = tracker.evaluateDisconnect(
            nowMs = 13_000L,
            interactive = true,
            replaceStockPreferred = true,
            packageInstalledAndEnabled = true,
        )
        assertEquals(WatchdogAction.Respawn(WatchdogPolicy.INTERACTIVE_RESPAWN_INTERVAL_MS), respawn)
    }

    @Test
    fun rapidCrashCircuitBreakerTripsAtEight() {
        val tracker = WatchdogTracker()
        var t = 1_000L
        repeat(7) {
            tracker.onConnected(t)
            t += 500L // < 3 s uptime -> rapid crash
            tracker.onDisconnected(t)
            t += 3_000L
            val action = tracker.evaluateDisconnect(t, interactive = true, replaceStockPreferred = true, packageInstalledAndEnabled = true)
            assertTrue("Expected Respawn before limit, got $action", action is WatchdogAction.Respawn)
        }
        assertEquals(7, tracker.rapidCrashCount)

        // 8th rapid crash trips the circuit breaker.
        tracker.onConnected(t)
        t += 500L
        tracker.onDisconnected(t)
        assertEquals(8, tracker.rapidCrashCount)
        val tripped = tracker.evaluateDisconnect(
            nowMs = t + 3_000L,
            interactive = true,
            replaceStockPreferred = true,
            packageInstalledAndEnabled = true,
        )
        assertEquals(WatchdogAction.RestoreStockAndExit("rapid_crash_circuit_breaker"), tripped)
    }

    @Test
    fun healthyUptimeResetsRapidCrashCount() {
        val tracker = WatchdogTracker()
        tracker.onConnected(1_000L)
        tracker.onDisconnected(2_000L)
        assertEquals(1, tracker.rapidCrashCount)

        tracker.onConnected(3_000L)
        tracker.onDisconnected(10_000L) // 7 s uptime >= 3 s
        assertEquals(0, tracker.rapidCrashCount)
    }

    @Test
    fun unregisteredRespawnCircuitBreakerTripsAtSix() {
        val tracker = WatchdogTracker()
        tracker.onConnected(1_000L)
        tracker.onDisconnected(10_000L)

        var t = 13_000L
        repeat(6) {
            val action = tracker.evaluateDisconnect(t, interactive = true, replaceStockPreferred = true, packageInstalledAndEnabled = true)
            assertEquals(WatchdogAction.Respawn(WatchdogPolicy.INTERACTIVE_RESPAWN_INTERVAL_MS), action)
            t += 1_500L
        }
        assertEquals(6, tracker.unregisteredRespawnAttempts)

        val tripped = tracker.evaluateDisconnect(t, interactive = true, replaceStockPreferred = true, packageInstalledAndEnabled = true)
        assertEquals(WatchdogAction.RestoreStockAndExit("unregistered_respawn_circuit_breaker"), tripped)
    }

    @Test
    fun sleepingBackoffScheduleAndFivePerTenMinCap() {
        val tracker = WatchdogTracker()
        tracker.onConnected(0L)
        tracker.onDisconnected(5_000L)

        var t = 8_000L
        val expectedDelays = listOf(5_000L, 15_000L, 30_000L, 60_000L, 60_000L)
        for (expected in expectedDelays) {
            val action = tracker.evaluateDisconnect(t, interactive = false, replaceStockPreferred = true, packageInstalledAndEnabled = true)
            assertEquals(WatchdogAction.Respawn(expected), action)
            t += expected
        }
        // 6th attempt within 10-minute window pauses until wake.
        val paused = tracker.evaluateDisconnect(t, interactive = false, replaceStockPreferred = true, packageInstalledAndEnabled = true)
        assertEquals(WatchdogAction.Wait(WatchdogPolicy.SLEEP_PAUSED_POLL_MS), paused)
        assertTrue(tracker.sleepRespawnPaused)

        // Waking clears pause and backoff.
        tracker.onWake()
        assertFalse(tracker.sleepRespawnPaused)
        assertEquals(0, tracker.sleepBackoffIndex)
    }

    @Test
    fun optOutAndUninstallRestoreStockImmediatelyAfterGrace() {
        val optOut = WatchdogTracker()
        optOut.onConnected(0L)
        optOut.onDisconnected(5_000L)
        assertEquals(
            WatchdogAction.RestoreStockAndExit("user_opted_out"),
            optOut.evaluateDisconnect(8_000L, interactive = true, replaceStockPreferred = false, packageInstalledAndEnabled = true),
        )

        val uninstalled = WatchdogTracker()
        uninstalled.onConnected(0L)
        uninstalled.onDisconnected(5_000L)
        assertEquals(
            WatchdogAction.RestoreStockAndExit("uninstalled_or_disabled"),
            uninstalled.evaluateDisconnect(8_000L, interactive = true, replaceStockPreferred = true, packageInstalledAndEnabled = false),
        )
    }

    @Test
    fun escapeBackoffEscalatesAndResetsAfterSixtySeconds() {
        val tracker = WatchdogTracker()
        assertEquals(3_000L, tracker.nextEscapeBackoffMs(1_000L))
        assertEquals(3_000L, tracker.nextEscapeBackoffMs(5_000L))
        assertEquals(15_000L, tracker.nextEscapeBackoffMs(10_000L))
        assertEquals(60_000L, tracker.nextEscapeBackoffMs(26_000L))
        assertEquals(300_000L, tracker.nextEscapeBackoffMs(40_000L))
        // After >= 60 s without an escape, resets to 3 s.
        assertEquals(3_000L, tracker.nextEscapeBackoffMs(100_000L))
    }

    @Test
    fun stockRestoreFocusLockPredicatePreservesDualMode() {
        assertFalse(WatchdogPolicy.shouldResetFocusLockOnRestore("0"))
        assertFalse(WatchdogPolicy.shouldResetFocusLockOnRestore(" 0 "))
        assertFalse(WatchdogPolicy.shouldResetFocusLockOnRestore(""))
        assertFalse(WatchdogPolicy.shouldResetFocusLockOnRestore(null))
        assertFalse(WatchdogPolicy.shouldResetFocusLockOnRestore("null"))
        assertFalse(WatchdogPolicy.shouldResetFocusLockOnRestore("NULL"))

        assertTrue(WatchdogPolicy.shouldResetFocusLockOnRestore("1"))
        assertTrue(WatchdogPolicy.shouldResetFocusLockOnRestore("2"))
    }

    @Test
    fun validatorsEnforceStrictAllowlists() {
        // Package names
        assertTrue(WatchdogPolicy.isValidPackageName("fi.voima.thor"))
        assertTrue(WatchdogPolicy.isValidPackageName("com.odin.dualscreen.assistant"))
        assertFalse(WatchdogPolicy.isValidPackageName("singleword"))
        assertFalse(WatchdogPolicy.isValidPackageName("fi.voima.thor; rm -rf /"))
        assertFalse(WatchdogPolicy.isValidPackageName(""))

        // Read paths
        assertTrue(WatchdogPolicy.isAllowedReadPath("/sys/class/thermal/thermal_zone48/temp"))
        assertTrue(WatchdogPolicy.isAllowedReadPath("/proc/stat"))
        assertFalse(WatchdogPolicy.isAllowedReadPath("/sys/../etc/passwd"))
        assertFalse(WatchdogPolicy.isAllowedReadPath("/proc/meminfo"))
        assertFalse(WatchdogPolicy.isAllowedReadPath("/data/system/packages.list"))

        // Writable prop
        assertTrue(WatchdogPolicy.isAllowedWritableProp("sys.temp.disabled.touch"))
        assertFalse(WatchdogPolicy.isAllowedWritableProp("ro.debuggable"))
        assertFalse(WatchdogPolicy.isAllowedWritableProp("persist.sys.foo"))

        // Setting namespace & key
        assertTrue(WatchdogPolicy.isValidSettingNamespace("system"))
        assertTrue(WatchdogPolicy.isValidSettingNamespace("secure"))
        assertTrue(WatchdogPolicy.isValidSettingNamespace("global"))
        assertFalse(WatchdogPolicy.isValidSettingNamespace("invalid"))
        assertTrue(WatchdogPolicy.isValidSettingKey("dual_screen_display_mode"))
        assertTrue(WatchdogPolicy.isValidSettingKey("a.b:c-d_1"))
        assertFalse(WatchdogPolicy.isValidSettingKey("bad key"))
        assertFalse(WatchdogPolicy.isValidSettingKey("bad;key"))
        assertFalse(WatchdogPolicy.isValidSettingKey(""))

        // Screenshot path
        assertTrue(WatchdogPolicy.isValidScreenshotPath("/sdcard/Pictures/Screenshots/Screenshot_2026_top.png"))
        assertFalse(WatchdogPolicy.isValidScreenshotPath("/sdcard/Pictures/Screenshots/../evil.png"))
        assertFalse(WatchdogPolicy.isValidScreenshotPath("/sdcard/Pictures/Screenshots/sub/a.png"))
        assertFalse(WatchdogPolicy.isValidScreenshotPath("/data/local/tmp/a.png"))
        assertFalse(WatchdogPolicy.isValidScreenshotPath("/sdcard/Pictures/Screenshots/a.jpg"))
    }
}
