package fi.voima.thor.panel.root

import fi.voima.thor.panel.model.StockRestorePolicy

/**
 * Pure JVM-testable validators and watchdog/backoff policies mirroring `voima_panel_daemon.cpp`.
 */
object WatchdogPolicy {
    const val ORPHAN_EXIT_MS: Long = 15_000L
    const val RESTART_GRACE_MS: Long = 3_000L
    const val RAPID_CRASH_UPTIME_MS: Long = 3_000L
    const val RAPID_CRASH_LIMIT: Int = 8
    const val UNREGISTERED_RESPAWN_LIMIT: Int = 6
    const val INTERACTIVE_RESPAWN_INTERVAL_MS: Long = 1_500L
    const val SLEEP_WINDOW_MS: Long = 10 * 60_000L
    const val SLEEP_MAX_RESPAWNS_PER_WINDOW: Int = 5
    const val SLEEP_PAUSED_POLL_MS: Long = 30_000L
    const val ESCAPE_RESET_MS: Long = 60_000L

    val SLEEP_BACKOFF_MS: LongArray = longArrayOf(5_000L, 15_000L, 30_000L, 60_000L)
    val ESCAPE_BACKOFF_MS: LongArray = longArrayOf(3_000L, 3_000L, 15_000L, 60_000L, 300_000L)

    const val ALLOWED_WRITABLE_PROP: String = "sys.temp.disabled.touch"
    const val SCREENSHOT_DIR_PREFIX: String = "/sdcard/Pictures/Screenshots/"

    private val PACKAGE_REGEX = Regex("""^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+$""")
    private val SETTING_KEY_REGEX = Regex("""^[A-Za-z0-9_.:-]{1,128}$""")
    private val ALLOWED_NAMESPACES = setOf("system", "secure", "global")

    fun isValidPackageName(pkg: String): Boolean =
        pkg.length <= 128 && PACKAGE_REGEX.matches(pkg)

    fun isAllowedReadPath(path: String): Boolean {
        if (path.isEmpty() || path.contains("..")) return false
        return path.startsWith("/sys/") || path == "/proc/stat"
    }

    fun isAllowedWritableProp(key: String): Boolean = key == ALLOWED_WRITABLE_PROP

    fun isValidSettingNamespace(namespace: String): Boolean = namespace in ALLOWED_NAMESPACES

    fun isValidSettingKey(key: String): Boolean = SETTING_KEY_REGEX.matches(key)

    fun isValidScreenshotPath(path: String): Boolean {
        if (path.isEmpty() || path.contains("..")) return false
        if (!path.startsWith(SCREENSHOT_DIR_PREFIX)) return false
        if (!path.endsWith(".png", ignoreCase = true)) return false
        val name = path.removePrefix(SCREENSHOT_DIR_PREFIX)
        return name.isNotEmpty() && !name.contains('/') && !name.contains('\\')
    }

    /**
     * Focus-lock safety predicate:
     * Reset `screen_focus_lock` and `enable_system_key_focus_lock` ONLY when the pre-restore
     * `dual_screen_display_mode` was a single-screen mode.
     */
    fun shouldResetFocusLockOnRestore(dualScreenDisplayModeRaw: String?): Boolean =
        StockRestorePolicy.shouldResetFocusLock(dualScreenDisplayModeRaw)
}

sealed interface WatchdogAction {
    data class Wait(val delayMs: Long) : WatchdogAction
    data class Respawn(val nextDelayMs: Long) : WatchdogAction
    data class RestoreStockAndExit(val reason: String) : WatchdogAction
}

/**
 * Pure state machine implementing the crash/uninstall watchdog, circuit breakers,
 * sleeping backoff/window cap, and stock-escape backoff schedule.
 */
class WatchdogTracker {
    var connected: Boolean = false
        private set
    var connectedAtMs: Long = 0L
        private set
    var disconnectedAtMs: Long = 0L
        private set
    var rapidCrashCount: Int = 0
        private set
    var unregisteredRespawnAttempts: Int = 0
        private set
    var sleepBackoffIndex: Int = 0
        private set
    var sleepRespawnPaused: Boolean = false
        private set

    private val sleepRespawnTimestamps = ArrayDeque<Long>()
    private var escapeBackoffIndex: Int = 0
    private var lastEscapeAtMs: Long = 0L

    fun onConnected(nowMs: Long) {
        connected = true
        connectedAtMs = nowMs
        disconnectedAtMs = 0L
        unregisteredRespawnAttempts = 0
        sleepBackoffIndex = 0
        sleepRespawnPaused = false
    }

    fun onDisconnected(nowMs: Long) {
        val uptime = if (connected && connectedAtMs > 0L) nowMs - connectedAtMs else 0L
        connected = false
        disconnectedAtMs = nowMs
        if (uptime < WatchdogPolicy.RAPID_CRASH_UPTIME_MS) {
            rapidCrashCount++
        } else {
            rapidCrashCount = 0
        }
    }

    fun onWake() {
        sleepRespawnPaused = false
        sleepBackoffIndex = 0
    }

    fun evaluateDisconnect(
        nowMs: Long,
        interactive: Boolean,
        replaceStockPreferred: Boolean,
        packageInstalledAndEnabled: Boolean,
    ): WatchdogAction {
        if (connected) return WatchdogAction.Wait(0L)

        val graceEnd = disconnectedAtMs + WatchdogPolicy.RESTART_GRACE_MS
        if (nowMs < graceEnd) {
            return WatchdogAction.Wait(graceEnd - nowMs)
        }
        if (!replaceStockPreferred) {
            return WatchdogAction.RestoreStockAndExit("user_opted_out")
        }
        if (!packageInstalledAndEnabled) {
            return WatchdogAction.RestoreStockAndExit("uninstalled_or_disabled")
        }
        if (rapidCrashCount >= WatchdogPolicy.RAPID_CRASH_LIMIT) {
            return WatchdogAction.RestoreStockAndExit("rapid_crash_circuit_breaker")
        }
        if (unregisteredRespawnAttempts >= WatchdogPolicy.UNREGISTERED_RESPAWN_LIMIT) {
            return WatchdogAction.RestoreStockAndExit("unregistered_respawn_circuit_breaker")
        }

        if (!interactive) {
            while (sleepRespawnTimestamps.isNotEmpty() &&
                nowMs - sleepRespawnTimestamps.first() > WatchdogPolicy.SLEEP_WINDOW_MS
            ) {
                sleepRespawnTimestamps.removeFirst()
            }
            if (sleepRespawnTimestamps.size >= WatchdogPolicy.SLEEP_MAX_RESPAWNS_PER_WINDOW) {
                sleepRespawnPaused = true
                return WatchdogAction.Wait(WatchdogPolicy.SLEEP_PAUSED_POLL_MS)
            }
            unregisteredRespawnAttempts++
            sleepRespawnTimestamps.addLast(nowMs)
            val idx = sleepBackoffIndex.coerceAtMost(WatchdogPolicy.SLEEP_BACKOFF_MS.lastIndex)
            val delay = WatchdogPolicy.SLEEP_BACKOFF_MS[idx]
            if (sleepBackoffIndex < WatchdogPolicy.SLEEP_BACKOFF_MS.lastIndex) {
                sleepBackoffIndex++
            }
            return WatchdogAction.Respawn(delay)
        }

        unregisteredRespawnAttempts++
        return WatchdogAction.Respawn(WatchdogPolicy.INTERACTIVE_RESPAWN_INTERVAL_MS)
    }

    fun nextEscapeBackoffMs(nowMs: Long): Long {
        if (lastEscapeAtMs > 0L && nowMs - lastEscapeAtMs >= WatchdogPolicy.ESCAPE_RESET_MS) {
            escapeBackoffIndex = 0
        }
        val idx = escapeBackoffIndex.coerceAtMost(WatchdogPolicy.ESCAPE_BACKOFF_MS.lastIndex)
        val delay = WatchdogPolicy.ESCAPE_BACKOFF_MS[idx]
        if (escapeBackoffIndex < WatchdogPolicy.ESCAPE_BACKOFF_MS.lastIndex) {
            escapeBackoffIndex++
        }
        lastEscapeAtMs = nowMs
        return delay
    }
}
