package fi.voima.thor.core

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.media.audiofx.AudioEffect
import android.os.Build
import android.view.InputDevice
import android.view.KeyEvent
import androidx.annotation.StringRes
import fi.voima.thor.R
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.ui.screens.BugReport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

/** Which feature the player was trying when something went wrong. */
enum class ProblemArea(@StringRes val labelRes: Int) {
    PANEL(R.string.problem_area_panel),
    BUTTON(R.string.problem_area_button),
    SHORTCUTS(R.string.problem_area_shortcuts),
    RECENTS_SWAP(R.string.problem_area_recents_swap),
    SCREENSHOTS(R.string.problem_area_screenshots),
    KEYBOARD(R.string.problem_area_keyboard),
    SOUND(R.string.problem_area_sound),
    COLORS(R.string.problem_area_colors),
    GYRO(R.string.problem_area_gyro),
    REFRESH_RATE(R.string.problem_area_refresh_rate),
    SLEEP_LID(R.string.problem_area_sleep_lid),
    BRIGHTNESS_VOLUME(R.string.problem_area_brightness_volume),
    OTHER(R.string.problem_area_other);

    val label: String get() = str(labelRes)
}

enum class CheckStatus { WORKS, REFUSED, MISSING }

data class CheckItem(val name: String, val status: CheckStatus, val detail: String)

data class RootAuditEntry(
    val atMs: Long,
    val command: String,
    val durationMs: Long,
    val status: String,
    val reply: String?,
)

data class ButtonAuditEntry(
    val atMs: Long,
    val device: String,
    val vidPid: String,
    val keyCode: Int,
    val scanCode: Int,
    val action: String,
)

data class LidAuditEntry(
    val atMs: Long,
    val state: String,
    val source: String,
)

data class ExceptionAuditEntry(
    val atMs: Long,
    val area: String,
    val type: String,
    val message: String,
)

data class RecordingState(
    val active: Boolean = false,
    val remainingSec: Int = 0,
    val startedAtMs: Long = 0L,
    val endedAtMs: Long = 0L,
)

/**
 * Lightweight, privacy-safe diagnostics for devices we don't own (such as the Retroid Pocket Duo).
 *
 * - Records nothing on a regular Thor ([Thor.underTest]): scrubbing every root reply costs time there for no report.
 * - Costs almost nothing while idle: small in-memory rings, zero background polling, nothing written to disk.
 * - "Record this problem" expands ring capacity for a short window (default 120 s) and ends automatically.
 * - Never records accounts, Wi-Fi names, addresses, serial numbers, typed text, clipboard, notifications,
 *   screenshots, or installed app lists. Raw button logging accepts only the console's own gamepad, never
 *   on-screen or attached keyboards.
 */
object DuoDiagnostics {
    const val DEFAULT_RECORD_SECONDS = 120
    private const val NORMAL_RING = 40
    private const val RECORD_RING = 240
    private const val FRAME_RING = 120

    private val lock = Any()
    private val rootRing = ArrayDeque<RootAuditEntry>(NORMAL_RING)
    private val buttonRing = ArrayDeque<ButtonAuditEntry>(NORMAL_RING)
    private val lidRing = ArrayDeque<LidAuditEntry>(NORMAL_RING)
    private val exceptionRing = ArrayDeque<ExceptionAuditEntry>(NORMAL_RING)
    private val frameTimesMs = ArrayDeque<Float>(FRAME_RING)

    @Volatile private var focusBefore: String? = null
    @Volatile private var focusAfter: String? = null

    private val _recording = MutableStateFlow(RecordingState())
    val recording: StateFlow<RecordingState> = _recording.asStateFlow()
    val isRecording: Boolean get() = _recording.value.active

    private val scope = CoroutineScope(Dispatchers.Default)
    private var recordingJob: Job? = null

    private val SENSITIVE_CMD = Regex("""(adb_temp_keys|wpa_supplicant|wifi|bssid|ssid|password|token|secret)""", RegexOption.IGNORE_CASE)

    /** Records one root call from [RootClient.exec]. */
    fun recordRootCall(command: String, durationMs: Long, status: String, reply: String?) {
        if (!Thor.underTest()) return
        val sensitive = SENSITIVE_CMD.containsMatchIn(command)
        val safeCmd = if (sensitive) sanitizeSensitiveCommand(command) else ReportScrub.clipLine(ReportScrub.scrub(command)).take(120)
        val safeReply = when {
            reply.isNullOrBlank() -> null
            sensitive -> "<redacted ${reply.length} chars>"
            else -> ReportScrub.clipLine(ReportScrub.scrub(reply.replace('\n', ' '))).take(140)
        }
        val entry = RootAuditEntry(System.currentTimeMillis(), safeCmd, durationMs, status, safeReply)
        synchronized(lock) {
            val cap = if (isRecording) RECORD_RING else NORMAL_RING
            while (rootRing.size >= cap) rootRing.removeFirst()
            rootRing.addLast(entry)
        }
    }

    private fun sanitizeSensitiveCommand(command: String): String {
        val first = command.trim().split(Regex("""\s+""")).take(2).joinToString(" ")
        return "$first <redacted>"
    }

    /**
     * Records a raw button press ONLY if it comes from the console's own built-in gamepad.
     * Never records on-screen keyboards, attached alphabetic keyboards, or printable text keys.
     */
    fun recordConsoleButton(event: KeyEvent) {
        if (!Thor.underTest()) return
        val device = event.device ?: return
        if (!isConsoleGamepad(device, event.keyCode)) return
        val action = when (event.action) {
            KeyEvent.ACTION_DOWN -> "DOWN"
            KeyEvent.ACTION_UP -> "UP"
            else -> return
        }
        if (event.repeatCount > 0) return
        val vidPid = "%04x:%04x".format(Locale.US, device.vendorId, device.productId)
        val entry = ButtonAuditEntry(
            atMs = System.currentTimeMillis(),
            device = ReportScrub.scrub(device.name ?: "gamepad").take(40),
            vidPid = vidPid,
            keyCode = event.keyCode,
            scanCode = event.scanCode,
            action = action,
        )
        synchronized(lock) {
            val cap = if (isRecording) RECORD_RING else NORMAL_RING
            while (buttonRing.size >= cap) buttonRing.removeFirst()
            buttonRing.addLast(entry)
        }
    }

    /** Pure helper for tests and runtime filtering: accepts only hardware gamepads and non-text keys. */
    fun isConsoleGamepad(device: InputDevice, keyCode: Int): Boolean {
        if (device.isVirtual) return false
        val sources = device.sources
        val hasGamepad = (sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
        if (!hasGamepad) return false
        if (device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC) return false
        return isAllowedConsoleKeyCode(keyCode)
    }

    internal fun isAllowedConsoleKeyCode(keyCode: Int): Boolean {
        // Reject letters, digits, space, enter, punctuation — keep only gamepad, dpad, media/system/vendor buttons.
        if (keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) return false
        if (keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) return false
        if (keyCode in setOf(
                KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DEL,
                KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_COMMA, KeyEvent.KEYCODE_PERIOD,
                KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_SEMICOLON,
                KeyEvent.KEYCODE_APOSTROPHE, KeyEvent.KEYCODE_SLASH, KeyEvent.KEYCODE_BACKSLASH,
                KeyEvent.KEYCODE_GRAVE, KeyEvent.KEYCODE_LEFT_BRACKET, KeyEvent.KEYCODE_RIGHT_BRACKET,
            )
        ) return false
        return true
    }

    fun recordLidEvent(state: String, source: String) {
        if (!Thor.underTest()) return
        val entry = LidAuditEntry(System.currentTimeMillis(), state, source)
        synchronized(lock) {
            val cap = if (isRecording) RECORD_RING else NORMAL_RING
            while (lidRing.size >= cap) lidRing.removeFirst()
            lidRing.addLast(entry)
        }
        PanelEvents.record("Lid", "$state ($source)")
    }

    fun recordException(area: String, error: Throwable) {
        if (!Thor.underTest()) return
        val entry = ExceptionAuditEntry(
            atMs = System.currentTimeMillis(),
            area = area,
            type = error.javaClass.simpleName,
            message = ReportScrub.clipLine(ReportScrub.scrub(error.message ?: "")).take(140),
        )
        synchronized(lock) {
            val cap = if (isRecording) RECORD_RING else NORMAL_RING
            while (exceptionRing.size >= cap) exceptionRing.removeFirst()
            exceptionRing.addLast(entry)
        }
    }

    fun recordFrameTimeMs(ms: Float) {
        if (ms <= 0f || ms > 10_000f) return
        synchronized(lock) {
            if (frameTimesMs.size >= FRAME_RING) frameTimesMs.removeFirst()
            frameTimesMs.addLast(ms)
        }
    }

    /** Starts a timed high-detail recording that ends automatically after [durationSec] seconds. */
    fun startRecording(context: Context, durationSec: Int = DEFAULT_RECORD_SECONDS) {
        val app = context.applicationContext
        val clamped = durationSec.coerceIn(10, 300)
        recordingJob?.cancel()
        val now = System.currentTimeMillis()
        focusAfter = null
        _recording.value = RecordingState(active = true, remainingSec = clamped, startedAtMs = now)
        PanelEvents.record("Diagnostics", "recording started (${clamped}s)")
        recordingJob = scope.launch {
            focusBefore = runCatching { FocusSnapshot.capture(app) }.getOrNull()
            var left = clamped
            while (left > 0 && _recording.value.active) {
                delay(1_000L)
                left--
                if (_recording.value.active) {
                    _recording.value = _recording.value.copy(remainingSec = left)
                }
            }
            if (_recording.value.active) {
                stopRecordingInternal(app, auto = true)
            }
        }
    }

    fun stopRecording(context: Context) {
        val app = context.applicationContext
        if (!_recording.value.active) return
        recordingJob?.cancel()
        recordingJob = null
        scope.launch { stopRecordingInternal(app, auto = false) }
    }

    private fun stopRecordingInternal(app: Context, auto: Boolean) {
        focusAfter = runCatching { FocusSnapshot.capture(app) }.getOrNull()
        val prev = _recording.value
        _recording.value = RecordingState(
            active = false,
            remainingSec = 0,
            startedAtMs = prev.startedAtMs,
            endedAtMs = System.currentTimeMillis(),
        )
        PanelEvents.record("Diagnostics", if (auto) "recording ended automatically" else "recording stopped")
    }

    fun rootCalls(): List<RootAuditEntry> = synchronized(lock) { rootRing.toList() }
    fun buttonEvents(): List<ButtonAuditEntry> = synchronized(lock) { buttonRing.toList() }
    fun lidEvents(): List<LidAuditEntry> = synchronized(lock) { lidRing.toList() }
    fun exceptions(): List<ExceptionAuditEntry> = synchronized(lock) { exceptionRing.toList() }

    fun frameSummary(): String {
        val samples = synchronized(lock) { frameTimesMs.toList() }
        if (samples.isEmpty()) return "No panel frames recorded yet\n"
        val sorted = samples.sorted()
        val p50 = sorted[sorted.size / 2]
        val p95 = sorted[((sorted.size - 1) * 0.95f).roundToInt().coerceIn(0, sorted.lastIndex)]
        val max = sorted.last()
        val jank = sorted.count { it > 16.7f }
        return String.format(
            Locale.US,
            "Samples: %d | p50: %.1f ms | p95: %.1f ms | max: %.1f ms | >16.7ms: %d\n",
            samples.size, p50, p95, max, jank,
        )
    }

    internal fun focusSnapshots(): Pair<String?, String?> = focusBefore to focusAfter

    /** For unit tests only. */
    internal fun clearForTest() {
        recordingJob?.cancel()
        recordingJob = null
        _recording.value = RecordingState()
        focusBefore = null
        focusAfter = null
        synchronized(lock) {
            rootRing.clear()
            buttonRing.clear()
            lidRing.clear()
            exceptionRing.clear()
            frameTimesMs.clear()
        }
    }
}

/** Captures which display and window currently have focus and which panel windows are up, scrubbed for privacy. */
object FocusSnapshot {
    fun capture(context: Context): String {
        val lines = mutableListOf<String>()
        val dm = context.getSystemService(DisplayManager::class.java)
        dm?.displays?.forEach { d ->
            val mode = d.mode
            lines += "Display ${d.displayId}: ${mode.physicalWidth}x${mode.physicalHeight} @ ${mode.refreshRate.roundToInt()}Hz state=${d.state}"
        }
        val winOut = RootClient.shared.run(
            "dumpsys window displays | grep -E 'Display #|mCurrentFocus|mFocusedApp' | tr '\\n' '|'",
        )
        if (!winOut.isNullOrBlank()) {
            winOut.split('|').map { it.trim() }.filter { it.isNotEmpty() }.take(16).forEach {
                lines += "Window: ${ReportScrub.scrub(it)}"
            }
        } else {
            lines += "Window focus: unavailable"
        }
        val inputOut = RootClient.shared.run(
            "dumpsys input | grep -E 'FocusedDisplayId|FocusedWindows|FocusedApplications' | tr '\\n' '|'",
        )
        if (!inputOut.isNullOrBlank()) {
            inputOut.split('|').map { it.trim() }.filter { it.isNotEmpty() }.take(12).forEach {
                lines += "Input: ${ReportScrub.scrub(it)}"
            }
        }
        val panelWins = RootClient.shared.run(
            "dumpsys window windows | grep -E 'Window #.*(voima|retroid|com\\.rp\\.)' | tr '\\n' '|'",
        )
        if (!panelWins.isNullOrBlank()) {
            panelWins.split('|').map { it.trim() }.filter { it.isNotEmpty() }.take(12).forEach {
                lines += "PanelWin: ${ReportScrub.scrub(it)}"
            }
        }
        return lines.joinToString("\n") + "\n"
    }
}

/** Safe, read-only self-check of every feature's building blocks on this device. */
object DeviceSelfCheck {
    fun run(context: Context): List<CheckItem> {
        val items = mutableListOf<CheckItem>()

        // 1. Root
        val uidRes = RootClient.shared.exec("id -u")
        val uid = uidRes.getOrNull()?.trim()
        items += when {
            uid == "0" -> CheckItem("Root (PServerBinder)", CheckStatus.WORKS, "uid=0")
            uidRes.isFailure -> CheckItem("Root (PServerBinder)", CheckStatus.REFUSED, uidRes.exceptionOrNull()?.message ?: "failed")
            else -> CheckItem("Root (PServerBinder)", CheckStatus.REFUSED, "uid=${uid ?: "null"}")
        }

        // 2. Displays
        val dm = context.getSystemService(DisplayManager::class.java)
        val top = dm?.getDisplay(Thor.TOP_DISPLAY)
        val bottom = dm?.getDisplay(Thor.BOTTOM_DISPLAY)
        items += if (top != null && bottom != null) {
            CheckItem(
                "Dual displays",
                CheckStatus.WORKS,
                "top=${top.displayId}(${top.mode.physicalWidth}x${top.mode.physicalHeight}) bottom=${bottom.displayId}(${bottom.mode.physicalWidth}x${bottom.mode.physicalHeight})",
            )
        } else {
            CheckItem("Dual displays", CheckStatus.MISSING, "top=${top != null} bottom=${bottom != null} (expected ${Thor.TOP_DISPLAY} & ${Thor.BOTTOM_DISPLAY})")
        }

        // 3. Hardware gates (must stay closed on Duo)
        if (Thor.isDuo() || Thor.model() == null) {
            val fanReadClosed = !HardwareGate.mayRead("/sys/class/gpio5_pwm2/speed")
            val fanWriteClosed = !HardwareGate.mayWrite("/sys/class/gpio5_pwm2/duty")
            val cpuWriteClosed = !HardwareGate.mayWrite("/sys/devices/system/cpu/cpu0/cpufreq/scaling_max_freq")
            val perfModeClosed = !HardwareGate.mayWrite("performance_mode")
            val blPowerClosed = !HardwareGate.mayWrite("/sys/class/backlight/panel0-backlight/bl_power")
            val allClosed = fanReadClosed && fanWriteClosed && cpuWriteClosed && perfModeClosed && blPowerClosed
            items += CheckItem(
                "Hardware safety gates",
                if (allClosed) CheckStatus.WORKS else CheckStatus.REFUSED,
                if (allClosed) "all locked closed" else "unexpected gate open",
            )
        }

        // 4. Panel helper daemon
        val runtime = runCatching { PanelRuntime.get(context) }.getOrNull()
        val connected = runtime?.bridge?.daemon?.isConnected == true
        items += CheckItem(
            "Panel helper daemon",
            if (connected) CheckStatus.WORKS else CheckStatus.MISSING,
            if (connected) "connected" else "not connected",
        )

        // 5. Maker button / mapping service
        val mappingComp = ComponentName(Thor.profile.mappingPackage, "com.ro.mapping.service.ApiService")
        val mappingResolved = runCatching {
            context.packageManager.resolveService(Intent().setComponent(mappingComp), PackageManager.MATCH_DEFAULT_ONLY) != null
        }.getOrDefault(false)
        items += CheckItem(
            "Maker button service",
            if (mappingResolved) CheckStatus.WORKS else CheckStatus.MISSING,
            if (mappingResolved) "${Thor.profile.mappingPackage} ApiService found" else "${Thor.profile.mappingPackage} not found",
        )

        // 6. Built-in gamepad
        val gamepads = InputDevice.getDeviceIds().toList().mapNotNull { InputDevice.getDevice(it) }
            .filter { !it.isVirtual && ((it.sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD) && it.keyboardType != InputDevice.KEYBOARD_TYPE_ALPHABETIC }
        items += if (gamepads.isNotEmpty()) {
            val g = gamepads.first()
            CheckItem("Built-in controller", CheckStatus.WORKS, "${g.name} (%04x:%04x)".format(Locale.US, g.vendorId, g.productId))
        } else {
            CheckItem("Built-in controller", CheckStatus.MISSING, "no hardware gamepad found")
        }

        // 7. Lid switch (hall_switch)
        val lidNode = findLidSwitchNode()
        items += if (lidNode != null) {
            CheckItem("Lid switch (hall_switch)", CheckStatus.WORKS, lidNode)
        } else {
            CheckItem("Lid switch (hall_switch)", CheckStatus.MISSING, "not found in /sys/class/input")
        }

        // 8. Recent apps & Swap (IActivityTaskManager via helper)
        val atmOk = runCatching { runtime?.bridge?.worker?.isConnected == true }.getOrDefault(false)
        items += CheckItem(
            "Recent apps & Swap",
            if (atmOk) CheckStatus.WORKS else CheckStatus.MISSING,
            if (atmOk) "panel helper ready" else "panel helper disconnected",
        )

        // 9. Screenshots
        val screencapExists = File("/system/bin/screencap").exists()
        items += CheckItem(
            "Screenshots (screencap)",
            if (screencapExists) CheckStatus.WORKS else CheckStatus.MISSING,
            if (screencapExists) "ports ${Thor.profile.topPort}/${Thor.profile.bottomPort}" else "/system/bin/screencap missing",
        )

        // 10. Audio effects (Better Speakers & Equalizer)
        val effects = runCatching { AudioEffect.queryEffects()?.toList().orEmpty() }.getOrDefault(emptyList())
        val hasDp = effects.any { it.type == AudioEffect.EFFECT_TYPE_DYNAMICS_PROCESSING }
        val hasEq = effects.any { it.type == AudioEffect.EFFECT_TYPE_EQUALIZER }
        items += CheckItem(
            "Audio effects (Speakers & EQ)",
            if (hasDp && hasEq) CheckStatus.WORKS else if (hasDp || hasEq) CheckStatus.WORKS else CheckStatus.MISSING,
            "DynamicsProcessing=$hasDp Equalizer=$hasEq (${effects.size} total)",
        )

        // 11. Color strength (SurfaceFlinger saturation)
        val sat = readSystemProp("persist.sys.sf.color_saturation")
        items += CheckItem(
            "Color strength",
            if (uid == "0") CheckStatus.WORKS else CheckStatus.REFUSED,
            "stock saturation=${sat ?: "unset"}",
        )

        // 12. Gyroscope
        val gyro = context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        items += if (gyro != null) {
            CheckItem("Gyroscope", CheckStatus.WORKS, gyro.name)
        } else {
            CheckItem("Gyroscope", CheckStatus.MISSING, "no TYPE_GYROSCOPE sensor")
        }

        // 13. Refresh rate
        val modes = top?.supportedModes?.map { it.refreshRate.roundToInt() }?.distinct()?.sorted().orEmpty()
        items += if (modes.size > 1) {
            CheckItem("Refresh rate", CheckStatus.WORKS, modes.joinToString("/") + " Hz")
        } else {
            CheckItem("Refresh rate", CheckStatus.MISSING, if (modes.isEmpty()) "unknown" else "${modes.first()} Hz only")
        }

        // 14. Sleep building blocks
        val hasDeviceIdle = RootClient.shared.run("service check deviceidle")?.contains("found") == true
        items += CheckItem(
            "Sleep building blocks",
            if (hasDeviceIdle && lidNode != null) CheckStatus.WORKS else if (hasDeviceIdle) CheckStatus.WORKS else CheckStatus.MISSING,
            "deviceidle=$hasDeviceIdle lid=${lidNode ?: "none"}",
        )

        // 15. Instant Replay (Android 16 SurfaceControl.createDisplay check)
        val hasCreateDisplay = runCatching {
            Class.forName("android.view.SurfaceControl")
                .getDeclaredMethod("createDisplay", String::class.java, Boolean::class.javaPrimitiveType)
            true
        }.getOrDefault(false)
        items += CheckItem(
            "Instant Replay capture",
            if (hasCreateDisplay) CheckStatus.WORKS else CheckStatus.MISSING,
            if (hasCreateDisplay) "SurfaceControl.createDisplay present" else "SurfaceControl.createDisplay removed on Android ${Build.VERSION.RELEASE}",
        )

        return items
    }

    private fun findLidSwitchNode(): String? {
        val dir = File("/sys/class/input")
        val events = dir.listFiles { f -> f.name.startsWith("event") }?.sortedBy { it.name } ?: return null
        for (ev in events) {
            val name = runCatching { File(ev, "device/name").readText().trim() }.getOrNull()
            if (name == Thor.profile.lidSwitch) return "/dev/input/${ev.name} ($name)"
            val sw = runCatching { File(ev, "device/capabilities/sw").readText().trim() }.getOrNull()
            val swVal = sw?.split(' ')?.lastOrNull()?.toLongOrNull(16) ?: 0L
            if ((swVal and 1L) != 0L) return "/dev/input/${ev.name} (${name ?: "SW_LID"})"
        }
        return null
    }

    private fun readSystemProp(key: String): String? = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java, String::class.java)
            .invoke(null, key, "") as? String
    }.getOrNull()?.ifEmpty { null }
}

/** Builds a complete, privacy-scrubbed problem report ready to save or share. */
object ProblemReport {
    const val PRIVACY =
        "Nothing is sent by itself — you save and share this file. It holds your chosen problem area, " +
            "device/firmware info, self-check results, focus/window state, recent Voimathor events, root call status, " +
            "frame times, console gamepad button codes, lid events, and crashes. " +
            "No accounts, Wi-Fi names, IP/MAC addresses, serial numbers, typed text, clipboard, notifications, screenshots, or list of installed apps."

    fun build(
        context: Context,
        area: ProblemArea,
        expected: String,
        selfCheck: List<CheckItem>? = null,
        zone: TimeZone = TimeZone.getDefault(),
    ): String {
        val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).apply { timeZone = zone }
        val checks = selfCheck ?: runCatching { DeviceSelfCheck.run(context) }.getOrDefault(emptyList())
        val focusNow = runCatching { FocusSnapshot.capture(context) }.getOrElse { "Could not capture: ${it.javaClass.simpleName}\n" }
        val (focusBefore, focusAfter) = DuoDiagnostics.focusSnapshots()
        val rec = DuoDiagnostics.recording.value

        return buildString {
            append("Voimathor problem report\n")
            append(PRIVACY).append('\n')
            append("Problem area: ").append(area.name).append('\n')
            append("Expected: ").append(ReportScrub.clipLine(ReportScrub.scrub(expected.trim())).ifEmpty { "(none)" }).append('\n')
            append("Device profile: ").append(Thor.model()?.name ?: "UNKNOWN").append(" (builtFor=").append(Thor.builtFor?.name ?: "THOR").append(")\n")
            if (rec.startedAtMs > 0L) {
                append("Recording: active=").append(rec.active)
                    .append(" started=").append(clock.format(Date(rec.startedAtMs)))
                if (rec.endedAtMs > 0L) append(" ended=").append(clock.format(Date(rec.endedAtMs)))
                append('\n')
            }

            append("\n-------- Self-check --------\n")
            if (checks.isEmpty()) {
                append("Not run\n")
            } else {
                checks.forEach { c ->
                    append('[').append(c.status.name).append("] ").append(c.name).append(": ").append(ReportScrub.scrub(c.detail)).append('\n')
                }
            }

            append("\n-------- Focus and windows (now) --------\n")
            append(focusNow.trimEnd()).append('\n')
            if (!focusBefore.isNullOrBlank()) {
                append("\n-------- Focus and windows (recording start) --------\n")
                append(focusBefore.trimEnd()).append('\n')
            }
            if (!focusAfter.isNullOrBlank()) {
                append("\n-------- Focus and windows (recording end) --------\n")
                append(focusAfter.trimEnd()).append('\n')
            }

            append("\n-------- Console button events --------\n")
            val buttons = DuoDiagnostics.buttonEvents()
            if (buttons.isEmpty()) append("None recorded\n")
            buttons.forEach { b ->
                append(clock.format(Date(b.atMs))).append("  ").append(b.action)
                    .append(" key=").append(b.keyCode).append(" scan=").append(b.scanCode)
                    .append(" [").append(b.vidPid).append(' ').append(b.device).append("]\n")
            }

            append("\n-------- Lid events --------\n")
            val lids = DuoDiagnostics.lidEvents()
            if (lids.isEmpty()) append("None recorded\n")
            lids.forEach { l ->
                append(clock.format(Date(l.atMs))).append("  ").append(l.state).append(" (").append(l.source).append(")\n")
            }

            append("\n-------- Root calls --------\n")
            val roots = DuoDiagnostics.rootCalls()
            if (roots.isEmpty()) append("None recorded\n")
            roots.forEach { r ->
                append(clock.format(Date(r.atMs))).append("  [").append(r.status).append(" ")
                    .append(r.durationMs).append("ms] ").append(r.command)
                if (!r.reply.isNullOrBlank()) append(" -> ").append(r.reply)
                append('\n')
            }

            append("\n-------- Panel frame times --------\n")
            append(DuoDiagnostics.frameSummary())

            append("\n-------- Non-fatal exceptions --------\n")
            val exs = DuoDiagnostics.exceptions()
            if (exs.isEmpty()) append("None recorded\n")
            exs.forEach { e ->
                append(clock.format(Date(e.atMs))).append("  [").append(e.area).append("] ")
                    .append(e.type).append(": ").append(e.message).append('\n')
            }

            append("\n======== Full device report ========\n")
            append(runCatching { BugReport.read(context) }.getOrElse { "Could not read: ${it.javaClass.simpleName}\n" })
        }
    }

    fun suggestedFileName(nowMs: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(nowMs))
        return "voimathor-duo-report-$stamp.txt"
    }
}
