package fi.voima.thor.duo

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File

/**
 * The system paths the report looks at. Most are only named, with their permissions: a driver file can do anything when it
 * is read, and one on the Thor hangs the console. [read] takes only the standard kernel files in [mayRead].
 */
class SysPaths(private val root: File = File("/"), private val limitMs: Long = 400) {
    private var hung = 0

    fun names(path: String): List<String>? = guarded { File(root, path).list()?.sorted() }

    /** Whether [path] is there and what an app may do with it, without opening it. */
    fun access(path: String): String = guarded {
        val file = File(root, path)
        try {
            val stat = Os.stat(file.path)
            val may = listOfNotNull("read".takeIf { file.canRead() }, "write".takeIf { file.canWrite() })
            "mode ${Integer.toOctalString(stat.st_mode and 0xFFF)}, owner ${stat.st_uid}, app may ${may.joinToString(" and ").ifEmpty { "do nothing" }}"
        } catch (e: ErrnoException) {
            if (e.errno == OsConstants.ENOENT) "not there" else "hidden from apps"
        }
    } ?: "skipped"

    fun read(path: String): String? {
        require(mayRead(path)) { "$path is only listed" }
        return guarded { File(root, path).takeIf { it.canRead() }?.readText()?.trim()?.replace(Regex("\\s+"), " ")?.take(300)?.ifEmpty { null } }
    }

    /** After three hanging paths the rest is left alone. */
    private fun <T> guarded(block: () -> T?): T? {
        if (hung >= 3) return null
        val result = attempt(limitMs, block)
        if (result is Attempt.Skipped && result.why == "took too long") hung++
        return result.orNull()
    }

    companion object {
        const val CPUFREQ = "/sys/devices/system/cpu/cpufreq"
        const val THERMAL = "/sys/class/thermal"
        const val HWMON = "/sys/class/hwmon"
        const val GPU = "/sys/class/kgsl/kgsl-3d0"

        /** Files of Android's common kernel and the GPU driver, whose read only returns a number or a name. */
        private val READABLE = listOf(
            Regex("$CPUFREQ/policy\\d+/(related_cpus|cpuinfo_min_freq|cpuinfo_max_freq|scaling_min_freq|scaling_max_freq|scaling_cur_freq|scaling_available_frequencies|scaling_governor)"),
            Regex("$THERMAL/(thermal_zone|cooling_device)\\d+/type"),
            Regex("$THERMAL/thermal_zone\\d+/temp"),
            Regex("$HWMON/hwmon\\d+/name"),
            Regex("$GPU/(gpu_model|clock_mhz|max_clock_mhz|gpu_busy_percentage)"),
            Regex("/sys/class/backlight/panel[01]-backlight/(brightness|max_brightness)"),
        )

        fun mayRead(path: String): Boolean = READABLE.any { it.matches(path) }

        /** Folders whose contents are listed by name. */
        val FOLDERS = listOf(
            "/sys/class/gpio5_pwm2", "/sys/class/pwm", HWMON, "/sys/class/leds", "/sys/class/backlight",
            "/sys/class/power_supply", "/sys/class/qcom-battery", GPU, "/sys/class/devfreq",
        )

        /** Files and folders whose permissions are noted. None of them is opened. */
        val CHECKED = listOf(
            "/sys/class/gpio5_pwm2", "/sys/class/gpio5_pwm2/state", "/sys/class/gpio5_pwm2/duty", "/sys/class/gpio5_pwm2/period",
            "/sys/class/gpio5_pwm2/speed", "/sys/class/backlight/panel0-backlight/brightness", "/sys/class/backlight/panel0-backlight/bl_power",
            "/sys/class/backlight/panel1-backlight/brightness", "/sys/class/backlight/panel1-backlight/bl_power",
            "$CPUFREQ/policy0/scaling_max_freq", "$GPU/max_clock_mhz", "$GPU/max_pwrlevel", "$THERMAL/thermal_zone0/temp",
            "/sys/class/power_supply/battery/current_now", "/sys/class/qcom-battery/force_5v", "/sys/fs/cgroup/cgroup.controllers", "/dev/input",
        )

        val ROOT_FILES = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/product/bin/su", "/debug_ramdisk/su")
    }
}

/** One CPU cluster. */
data class CpuCluster(val policy: Int, val maxKhz: Long?) {
    val dir: String get() = "${SysPaths.CPUFREQ}/policy$policy"
}

fun SysPaths.cpuClusters(): List<CpuCluster> = names(SysPaths.CPUFREQ).orEmpty()
    .mapNotNull { it.removePrefix("policy").toIntOrNull() }.sorted()
    .map { CpuCluster(it, read("${SysPaths.CPUFREQ}/policy$it/cpuinfo_max_freq")?.toLongOrNull()) }
