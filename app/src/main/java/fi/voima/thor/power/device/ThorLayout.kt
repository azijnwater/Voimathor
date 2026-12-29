package fi.voima.thor.power.device

import fi.voima.thor.core.HardwareGate
import java.io.File
import kotlin.math.abs

/** Read access to sysfs and procfs. Tests use a fake tree. */
interface SysFs {
    /** The file's text, trimmed; null when it can't be read. */
    fun read(path: String): String?

    /** Reads several files at once; missing or unreadable paths are omitted. */
    fun readAll(paths: List<String>): Map<String, String> = buildMap(paths.size) {
        for (path in paths) {
            if (path !in this) read(path)?.let { put(path, it) }
        }
    }

    /** Names of the entries in [dir]; empty when it can't be listed. */
    fun list(dir: String): List<String>
}

object RealSysFs : SysFs {
    override fun read(path: String): String? =
        if (HardwareGate.mayRead(path)) runCatching { File(path).readText().trim() }.getOrNull() else null
    override fun list(dir: String): List<String> = File(dir).list()?.toList().orEmpty()
}

/**
 * A CPU frequency policy and its table (kHz, ascending), boost steps included. [boostKhz] are the entries the kernel
 * lists only in `scaling_boost_frequencies`; [top] is the true top (a boost step when there is one).
 */
data class CpuPolicy(
    val id: Int,
    val cpus: List<Int>,
    val freqsKhz: List<Int>,
    val governors: List<String>,
    val boostKhz: Set<Int> = emptySet(),
) {
    val dir: String get() = "${ThorLayout.CPUFREQ}/policy$id"
    val top: Int get() = freqsKhz.last()
    val bottom: Int get() = freqsKhz.first()

    /** The highest step below boost: what Balanced and Battery saver take their fractions of. */
    val nominalTop: Int get() = freqsKhz.lastOrNull { it !in boostKhz } ?: top

    /** The table entry closest to [khz]; the lower one on a tie. */
    fun nearest(khz: Double): Int = freqsKhz.minBy { abs(it - khz) }
    fun nearest(khz: Int): Int = nearest(khz.toDouble())
}

/** The GPU's power levels: level 0 is the fastest, the last level the slowest. */
data class GpuTable(val dir: String, val freqsHz: List<Long>) {
    val slowest: Int get() = freqsHz.lastIndex

    /**
     * The slowest level the GPU may drop to by itself. The kernel's governor sees a bursty 60 fps game as 75 % busy at
     * 125 MHz and stays there, although frames come late; at 220 MHz they don't, for the same power.
     */
    val floor: Int get() = freqsHz.indexOfLast { it >= FLOOR_HZ }.takeIf { it >= 0 } ?: slowest
    fun khz(level: Int): Int = (freqsHz[level] / 1000).toInt()

    /** The level whose clock is closest to [khz]; the faster one on a tie. */
    fun level(khz: Double): Int = freqsHz.indices.minBy { abs(freqsHz[it] / 1000.0 - khz) }
    fun level(khz: Int): Int = level(khz.toDouble())

    private companion object {
        const val FLOOR_HZ = 200_000_000L
    }
}

/** Temperature files of the CPU, GPU, battery and skin/board thermal zones. */
data class ThermalZones(
    val cpu: List<String>,
    val gpu: List<String>,
    val battery: List<String> = emptyList(),
    val skin: List<String> = emptyList(),
) {
    fun cpuC(fs: SysFs): Int? = hottest(fs, cpu)
    fun gpuC(fs: SysFs): Int? = hottest(fs, gpu)
    fun batteryC(fs: SysFs): Double? = hottestDouble(fs, battery)
    fun skinC(fs: SysFs): Double? = hottestDouble(fs, skin)

    private fun hottest(fs: SysFs, paths: List<String>): Int? = hottestDouble(fs, paths)?.toInt()

    private fun hottestDouble(fs: SysFs, paths: List<String>): Double? {
        var max: Double? = null
        for (path in paths) {
            val temp = fs.read(path)?.toIntOrNull()?.let(::parseTempC) ?: continue
            if (max == null || temp > max) max = temp
        }
        return max
    }

    companion object {
        internal fun parseTempC(raw: Int): Double? {
            val c = when {
                abs(raw) >= 1000 -> raw / 1000.0
                abs(raw) >= 150 -> raw / 10.0
                else -> raw.toDouble()
            }
            return c.takeIf { it in -20.0..150.0 }
        }
    }
}

/** The Thor's CPU, GPU, thermal and fan layout, read from the device rather than hard-coded. */
object ThorLayout {
    const val CPU = "/sys/devices/system/cpu"
    const val CPUFREQ = "$CPU/cpufreq"
    const val CPU_POSSIBLE = "$CPU/possible"
    const val CPU_ONLINE = "$CPU/online"
    const val BIG_CPU = 7
    const val THERMAL = "/sys/class/thermal"
    const val GPU = "/sys/class/kgsl/kgsl-3d0"
    const val GPU_FALLBACK = "/sys/devices/platform/soc@0/3d00000.gpu/kgsl/kgsl-3d0"

    fun online(cpu: Int) = "$CPU/cpu$cpu/online"

    /** Qualcomm LMh's clock cap for the policy led by [cpu], in kHz; the real clock is under it when it bites. */
    fun dcvshLimit(cpu: Int) = "$CPU/cpu$cpu/dcvsh_freq_limit"

    /**
     * Policies sorted by id. A policy whose table can't be read (its CPUs are offline) is left out.
     * Qualcomm's cpufreq-hw keeps the top step (cpu7's 3187 MHz) out of `scaling_available_frequencies` and lists it
     * in `scaling_boost_frequencies`, so the table is both. `cpuinfo_max_freq` is the kernel's ceiling: it is in the
     * table, and nothing above it is (boost steps listed while boost is off would never read back).
     */
    fun policies(fs: SysFs): List<CpuPolicy> = fs.list(CPUFREQ)
        .mapNotNull { it.removePrefix("policy").takeIf { id -> id != it }?.toIntOrNull() }
        .sorted()
        .mapNotNull { id ->
            val dir = "$CPUFREQ/policy$id"
            val min = fs.read("$dir/cpuinfo_min_freq")?.toIntOrNull()
            val max = fs.read("$dir/cpuinfo_max_freq")?.toIntOrNull()
            val boost = ints(fs.read("$dir/scaling_boost_frequencies")).filter { max == null || it <= max }.toSet()
            val table = (ints(fs.read("$dir/scaling_available_frequencies")) + boost).ifEmpty { listOfNotNull(min) }
                .plus(listOfNotNull(max)).filter { max == null || it <= max }.distinct().sorted()
            if (table.isEmpty()) return@mapNotNull null
            CpuPolicy(
                id = id,
                cpus = CpuList.parse(fs.read("$dir/related_cpus")).ifEmpty { listOf(id) },
                freqsKhz = table,
                governors = fs.read("$dir/scaling_available_governors")?.split(WS)?.filter { it.isNotEmpty() }.orEmpty(),
                boostKhz = boost,
            )
        }

    /** True when the big core must be brought online before [policies] can read its table. */
    fun bigCoreOffline(fs: SysFs): Boolean {
        val online = CpuList.parse(fs.read(CPU_ONLINE))
        return online.isNotEmpty() && BIG_CPU !in online && BIG_CPU in CpuList.parse(fs.read(CPU_POSSIBLE))
    }

    fun possible(fs: SysFs): List<Int> = CpuList.parse(fs.read(CPU_POSSIBLE))

    /** The GPU table, from the primary kgsl node or its fallback; null when neither has frequencies. */
    fun gpu(fs: SysFs): GpuTable? {
        for (dir in listOf(GPU, GPU_FALLBACK)) {
            val hz = longs(fs.read("$dir/gpu_available_frequencies")).ifEmpty {
                longs(fs.read("$dir/devfreq/available_frequencies"))
            }
            if (hz.isNotEmpty()) return GpuTable(dir, hz.distinct().sortedDescending())
        }
        return null
    }

    private val SKIN_ZONES = setOf("xo-therm", "quiet-therm", "skin-msm-therm")

    /**
     * CPU zones are types starting `cpu-` or `cpuss-`, GPU zones types starting `gpuss-`,
     * battery zone is `battery`, and skin/board thermistor is `xo-therm` (or `quiet-therm`/`skin-msm-therm`).
     */
    fun zones(fs: SysFs): ThermalZones {
        val typed = fs.list(THERMAL).filter { it.startsWith("thermal_zone") }.sortedBy { it.removePrefix("thermal_zone").toIntOrNull() ?: Int.MAX_VALUE }
            .mapNotNull { z -> fs.read("$THERMAL/$z/type")?.let { "$THERMAL/$z/temp" to it } }
        return ThermalZones(
            cpu = typed.filter { (_, t) -> t.startsWith("cpu-") || t.startsWith("cpuss-") }.map { it.first },
            gpu = typed.filter { (_, t) -> t.startsWith("gpuss-") }.map { it.first },
            battery = typed.filter { (_, t) -> t == "battery" }.map { it.first },
            skin = typed.filter { (_, t) -> t in SKIN_ZONES }.map { it.first },
        )
    }

    /** The zone of [type], else the first CPU zone, without `/temp`. */
    fun cpuZone(fs: SysFs, type: String?): String? {
        val named = type?.let { wanted -> fs.list(THERMAL).firstOrNull { it.startsWith("thermal_zone") && fs.read("$THERMAL/$it/type")?.trim() == wanted } }
        return named?.let { "$THERMAL/$it" } ?: zones(fs).cpu.firstOrNull()?.removeSuffix("/temp")
    }

    private val WS = Regex("\\s+")
    private fun ints(text: String?) = text?.split(WS)?.mapNotNull { it.toIntOrNull() }.orEmpty()
    private fun longs(text: String?) = text?.split(WS)?.mapNotNull { it.toLongOrNull() }.orEmpty()
}

/** The fan's PWM nodes. Root-only. */
object FanNodes {
    const val DIR = "/sys/class/gpio5_pwm2"
    const val DUTY = "$DIR/duty"
    const val PERIOD = "$DIR/period"
    const val SPEED = "$DIR/speed"
    const val STATE = "$DIR/state"
    const val PERIOD_DEFAULT = 50_000

    fun period(fs: SysFs): Int = fs.read(PERIOD)?.toIntOrNull()?.takeIf { it > 0 } ?: PERIOD_DEFAULT
    fun duty(percent: Int, period: Int): Int {
        if (period <= 0) return 0
        return ((period.toLong() * percent.coerceIn(0, 100)) / 100L).toInt()
    }
    fun percent(duty: Int, period: Int): Int {
        if (period <= 0) return 0
        return ((duty.toLong() * 100L) / period.toLong()).toInt().coerceIn(0, 100)
    }
}

/** The kernel's CPU list format: `0-7`, `0-5,7`; also the space-separated form of `related_cpus`. */
object CpuList {
    private const val MAX_CPU_ID = 1023

    fun parse(text: String?): List<Int> {
        if (text.isNullOrBlank()) return emptyList()
        val out = mutableListOf<Int>()
        for (raw in text.split(',', ' ', '\n', '\t')) {
            val part = raw.trim()
            if (part.isEmpty()) continue
            val dash = part.indexOf('-')
            if (dash < 0) {
                val cpu = part.toIntOrNull() ?: continue
                if (cpu in 0..MAX_CPU_ID) out.add(cpu)
            } else if (part.indexOf('-', dash + 1) < 0) {
                val from = part.substring(0, dash).toIntOrNull() ?: continue
                val to = part.substring(dash + 1).toIntOrNull() ?: continue
                if (from in 0..to && to <= MAX_CPU_ID) {
                    for (cpu in from..to) out.add(cpu)
                }
            }
        }
        return out.distinct().sorted()
    }
}
