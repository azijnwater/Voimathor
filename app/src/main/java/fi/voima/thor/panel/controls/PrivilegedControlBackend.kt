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

data class DisplayBrightnessInfo(
    val brightness: Float,
    val min: Float = 0f,
    val max: Float = 1f,
    val adjustedBrightness: Float = brightness,
)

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

    companion object {
        fun fromValue(value: Int): ScreenshotTarget = entries.firstOrNull { it.value == value } ?: ASK
    }
}

/**
 * Abstracts the privileged / root-helper operations needed by Thor panel controls and telemetry.
 *
 * Unit 4 can plug its dedicated root helper binder/socket client in as the primary implementation,
 * while [RootShellControlBackend] provides a `RootClient`-backed shell fallback.
 */
interface PrivilegedControlBackend {
    fun putSetting(namespace: SettingsNamespace, key: String, value: String): Boolean
    fun getSetting(namespace: SettingsNamespace, key: String): String?

    fun getSystemProperty(key: String): String?
    fun setSystemProperty(key: String, value: String): Boolean

    /** Reads a sysfs file under `/sys/` or `/proc/meminfo`. */
    fun readSysfsOrProc(path: String): String?

    fun getDisplayBrightnessInfo(displayId: Int): DisplayBrightnessInfo?
    fun setTemporaryDisplayBrightness(displayId: Int, linear: Float): Boolean
    fun setDisplayBrightness(displayId: Int, linear: Float): Boolean
    fun updateSavedDisplayBrightness(displayId: Int, linear: Float): Boolean

    /** Returns vendor IME pin mode (`0` = unpinned, `> 0` = pinned, `< 0` = unavailable). */
    fun getImePinMode(): Int
    fun setImePinMode(mode: Int): Boolean

    fun swapDisplayTasks(): Boolean
    fun clearRecentTasks(): Boolean
    fun forceStopPackage(packageName: String): Boolean
    fun lockScreen(): Boolean

    fun setWifiEnabled(enabled: Boolean): Boolean
    fun setBluetoothEnabled(enabled: Boolean): Boolean
    fun setDoNotDisturb(enabled: Boolean): Boolean
    fun setAirplaneMode(enabled: Boolean): Boolean

    fun getSurfaceFlingerFlips(): Long?
    fun getPerGameFps(): Float?

    fun getScreenCastInfo(): ScreenCastInfo?
    fun disconnectScreenCast(): Boolean

    fun captureScreenshot(target: ScreenshotTarget, combineBoth: Boolean): Result<String>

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

    override fun updateSavedDisplayBrightness(displayId: Int, linear: Float): Boolean = false

    override fun getImePinMode(): Int = -1

    override fun setImePinMode(mode: Int): Boolean = false

    override fun swapDisplayTasks(): Boolean = false

    override fun clearRecentTasks(): Boolean = false

    override fun forceStopPackage(packageName: String): Boolean {
        return root.exec("am force-stop ${RootClient.quote(packageName)}").isSuccess
    }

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
        return root.exec("cmd notification set_dnd ${if (enabled) "on" else "off"}").isSuccess
    }

    override fun setAirplaneMode(enabled: Boolean): Boolean {
        return root.exec("cmd connectivity airplane-mode ${if (enabled) "enable" else "disable"}").isSuccess
    }

    override fun getSurfaceFlingerFlips(): Long? {
        val output = root.exec("service call SurfaceFlinger 1013").getOrNull() ?: return null
        return parseSurfaceFlingerParcelFlips(output)
    }

    override fun getPerGameFps(): Float? = null

    override fun getScreenCastInfo(): ScreenCastInfo? = null

    override fun disconnectScreenCast(): Boolean = false

    override fun captureScreenshot(target: ScreenshotTarget, combineBoth: Boolean): Result<String> {
        return Result.failure(UnsupportedOperationException("Screenshot capture requires the root helper"))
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
    }
}
