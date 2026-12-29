package fi.voima.thor.duo

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Point
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaCodecList
import android.media.audiofx.AudioEffect
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.os.VibratorManager
import android.provider.Settings
import android.system.Os
import android.system.OsConstants
import android.view.Display
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import fi.voima.thor.core.ReportScrub
import java.io.File
import java.util.Locale

/**
 * What this device is, as text for the player to read and share. Every read is plain and passive. Left out on purpose:
 * serial numbers, accounts, the player's apps, networks, location and any name a player can give a device.
 */
class DuoReport(private val context: Context, private val sys: SysPaths = SysPaths()) {
    /** [masked] runs the lines through [ReportScrub]. Build and package versions look like addresses to it, so those don't. */
    private class Part(val title: String, val masked: Boolean = true, val lines: () -> List<String>)

    private val parts = listOf(
        Part("Device", masked = false, ::device),
        Part("Memory and storage") { memory() },
        Part("Screens") { screens() },
        Part("Processor") { processor() },
        Part("Graphics", masked = false, ::graphics),
        Part("Temperatures and cooling") { thermal() },
        Part("Battery") { battery() },
        Part("Built-in controls") { inputs() },
        Part("Sensors and vibration") { sensors() },
        Part("Sound") { sound() },
        Part("Hardware folders, names only") { folders() },
        Part("Hardware files, permissions only") { SysPaths.CHECKED.map { "$it: ${sys.access(it)}" } },
        Part("System settings for the hardware") { settings() },
        Part("The maker's own apps", masked = false, ::makerApps),
        Part("Root and services, looked at without asking for it") { root() },
        Part("Video, audio and screen capture") { encoders() },
        Part("Android 16 API signatures (passive)", masked = false, ApiProbe::inspect),
        Part("Android features") { features() },
    )

    /** Takes a while; not for the main thread. A part that fails or hangs is noted and the rest follows. */
    fun collect(): String = parts.joinToString("\n\n") { part ->
        val lines = when (val got = attempt(PART_LIMIT_MS, part.lines)) {
            is Attempt.Done -> got.value.ifEmpty { listOf("nothing found") }
            is Attempt.Skipped -> listOf("skipped: ${got.why}")
        }
        (listOf("## ${part.title}") + if (part.masked) lines.map(ReportScrub::scrub) else lines).joinToString("\n")
    }

    private fun device() = listOf(
        "Model: ${Build.MODEL}", "Maker: ${Build.MANUFACTURER}", "Brand: ${Build.BRAND}", "Product: ${Build.PRODUCT}",
        "Device: ${Build.DEVICE}", "Board: ${Build.BOARD}", "Hardware: ${Build.HARDWARE}",
        "Chip: ${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}",
        "Android: ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT}", "Security patch: ${Build.VERSION.SECURITY_PATCH}",
        "Firmware: ${Build.DISPLAY}", "Fingerprint: ${Build.FINGERPRINT}", "Build type: ${Build.TYPE}, ${Build.TAGS}",
        "Kernel: ${System.getProperty("os.version")}", "ABI: ${Build.SUPPORTED_ABIS.joinToString()}",
        "Page size: ${Os.sysconf(OsConstants._SC_PAGESIZE)}",
    )

    private fun memory(): List<String> {
        val info = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val storage = StatFs(Environment.getDataDirectory().path)
        return listOf(
            "Memory: ${mb(info.totalMem)} MB, ${mb(info.availMem)} MB free",
            "Storage for apps: ${mb(storage.totalBytes)} MB, ${mb(storage.availableBytes)} MB free",
        )
    }

    private fun mb(bytes: Long) = bytes / (1024 * 1024)

    private fun screens(): List<String> {
        val displays = context.getSystemService(DisplayManager::class.java).displays
        val panel = Intent(context, DuoPanelActivity::class.java)
        val backlights = listOf("panel0-backlight", "panel1-backlight").mapNotNull { bl ->
            val max = sys.read("/sys/class/backlight/$bl/max_brightness")
            val cur = sys.read("/sys/class/backlight/$bl/brightness")
            if (max != null || cur != null) "Backlight $bl: now=${cur ?: "?"}, max=${max ?: "?"}" else null
        }
        return displays.sortedBy { it.displayId }.flatMap { d ->
            val size = Point().also { @Suppress("DEPRECATION") d.getRealSize(it) }
            val dispCtx = context.createDisplayContext(d)
            val metrics = dispCtx.resources.displayMetrics
            val maxBounds = runCatching { dispCtx.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds }.getOrNull()
            val mode = d.mode
            val allowed = context.getSystemService(ActivityManager::class.java).isActivityStartAllowedOnDisplay(context, d.displayId, panel)
            listOfNotNull(
                "Screen ${d.displayId}${if (d.displayId == Display.DEFAULT_DISPLAY) " (default)" else ""}: real ${size.x} x ${size.y}" +
                    (maxBounds?.let { ", window ${it.width()} x ${it.height()}" } ?: "") +
                    ", ${metrics.densityDpi} dpi, rotation ${d.rotation * 90}, state ${d.state}",
                "  active mode ${mode.physicalWidth}x${mode.physicalHeight}@${rate(mode.refreshRate)}, now ${rate(d.refreshRate)} Hz, " +
                    "modes ${d.supportedModes.joinToString { "${it.physicalWidth}x${it.physicalHeight}@${rate(it.refreshRate)}" }}",
                "  flags: ${flags(d.flags)}, HDR ${d.isHdr}, wide colour ${d.isWideColorGamut}",
                d.cutout?.let { "  cutout: ${it.boundingRects.joinToString { r -> r.toShortString() }}" },
                "  this app may open a window here: ${if (allowed) "yes" else "no"}",
            )
        } + backlights
    }

    private fun rate(hz: Float) = String.format(Locale.US, "%.1f", hz)

    private fun flags(flags: Int): String = listOf(
        Display.FLAG_PRESENTATION to "presentation", Display.FLAG_PRIVATE to "private", Display.FLAG_SECURE to "secure",
        Display.FLAG_SUPPORTS_PROTECTED_BUFFERS to "protected buffers", Display.FLAG_ROUND to "round",
    ).filter { flags and it.first != 0 }.joinToString { it.second }.ifEmpty { "none" } + " (0x${Integer.toHexString(flags)})"

    private fun processor(): List<String> = listOf("Cores: ${Runtime.getRuntime().availableProcessors()}") + sys.cpuClusters().flatMap { c ->
        fun value(name: String) = sys.read("${c.dir}/$name") ?: "not readable"
        listOf(
            "Cluster ${c.policy}: cores ${value("related_cpus")}, governor ${value("scaling_governor")}",
            "  hardware ${value("cpuinfo_min_freq")} to ${value("cpuinfo_max_freq")} kHz, allowed ${value("scaling_min_freq")} to " +
                "${value("scaling_max_freq")} kHz, now ${value("scaling_cur_freq")} kHz",
            "  steps: ${value("scaling_available_frequencies")}",
        )
    }

    private fun graphics(): List<String> = glNames() +
        listOf("gpu_model", "clock_mhz", "max_clock_mhz", "gpu_busy_percentage").map { "$it: ${sys.read("${SysPaths.GPU}/$it") ?: "not readable"}" }

    /** The driver's own names, from a one-pixel surface that is never shown. */
    private fun glNames(): List<String> {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return listOf("OpenGL: not available")
        val configs = arrayOfNulls<EGLConfig>(1)
        val none = EGL14.EGL_NONE
        val wanted = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, none)
        EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, IntArray(1), 0)
        val gl = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, none), 0)
        val surface = EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, none), 0)
        try {
            EGL14.eglMakeCurrent(display, surface, surface, gl)
            return listOf("OpenGL: ${GLES20.glGetString(GLES20.GL_RENDERER)}, ${GLES20.glGetString(GLES20.GL_VERSION)}")
        } finally {
            // The display stays initialised: this process draws its own windows through it.
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, surface)
            EGL14.eglDestroyContext(display, gl)
        }
    }

    private fun thermal(): List<String> {
        val power = context.getSystemService(PowerManager::class.java)
        val entries = sys.names(SysPaths.THERMAL)
        fun types(prefix: String) = entries.orEmpty().filter { it.startsWith(prefix) }.sortedBy { it.removePrefix(prefix).toIntOrNull() }
            .joinToString { "${it.removePrefix(prefix)} ${sys.read("${SysPaths.THERMAL}/$it/type") ?: "?"}" }.ifEmpty { "none readable" }
        val keyTemps = entries.orEmpty().filter { it.startsWith("thermal_zone") }.mapNotNull { zone ->
            val type = sys.read("${SysPaths.THERMAL}/$zone/type") ?: return@mapNotNull null
            if (type !in setOf("cpuss-0", "cpuss-1", "gpuss-0", "gpuss-1", "battery")) return@mapNotNull null
            val raw = sys.read("${SysPaths.THERMAL}/$zone/temp")?.toFloatOrNull() ?: return@mapNotNull null
            val c = if (raw > 200f) raw / 1000f else raw
            "$type ${String.format(Locale.US, "%.1f", c)} °C"
        }
        return listOfNotNull(
            "Android's heat status: ${power.currentThermalStatus} (0 is none, 6 is shutdown), headroom in 10 s ${power.getThermalHeadroom(10)}",
            keyTemps.takeIf { it.isNotEmpty() }?.let { "Key temperatures now: ${it.joinToString()}" },
            if (entries == null) "Zones: hidden from apps" else "Zones: ${types("thermal_zone")}",
            "Cooling devices: ${types("cooling_device")}",
            "Sensor chips: ${sys.names(SysPaths.HWMON).orEmpty().joinToString { "$it ${sys.read("${SysPaths.HWMON}/$it/name") ?: "?"}" }.ifEmpty { "none readable" }}",
        )
    }

    private fun battery(): List<String> {
        val now = batteryNow(context)
        return listOf(
            "Level ${now.percent}%, ${now.celsius} °C, ${now.millivolts} mV, ${now.milliamps} mA",
            "Charging: ${now.charging}, plugged ${now.plugged}, health ${now.health}, type ${now.technology}",
        )
    }

    private fun inputs(): List<String> {
        val manager = context.getSystemService(InputManager::class.java)
        val (added, own) = manager.inputDeviceIds.toList().mapNotNull(manager::getInputDevice).partition { it.isExternal }
        fun describe(label: String, d: InputDevice): List<String> {
            val keys = GAMEPAD_KEYS.zip(d.hasKeys(*GAMEPAD_KEYS.toIntArray()).toList()).filter { it.second }
                .joinToString(" ") { KeyEvent.keyCodeToString(it.first).removePrefix("KEYCODE_") }
            val axes = d.motionRanges.joinToString {
                "${MotionEvent.axisToString(it.axis).removePrefix("AXIS_")} ${it.min}..${it.max}${if (it.flat > 0f) " flat ${it.flat}" else ""}"
            }
            return listOfNotNull(
                "$label: ${sources(d)}, id ${Integer.toHexString(d.vendorId)}:${Integer.toHexString(d.productId)}, vibrators ${d.vibratorManager.vibratorIds.size}",
                "  buttons: $keys".takeIf { keys.isNotEmpty() },
                "  axes: $axes".takeIf { axes.isNotEmpty() },
            )
        }
        // Built-in serial gamepads on some handhelds report isExternal=true; log gamepad/joystick capabilities without ever printing external names.
        val (extControllers, otherExternal) = added.partition {
            it.supportsSource(InputDevice.SOURCE_GAMEPAD) || it.supportsSource(InputDevice.SOURCE_JOYSTICK)
        }
        return own.flatMap { describe(it.name, it) } +
            extControllers.flatMapIndexed { i, d -> describe("External controller #${i + 1} (name left out)", d) } +
            "Other external devices: ${otherExternal.size} (names left out)"
    }

    private fun sources(d: InputDevice): String = listOf(
        InputDevice.SOURCE_GAMEPAD to "gamepad", InputDevice.SOURCE_JOYSTICK to "joystick", InputDevice.SOURCE_TOUCHSCREEN to "touchscreen",
        InputDevice.SOURCE_DPAD to "d-pad", InputDevice.SOURCE_MOUSE to "mouse", InputDevice.SOURCE_KEYBOARD to "keys",
    ).filter { d.supportsSource(it.first) }.joinToString(" ") { it.second }.ifEmpty { "other" }

    private fun sensors(): List<String> {
        val vibrator = context.getSystemService(VibratorManager::class.java)
        return context.getSystemService(SensorManager::class.java).getSensorList(Sensor.TYPE_ALL).map { "${it.name}: ${it.stringType}" } +
            "Vibrators: ${vibrator.vibratorIds.size}, strength control ${vibrator.defaultVibrator.hasAmplitudeControl()}"
    }

    /** Audio capabilities for Better Speakers and Equalizer: effects, output device types (no personal names), rates and buffer size. */
    private fun sound(): List<String> {
        val audio = context.getSystemService(AudioManager::class.java)
        val out = mutableListOf<String>()
        val rate = audio.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE) ?: "unknown"
        val frames = audio.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER) ?: "unknown"
        val unprocessed = audio.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) ?: "unknown"
        out += "Output rate: $rate Hz, frames per buffer: $frames, unprocessed: $unprocessed, volume fixed: ${audio.isVolumeFixed}, music steps: ${audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}"
        val devices = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        out += "Output devices (${devices.size}, names left out):"
        devices.forEach { d ->
            val rates = d.sampleRates.joinToString("/").ifEmpty { "any" }
            val ch = d.channelCounts.joinToString("/").ifEmpty { "any" }
            val enc = d.encodings.joinToString("/").ifEmpty { "any" }
            out += "  ${audioDeviceType(d.type)}: channels=$ch, rates=$rates, encodings=$enc"
        }
        val effects = runCatching { AudioEffect.queryEffects().orEmpty().toList() }.getOrElse { emptyList() }
        out += "Audio effects (${effects.size}):"
        effects.forEach { e ->
            out += "  ${e.name} | implementor=${e.implementor} | type=${e.type} | uuid=${e.uuid} | mode=${e.connectMode}"
        }
        return out
    }

    private fun audioDeviceType(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "BUILTIN_EARPIECE"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "BUILTIN_SPEAKER"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "WIRED_HEADSET"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "WIRED_HEADPHONES"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BLUETOOTH_SCO"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BLUETOOTH_A2DP"
        AudioDeviceInfo.TYPE_HDMI -> "HDMI"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB_DEVICE"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB_HEADSET"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE_HEADSET"
        AudioDeviceInfo.TYPE_BLE_SPEAKER -> "BLE_SPEAKER"
        AudioDeviceInfo.TYPE_TELEPHONY -> "TELEPHONY"
        else -> "TYPE_$type"
    }

    private fun folders(): List<String> = SysPaths.FOLDERS.map { "$it: ${sys.names(it)?.joinToString(" ") ?: "not there or hidden from apps"}" }

    private fun settings(): List<String> {
        fun read(uri: android.net.Uri, prefix: String) =
            context.contentResolver.query(uri, arrayOf("name", "value"), null, null, null)?.use { rows ->
                buildList {
                    while (rows.moveToNext()) {
                        val name = rows.getString(0) ?: continue
                        val line = MakerSettings.line(name, rows.getString(1)) ?: continue
                        add(if (prefix.isEmpty()) line else "$prefix/$line")
                    }
                }.sorted()
            } ?: listOf("${prefix.ifEmpty { "system" }}: not readable")
        return read(Settings.System.CONTENT_URI, "") + read(Settings.Global.CONTENT_URI, "global")
    }

    private fun makerApps(): List<String> = MAKER_APPS.map { name ->
        val version = try {
            context.packageManager.getPackageInfo(name, 0).let { "${it.versionName} (${it.longVersionCode})" }
        } catch (_: PackageManager.NameNotFoundException) {
            "not installed"
        }
        "$name: $version"
    }

    /** Files that would be there on a rooted device, and whether Voimathor's target services exist. Nothing is run or called. */
    private fun root(): List<String> {
        val services = listOf(
            "PServerBinder", "SettingsController", "SurfaceFlinger", "display", "window", "activity",
            "activity_task", "audio", "media_projection", "deviceidle", "sensor_privacy", "statusbar", "input", "input_method",
        )
        val mapping = runCatching {
            val intent = Intent("com.ro.mapping.action.MAPPING_SERVICE").setPackage("com.rp.mapping")
            context.packageManager.resolveService(intent, 0)?.serviceInfo?.let { "${it.packageName}/${it.name} (exported=${it.exported})" } ?: "not resolved"
        }.getOrElse { "check failed" }
        val homePkg = runCatching {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val pkg = context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
            DuoModes.sanitizePackageName(pkg)
        }.getOrElse { "unknown" }
        return SysPaths.ROOT_FILES.map { "$it: ${sys.access(it)}" } +
            services.map {
                "Service $it: ${attempt(1_000) { serviceExists(it) }.orNull().let { there -> when (there) { true -> "there"; false -> "not there or hidden"; null -> "not known" } }}"
            } +
            listOf("Mapping service (com.rp.mapping): $mapping", "Default home package: $homePkg")
    }

    @android.annotation.SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun serviceExists(name: String): Boolean =
        Class.forName("android.os.ServiceManager").getMethod("checkService", String::class.java).invoke(null, name) != null

    private fun encoders(): List<String> {
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        val video = codecs
            .filter { it.isEncoder && it.isHardwareAccelerated && !it.isAlias }
            .flatMap { codec ->
                codec.supportedTypes.filter { it.startsWith("video/") }.map { type ->
                    val cap = codec.getCapabilitiesForType(type).videoCapabilities
                    "${codec.name}: $type up to ${cap.supportedWidths.upper} x ${cap.supportedHeights.upper}"
                }
            }
        val audio = codecs
            .filter { it.isEncoder && !it.isAlias }
            .flatMap { codec ->
                codec.supportedTypes.filter { it == "audio/mp4a-latm" }.map { "${codec.name}: $it" }
            }
        val scMethods = runCatching {
            val wanted = setOf("createDisplay", "destroyDisplay", "getPhysicalDisplayIds", "getPhysicalDisplayToken", "captureDisplay", "mirrorDisplay")
            Class.forName("android.view.SurfaceControl").declaredMethods
                .map { it.name }.filter { it in wanted }.distinct().sorted().joinToString()
                .ifEmpty { "none visible" }
        }.getOrElse { "not accessible (${it.javaClass.simpleName})" }
        return video + audio + listOf("SurfaceControl methods: $scMethods")
    }

    private fun features(): List<String> =
        context.packageManager.systemAvailableFeatures.mapNotNull { f -> f.name?.let { if (f.version != 0) "$it ${f.version}" else it } }.sorted()

    companion object {
        private const val PART_LIMIT_MS = 6_000L
        val MAKER_APPS = listOf(
            "com.retroidpocket.dualscreen.assistant", "com.retroidpocket.gamelauncher", "com.rp.settings", "com.rp.mapping", "com.rp.gameassistant",
        )
        private val GAMEPAD_KEYS = listOf(
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2,
            KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT,
            KeyEvent.KEYCODE_BUTTON_MODE, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_POWER,
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_F1, KeyEvent.KEYCODE_F12,
        )
    }
}

/** The battery as Android last announced it, with the current read now. */
data class BatteryNow(
    val percent: Int, val celsius: Float, val millivolts: Int, val milliamps: Int, val charging: Boolean, val plugged: Int, val health: Int,
    val technology: String,
) {
    /** Above zero while the battery empties, below while it charges. Makers disagree on the sign of the current, so it isn't used. */
    val watts: Float get() = kotlin.math.abs(millivolts / 1000f * milliamps / 1000f) * if (charging) -1 else 1
}

fun batteryNow(context: Context): BatteryNow {
    val sent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    fun of(key: String) = sent?.getIntExtra(key, 0) ?: 0
    val microamps = context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
    return BatteryNow(
        percent = of(BatteryManager.EXTRA_LEVEL) * 100 / of(BatteryManager.EXTRA_SCALE).coerceAtLeast(1),
        celsius = of(BatteryManager.EXTRA_TEMPERATURE) / 10f,
        millivolts = of(BatteryManager.EXTRA_VOLTAGE),
        milliamps = if (microamps == Int.MIN_VALUE) 0 else microamps / 1000,
        charging = of(BatteryManager.EXTRA_STATUS).let { it == BatteryManager.BATTERY_STATUS_CHARGING || it == BatteryManager.BATTERY_STATUS_FULL },
        plugged = of(BatteryManager.EXTRA_PLUGGED),
        health = of(BatteryManager.EXTRA_HEALTH),
        technology = sent?.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY).orEmpty(),
    )
}

/** Where the report and the play log wait until they are shared; Android clears it with the app. */
fun reportFolder(context: Context): File = File(context.cacheDir, "report").apply { mkdirs() }
