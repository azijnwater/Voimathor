package fi.voima.thor.panel.controls

import fi.voima.thor.core.Thor
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootExec
import java.io.File
import java.util.Locale

enum class SettingsNamespace(val cliName: String) {
    SYSTEM("system"),
    GLOBAL("global"),
    SECURE("secure"),
}

/** [known] is false when Android has no valid brightness, as for a screen that isn't there: it answers NaN then. */
data class DisplayBrightnessInfo(
    val brightness: Float,
    val min: Float = 0f,
    val max: Float = 1f,
    val adjustedBrightness: Float = brightness,
) {
    val known: Boolean get() = brightness.isFinite() && min.isFinite() && max.isFinite()
}

/** [message] is what to show. [recording]: whether the screen was being recorded or cast then, null when that isn't known. */
data class SavedScreenshot(val message: String, val recording: Boolean?)

data class ScreenCastInfo(
    val active: Boolean,
    val connecting: Boolean = false,
    val deviceName: String? = null,
)

enum class ScreenshotTarget(val value: Int) {
    ASK(-1),
    TOP(0),
    BOTTOM(1),
    BOTH(2),
    ;

    /** Whether the capture includes the bottom screen, where the panel sits. */
    val capturesBottom: Boolean get() = this == BOTTOM || this == BOTH

    companion object {
        fun fromValue(value: Int): ScreenshotTarget = entries.firstOrNull { it.value == value } ?: ASK
    }
}

/**
 * Abstracts the privileged / root-helper operations needed by Thor panel controls and telemetry.
 *
 * [fi.voima.thor.panel.root.PanelPrivilegedBridge] is the implementation the panel uses; [RootShellControlBackend] is
 * its `RootClient`-backed shell fallback.
 */
interface PrivilegedControlBackend {
    fun putSetting(namespace: SettingsNamespace, key: String, value: String): Boolean
    fun getSetting(namespace: SettingsNamespace, key: String): String?

    fun getSystemProperty(key: String): String?
    fun setSystemProperty(key: String, value: String): Boolean

    /** Reads a sysfs file under `/sys/` or `/proc/meminfo`. */
    fun readSysfsOrProc(path: String): String?

    /** Reads multiple sysfs/procfs files in order, returning null for any unreadable path. */
    fun readSysfsOrProcBatch(paths: List<String>): List<String?> = paths.map { readSysfsOrProc(it) }

    fun getDisplayBrightnessInfo(displayId: Int): DisplayBrightnessInfo?

    /** Whether [getDisplayBrightnessInfo] can answer without starting a helper for it. */
    val brightnessReady: Boolean get() = true
    fun setTemporaryDisplayBrightness(displayId: Int, linear: Float): Boolean
    fun setDisplayBrightness(displayId: Int, linear: Float): Boolean

    /** Returns vendor IME pin mode (`0` = unpinned, `> 0` = pinned, `< 0` = unavailable). */
    fun getImePinMode(): Int

    /** The same, but `< 0` as well when a helper would have to be started to find out. */
    fun getImePinModeIfReady(): Int = getImePinMode()
    fun setImePinMode(mode: Int): Boolean

    fun swapDisplayTasks(stay: Set<String>): Int
    fun clearRecentTasks(): Int

    /** Closes the player's apps that nothing uses. How many, or -1 when that failed. */
    fun closeBackgroundApps(): Int
    fun lockScreen(): Boolean

    fun setWifiEnabled(enabled: Boolean): Boolean
    fun setBluetoothEnabled(enabled: Boolean): Boolean
    fun setDoNotDisturb(enabled: Boolean): Boolean
    fun setAirplaneMode(enabled: Boolean): Boolean

    /** Returns Android 12+ sensor-privacy global microphone mute state, or null if unavailable. */
    fun isMicrophoneMuted(): Boolean?
    fun setMicrophoneMuted(muted: Boolean): Boolean

    fun getSurfaceFlingerFlips(): Long?
    fun getPerGameFps(): Float?

    fun getScreenCastInfo(): ScreenCastInfo?
    fun disconnectScreenCast(): Boolean

    /**
     * Takes a screenshot and returns once its pixels are in. [onSaved] gets the result later, on another thread; success
     * carries the message to show (where it went, when not the picked folder).
     */
    fun captureScreenshot(target: ScreenshotTarget, combineBoth: Boolean, onSaved: (Result<SavedScreenshot>) -> Unit)

    fun sendInputKeyEvent(displayId: Int, keyCode: Int): Boolean
    fun runShellCommand(command: String): Result<String?>
}

/**
 * `RootClient`-backed shell fallback implementation of [PrivilegedControlBackend].
 */
class RootShellControlBackend(
    private val root: RootExec = RootClient.shared,
) : PrivilegedControlBackend {

    override fun putSetting(namespace: SettingsNamespace, key: String, value: String): Boolean {
        val cmd = "settings put ${namespace.cliName} ${RootClient.quote(key)} ${RootClient.quote(value)}"
        return root.exec(cmd).isSuccess
    }

    override fun getSetting(namespace: SettingsNamespace, key: String): String? {
        val cmd = "settings get ${namespace.cliName} ${RootClient.quote(key)}"
        return root.exec(cmd).getOrNull()?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
    }

    override fun getSystemProperty(key: String): String? {
        return root.exec("getprop ${RootClient.quote(key)}").getOrNull()?.trim()
    }

    override fun setSystemProperty(key: String, value: String): Boolean {
        return root.exec("setprop ${RootClient.quote(key)} ${RootClient.quote(value)}").isSuccess
    }

    override fun readSysfsOrProc(path: String): String? {
        if (!isAllowedSysfsOrProcPath(path)) return null
        val direct = runCatching { File(path).readText() }.getOrNull()
        if (direct != null) return direct
        return root.exec("cat ${RootClient.quote(path)}").getOrNull()
    }

    override fun getDisplayBrightnessInfo(displayId: Int): DisplayBrightnessInfo? = null

    override fun setTemporaryDisplayBrightness(displayId: Int, linear: Float): Boolean = false

    override fun setDisplayBrightness(displayId: Int, linear: Float): Boolean {
        if (displayId != Thor.TOP_DISPLAY) return false
        val clamped = linear.coerceIn(0f, 1f)
        val formatted = String.format(Locale.US, "%.6f", clamped)
        return root.exec("cmd display set-brightness $formatted").isSuccess
    }

    override fun getImePinMode(): Int = -1

    override fun setImePinMode(mode: Int): Boolean = false

    override fun swapDisplayTasks(stay: Set<String>): Int = -1

    override fun clearRecentTasks(): Int = -1

    override fun closeBackgroundApps(): Int = -1

    override fun lockScreen(): Boolean {
        return root.exec("input keyevent 223").isSuccess
    }

    override fun setWifiEnabled(enabled: Boolean): Boolean {
        return root.exec("svc wifi ${if (enabled) "enable" else "disable"}").isSuccess
    }

    override fun setBluetoothEnabled(enabled: Boolean): Boolean {
        return root.exec("svc bluetooth ${if (enabled) "enable" else "disable"}").isSuccess
    }

    override fun setDoNotDisturb(enabled: Boolean): Boolean {
        return root.exec("cmd notification set_dnd ${if (enabled) "priority" else "off"}").isSuccess
    }

    override fun setAirplaneMode(enabled: Boolean): Boolean {
        return root.exec("cmd connectivity airplane-mode ${if (enabled) "enable" else "disable"}").isSuccess
    }

    override fun isMicrophoneMuted(): Boolean? {
        val output = root.exec("dumpsys sensor_privacy").getOrNull() ?: return null
        return parseSensorPrivacyMicMuted(output)
    }

    override fun setMicrophoneMuted(muted: Boolean): Boolean {
        return root.exec("cmd sensor_privacy ${if (muted) "enable" else "disable"} 0 microphone").isSuccess
    }

    override fun getSurfaceFlingerFlips(): Long? {
        val output = root.exec("service call SurfaceFlinger 1013").getOrNull() ?: return null
        return parseSurfaceFlingerParcelFlips(output)
    }

    override fun getPerGameFps(): Float? = null

    override fun getScreenCastInfo(): ScreenCastInfo? = null

    override fun disconnectScreenCast(): Boolean = false

    override fun captureScreenshot(target: ScreenshotTarget, combineBoth: Boolean, onSaved: (Result<SavedScreenshot>) -> Unit) {
        onSaved(Result.failure(UnsupportedOperationException("Screenshot capture requires the root helper")))
    }

    override fun sendInputKeyEvent(displayId: Int, keyCode: Int): Boolean {
        return root.exec("input -d $displayId keyevent $keyCode").isSuccess
    }

    override fun runShellCommand(command: String): Result<String?> = root.exec(command)

    companion object {
        private val PARCEL_HEX_REGEX = Regex("""Parcel\(\s*([0-9a-fA-F]{1,8})\b""")

        /**
         * Restricts shell file reads to `/sys/` and `/proc/meminfo` (and disallows path traversal).
         */
        fun isAllowedSysfsOrProcPath(path: String): Boolean {
            if (path.contains("..")) return false
            return path.startsWith("/sys/") || path == "/proc/meminfo"
        }

        /**
         * Extracts the 32-bit unsigned flip counter from `service call SurfaceFlinger 1013` output.
         */
        fun parseSurfaceFlingerParcelFlips(output: String?): Long? {
            if (output.isNullOrBlank()) return null
            val match = PARCEL_HEX_REGEX.find(output) ?: return null
            return match.groupValues[1].toLongOrNull(16)
        }

        private val KEY_VAL_REGEX = Regex("""([a-zA-Z0-9_]+)\s*[:=]\s*([a-zA-Z0-9_]+)""")

        /**
         * Parses `dumpsys sensor_privacy` output (Android 12 `is_enabled` and Android 13
         * `state_type` formats) for user 0's microphone privacy toggle (`sensor=1` / `MICROPHONE`).
         * Returns `null` if the output is empty or does not resemble a `sensor_privacy` dump.
         */
        fun parseSensorPrivacyMicMuted(output: String?): Boolean? {
            if (output.isNullOrBlank()) return null
            var sawStructure = false
            var currentUser = 0
            var inMicToggle = false
            var micToggleDepth = -1
            var depth = 0
            var foundAnyMicState: Boolean? = null

            for (rawLine in output.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty()) continue

                if (line.contains("user_id") || line.contains("toggles") || line.contains("sensor_privacy") ||
                    line.contains("individual_enabled_sensor") || line.startsWith("users") || line.startsWith("user")
                ) {
                    sawStructure = true
                }

                val match = KEY_VAL_REGEX.find(line)
                if (match != null) {
                    val key = match.groupValues[1].lowercase(Locale.US)
                    val value = match.groupValues[2].uppercase(Locale.US)
                    when (key) {
                        "user_id" -> {
                            currentUser = value.toIntOrNull() ?: currentUser
                            inMicToggle = false
                            micToggleDepth = -1
                        }
                        "sensor" -> {
                            if (currentUser == 0 && (value == "1" || value == "MICROPHONE")) {
                                inMicToggle = true
                                micToggleDepth = depth
                            } else {
                                inMicToggle = false
                                micToggleDepth = -1
                            }
                        }
                        "state_type" -> {
                            if (currentUser == 0 && inMicToggle) {
                                when (value) {
                                    "1", "ENABLED" -> return true
                                    "2", "DISABLED" -> foundAnyMicState = false
                                }
                            }
                        }
                        "is_enabled" -> {
                            if (currentUser == 0 && inMicToggle) {
                                when (value) {
                                    "TRUE", "1" -> return true
                                    "FALSE", "0" -> foundAnyMicState = false
                                }
                            }
                        }
                    }
                }

                for (ch in line) {
                    if (ch == '{') depth++
                    else if (ch == '}') {
                        depth = (depth - 1).coerceAtLeast(0)
                        if (inMicToggle && depth < micToggleDepth) {
                            inMicToggle = false
                            micToggleDepth = -1
                        }
                    }
                }
            }

            if (foundAnyMicState != null) return foundAnyMicState
            return if (sawStructure) false else null
        }
    }
}
