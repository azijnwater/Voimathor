package fi.voima.thor.power.facade

import fi.voima.thor.power.device.CoreTimes
import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.device.MemInfo
import fi.voima.thor.power.device.ProcMeminfo
import fi.voima.thor.power.device.ProcStat
import fi.voima.thor.power.device.SysFs
import fi.voima.thor.power.device.ThorLayout
import fi.voima.thor.power.engine.Readings
import fi.voima.thor.power.engine.Sensors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

/**
 * Section 17's live telemetry. [watts] is the draw while [charging] is false and the power going in while it is
 * true. [fps] is the game's present rate while an Auto session runs, else null.
 */
data class PowerSample(
    /** MHz now per CPU policy id. */
    val cpuMhz: Map<Int, Int> = emptyMap(),
    val gpuMhz: Int? = null,
    val gpuBusy: Int? = null,
    val cpuC: Int? = null,
    val gpuC: Int? = null,
    val fanPercent: Int? = null,
    val batteryPercent: Int? = null,
    val watts: Double? = null,
    val charging: Boolean = false,
    val fps: Double? = null,
    /** `PowerManager.THERMAL_STATUS_*`. */
    val thermalStatus: Int = 0,
    /** Busy % per online CPU since the previous sample. */
    val coreBusy: Map<Int, Int> = emptyMap(),
    val ram: MemInfo? = null,
    /** `BATTERY_PROPERTY_CHARGE_COUNTER`, µAh. */
    val chargeUah: Long? = null,
    val voltageMv: Int? = null,
) {
    fun readings() = Readings(cpuC, gpuC, thermalStatus)
}

/** The battery as Android reports it: `CURRENT_NOW` in µA (negative while discharging), voltage in mV. */
data class BatteryNow(val percent: Int?, val currentUa: Int?, val voltageMv: Int?, val plugged: Boolean, val chargeUah: Long? = null) {
    /** Watts and whether they are going in. */
    fun power(): Pair<Double?, Boolean> {
        val ua = currentUa ?: return null to false
        val mv = voltageMv?.takeIf { it > 0 } ?: return null to false
        return abs(ua.toLong() * mv) / 1e9 to (plugged && ua > 0)
    }
}

/** The files one sample reads, in one request. Resolved once per start. */
data class SamplePaths(val policies: List<Int>, val gpuDir: String?, val cpuZones: List<String>, val gpuZones: List<String>) {
    val paths: List<String> = buildList {
        policies.forEach { add("${ThorLayout.CPUFREQ}/policy$it/scaling_cur_freq") }
        gpuDir?.let {
            add("$it/gpuclk")
            add("$it/devfreq/cur_freq")
            add("$it/gpu_busy_percentage")
        }
        addAll(cpuZones)
        addAll(gpuZones)
        add(FanNodes.DUTY)
        add(FanNodes.PERIOD)
        add(ProcMeminfo.PATH)
        add(ProcStat.PATH)
    }

    /** The `/proc/stat` text in [texts]. */
    fun stat(texts: List<String>): String? = texts.getOrNull(paths.size - 1)

    /** The file part of a sample from [texts], one per [paths] entry (empty when unreadable). */
    fun parse(texts: List<String>): PowerSample {
        val it = texts.iterator()
        fun next(): String = if (it.hasNext()) it.next().trim() else ""
        val cpu = policies.mapNotNull { id -> next().toIntOrNull()?.let { id to it / 1000 } }.toMap()
        var gpuMhz: Int? = null
        var gpuBusy: Int? = null
        if (gpuDir != null) {
            val clk = next().toLongOrNull()
            val cur = next().toLongOrNull()
            gpuMhz = (clk ?: cur)?.let { (it / 1_000_000).toInt() }
            gpuBusy = LEADING_INT.find(next())?.value?.toIntOrNull()?.coerceIn(0, 100)
        }
        val cpuC = hottest(cpuZones.map { next() })
        val gpuC = hottest(gpuZones.map { next() })
        val duty = next().toIntOrNull()
        val period = next().toIntOrNull()?.takeIf { it > 0 } ?: FanNodes.PERIOD_DEFAULT
        val ram = ProcMeminfo.parse(next())
        return PowerSample(cpu, gpuMhz, gpuBusy, cpuC, gpuC, duty?.let { FanNodes.percent(it, period) }, ram = ram)
    }

    companion object {
        private val LEADING_INT = Regex("\\d+")

        fun resolve(fs: SysFs): SamplePaths {
            val zones = ThorLayout.zones(fs)
            val policies = fs.list(ThorLayout.CPUFREQ)
                .mapNotNull { it.removePrefix("policy").takeIf { id -> id != it }?.toIntOrNull() }
                .sorted()
            return SamplePaths(policies, ThorLayout.gpu(fs)?.dir, zones.cpu, zones.gpu)
        }

        private fun hottest(texts: List<String>): Int? =
            texts.mapNotNull { it.toIntOrNull() }.maxOrNull()?.let { if (abs(it) >= 1000) it / 1000 else it }
    }
}

/**
 * Takes one sample: the files in one read (through the helper when it is up, else [direct]), the battery and thermal
 * status from Android, and the fps from Auto. A sample younger than [freshMs] is reused, so the engine's tick and
 * the sample timer never read twice in a second. Call it from the power loop.
 */
class Sampler(
    private val paths: () -> SamplePaths,
    private val helper: (List<String>) -> List<String>?,
    private val direct: (List<String>) -> List<String>,
    private val battery: () -> BatteryNow?,
    private val thermal: () -> Int,
    private val fps: () -> Double?,
    private val now: () -> Long,
    private val freshMs: Long = FRESH_MS,
) : Sensors {
    private val _sample = MutableStateFlow(PowerSample())
    private val _live = MutableStateFlow(PowerSample())

    /** For the app's pages; its collectors keep the sample timer running. */
    val sample: StateFlow<PowerSample> = _sample.asStateFlow()

    /** The same values for the facade's own state, without counting as a collector. */
    val live: StateFlow<PowerSample> = _live.asStateFlow()

    val collectors: StateFlow<Int> get() = _sample.subscriptionCount

    private var resolved: SamplePaths? = null
    private var at: Long? = null
    private var lastStat: Map<Int, CoreTimes>? = null

    fun take(): PowerSample {
        val t = now()
        at?.let { if (t - it < freshMs) return _sample.value }
        val p = resolved ?: paths().also { resolved = it }
        val texts = helper(p.paths) ?: direct(p.paths)
        val b = battery()
        val (watts, charging) = b?.power() ?: (null to false)
        val stat = p.stat(texts)?.let { ProcStat.parse(it) }?.takeIf { it.isNotEmpty() }
        val busy = lastStat?.let { prev -> stat?.let { ProcStat.busyPercent(prev, it) } }.orEmpty()
        lastStat = stat
        val s = p.parse(texts).copy(
            batteryPercent = b?.percent,
            watts = watts,
            charging = charging,
            fps = fps(),
            thermalStatus = thermal(),
            coreBusy = busy,
            chargeUah = b?.chargeUah,
            voltageMv = b?.voltageMv,
        )
        at = t
        _sample.value = s
        _live.value = s
        return s
    }

    override fun read(): Readings = take().readings()

    companion object {
        const val FRESH_MS = 900L
    }
}
