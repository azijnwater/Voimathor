package fi.voima.thor.ui.screens

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.provider.Settings
import android.view.Display
import fi.voima.thor.core.Thor
import fi.voima.thor.core.VendorFirmware
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootExec
import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.device.RealSysFs
import fi.voima.thor.power.device.SysFs
import fi.voima.thor.power.device.ThorLayout
import fi.voima.thor.sleep.InputDevices

/**
 * The bug report's "Thor Lite hardware" section: what a Lite owner can tell us that no public source does.
 * Every read is a plain read; nothing here writes.
 */
internal object LiteReport {
    /** One screen; [port] is SurfaceFlinger's, the low byte of its physical id. */
    data class Screen(val id: Int, val width: Int, val height: Int, val density: Int, val rates: List<Int>, val port: Int?)

    data class Facts(
        val build: List<Pair<String, String>>,
        val screens: List<Screen>,
        /** `type temperature` of each thermal zone, in order. */
        val zones: List<String>?,
        /** `type current/max` of each cooling device. */
        val cooling: List<String>?,
        val cpu: List<String>,
        val gpu: String?,
        /** The nodes of AYN's fan driver with their values; the tachometer is only named, since reading it is slow. */
        val fan: List<String>?,
        val hwmon: List<String>?,
        val leds: List<String>?,
        val lid: String?,
        val powerButton: String?,
        val inputs: List<String>,
        val otherInputs: Int,
        /** AYN's switches and their values; null is not set. */
        val switches: List<Pair<String, String?>>,
        /** AYN's services and whether each is there; null when it couldn't be asked. */
        val services: List<Pair<String, Boolean?>>,
        val packages: List<String>?,
    )

    fun text(f: Facts): String = buildString {
        fun line(name: String, value: Any?) = append(name).append(": ").append(value ?: "unreadable").append('\n')
        fun list(name: String, values: List<String>?) = line(name, values?.joinToString("; ")?.ifEmpty { "none" })
        f.build.forEach { (name, value) -> line(name, value) }
        if (f.screens.isEmpty()) line("Screens", null)
        f.screens.forEach { s ->
            line("Screen ${s.id}", "${s.width}x${s.height}, ${s.density} dpi, ${s.rates.joinToString("/")} Hz, port ${s.port ?: "unknown"}")
        }
        list("Thermal zones", f.zones)
        list("Cooling devices", f.cooling)
        f.cpu.forEach { line("CPU", it) }
        line("GPU", f.gpu)
        list("Fan nodes", f.fan)
        list("Sensors and fans (hwmon)", f.hwmon)
        list("Lights", f.leds)
        line("Lid sensor", f.lid ?: "not found")
        line("Power button", f.powerButton ?: "not found")
        list("Built-in inputs", f.inputs)
        line("Other inputs", f.otherInputs)
        f.switches.forEach { (key, value) -> line(key, value ?: "not set") }
        f.services.forEach { (name, there) -> line(name, there?.let { if (it) "running" else "not found" }) }
        list("AYN apps", f.packages)
    }

    fun read(context: Context, root: RootExec = RootClient.shared, fs: SysFs = RealSysFs, devices: InputDevices = InputDevices()): Facts {
        fun rows(command: String): List<String>? = root.exec("{ $command; } 2>/dev/null | tr '\\n' '|'").getOrNull()?.let(::split)
        val names = rows("cat /sys/class/input/event*/device/name").orEmpty()
        return Facts(
            build = listOf("Device" to Build.DEVICE, "Board" to Build.BOARD, "Hardware" to Build.HARDWARE),
            screens = screens(context),
            zones = rows("for z in $THERMAL/thermal_zone*; do echo \$(cat \$z/type \$z/temp); done"),
            cooling = rows("for c in $THERMAL/cooling_device*; do echo \$(cat \$c/type \$c/cur_state \$c/max_state); done"),
            cpu = ThorLayout.policies(fs).map { p ->
                "policy${p.id}, cores ${p.cpus.joinToString(",")}, ${p.freqsKhz.joinToString(" ")} kHz, ${p.governors.joinToString(" ")}"
            },
            gpu = ThorLayout.gpu(fs)?.let { "${it.dir}, ${it.freqsHz.joinToString(" ")} Hz" },
            fan = rows("cd ${FanNodes.DIR} && { for f in duty period state; do echo \$f \$(cat \$f); done; ls; }"),
            hwmon = rows("for h in /sys/class/hwmon/hwmon*; do echo \$(cat \$h/name) \$(ls \$h | grep -E '^(pwm|fan)'); done"),
            leds = rows("ls /sys/class/leds"),
            lid = devices.lid()?.let { "${it.path}, found by ${it.foundBy.name.lowercase()}" },
            powerButton = devices.powerButton()?.path,
            inputs = names.filter(::builtIn),
            otherInputs = names.count { !builtIn(it) },
            switches = VendorFirmware.KEYS.sorted().map { it to systemSetting(context, it) },
            services = SERVICES.map { name ->
                name to root.exec("service check $name").getOrNull()?.let { "not found" !in it }
            },
            packages = rows("pm list packages | grep -E 'com\\.(odin|ayn|ro|rp|moorechip|retroidpocket)\\.'")?.map { it.removePrefix("package:") },
        )
    }

    private fun screens(context: Context): List<Screen> =
        context.getSystemService(DisplayManager::class.java)?.displays.orEmpty()
            .filter { it.displayId == Thor.TOP_DISPLAY || it.displayId == Thor.BOTTOM_DISPLAY || it.flags and Display.FLAG_PRIVATE == 0 }
            .map { d ->
                val metrics = android.util.DisplayMetrics().also { @Suppress("DEPRECATION") d.getRealMetrics(it) }
                Screen(
                    d.displayId, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi,
                    d.supportedModes.map { Math.round(it.refreshRate) }.distinct().sorted(), port(uniqueId(d)),
                )
            }

    private fun uniqueId(d: Display): String? = runCatching { Display::class.java.getMethod("getUniqueId").invoke(d) as? String }.getOrNull()

    /** `local:<physical id>`: the id's low byte is the port. The id itself stays out of the report. */
    internal fun port(uniqueId: String?): Int? =
        uniqueId?.takeIf { it.startsWith("local:") }?.removePrefix("local:")?.toULongOrNull()?.let { (it and 0xffu).toInt() }

    internal fun split(reply: String): List<String> = reply.split('|').map { it.trim() }.filter { it.isNotEmpty() }

    /** Names only what is part of a handheld: a paired controller's name can hold its owner's. */
    internal fun builtIn(name: String): Boolean = BUILT_IN.any { name.startsWith(it, ignoreCase = true) }

    private fun systemSetting(context: Context, key: String): String? =
        runCatching { Settings.System.getString(context.contentResolver, key) }.getOrNull()

    private const val THERMAL = ThorLayout.THERMAL
    private val SERVICES = listOf("PServerBinder", "SettingsController")
    private val BUILT_IN = listOf(
        "hall", "gpio", "soc:gpio", "pmic", "qpnp", "fts", "focaltech", "goodix", "uinput-fp", "kona-", "retroid pocket gamepad", "odin controller",
    )
}
