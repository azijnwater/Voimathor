package fi.voima.thor.power.facade

import fi.voima.thor.power.device.CoreTimes
import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.device.MemInfo
import fi.voima.thor.power.device.ProcMeminfo
import fi.voima.thor.power.device.ProcStat
import fi.voima.thor.power.device.SysFs
import fi.voima.thor.power.device.ThorLayout
import fi.voima.thor.power.engine.PowerLoop
import fi.voima.thor.power.engine.Readings
import fi.voima.thor.power.engine.Sensors
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.abs

/**
 * One reading of the live telemetry. [watts] is the draw while [charging] is false and the power going in while it is
 * true; on direct (bypass) power the draw is the USB input, on a charger too weak for the load both together. [fps] is
 * the game's present rate while an Auto session runs, else null.
 */
data class PowerSample(
    /** MHz now per CPU policy id: `scaling_cur_freq` under the LMh cap (`dcvsh_freq_limit`). */
    val cpuMhz: Map<Int, Int> = emptyMap(),
    val gpuMhz: Int? = null,
    val gpuBusy: Int? = null,
    val cpuC: Int? = null,
    /** AYN's overall CPU thermal zone (`thermal_zone48`, matching the bottom panel); null when absent. */
    val aynCpuC: Int? = null,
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
    /** Battery pack temperature in °C (from Android `EXTRA_TEMPERATURE` or sysfs `battery` zone). */
    val batteryC: Double? = null,
    /** Chassis/board thermistor temperature in °C (e.g. `xo-therm` on AYN Thor). */
    val skinC: Double? = null,
    /** Fan tachometer speed in RPM when hardware reports > 0; null when tach is absent. */
    val fanRpm: Int? = null,
    /** An external display is connected (docked). */
    val docked: Boolean = false,
    /** On a charger. [charging] is false on direct power. */
    val plugged: Boolean = false,
    /** On direct power: the battery isn't used ([BatteryNow.bypass]). */
    val directPower: Boolean = false,
    /** The `battery` thermal zone in °C, next to Android's reading in [batteryC]. */
    val batteryZoneC: Double? = null,
    /** See [Readings.wholeDrawW]. */
    val wholeDrawW: Double? = null,
    /** What the battery gives on a charger too weak for the load, in watts; null in every other case. */
    val batteryPartW: Double? = null,
) {
    /** User-facing CPU temperature: AYN's reading when available, otherwise the hottest core. */
    val shownCpuC: Int? get() = aynCpuC ?: cpuC

    fun readings() = Readings(
        cpuC, gpuC, thermalStatus, batteryC, skinC,
        drawW = batteryPartW ?: watts.takeUnless { charging },
        drawIsPart = batteryPartW != null,
        gpuBusy = gpuBusy,
        busiestCore = coreBusy.values.maxOrNull(),
        docked = docked,
        plugged = plugged,
        batteryZoneC = batteryZoneC,
        wholeDrawW = wholeDrawW,
    )
}

/** The battery as Android reports it: `CURRENT_NOW` in µA (negative while discharging), voltage in mV. */
data class BatteryNow(
    val percent: Int?,
    val currentUa: Int?,
    val voltageMv: Int?,
    val plugged: Boolean,
    val chargeUah: Long? = null,
    val tempC: Double? = null,
) {
    /** Watts and whether they are going in. */
    fun power(): Pair<Double?, Boolean> {
        val ua = currentUa ?: return null to false
        val mv = voltageMv?.takeIf { it > 0 } ?: return null to false
        return abs(ua.toLong() * mv) / 1e9 to (plugged && ua > 0)
    }

    /** All the Thor draws, in watts. Null on a charger: whatever comes from there is missing in the battery's reading. */
    val wholeDrawW: Double? get() = if (plugged || (currentUa ?: 0) >= 0) null else power().first

    /**
     * On direct (bypass) power: plugged in with no current through the battery (full on the charger), so the Thor runs
     * from USB and the battery shows no draw.
     */
    val bypass: Boolean get() = plugged && currentUa != null && abs(currentUa) <= BYPASS_MAX_UA

    /** On a charger too weak for the load: the battery gives the rest, so its reading is only a part of the draw. */
    val weakCharger: Boolean get() = plugged && currentUa != null && currentUa < -BYPASS_MAX_UA

    companion object {
        /** Under this battery current (µA) a plugged-in Thor counts as on direct power. */
        const val BYPASS_MAX_UA = 50_000
    }
}

/** Minimal battery state needed for screen-off thermal checks: charger state and Android's battery temperature. */
data class BatteryThermal(
    val plugged: Boolean,
    val tempC: Double? = null,
)

/** The USB input supply: on direct power its watts are the Thor's draw. */
object UsbInput {
    const val CURRENT = "/sys/class/power_supply/usb/current_now"
    const val VOLTAGE = "/sys/class/power_supply/usb/voltage_now"
    val PATHS = listOf(CURRENT, VOLTAGE)

    /** Watts from `current_now` (µA) and `voltage_now` (µV), one per [PATHS] entry; null when either is unreadable. */
    fun watts(texts: List<String>): Double? {
        val ua = texts.getOrNull(0)?.trim()?.toLongOrNull() ?: return null
        val uv = texts.getOrNull(1)?.trim()?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        return abs(ua) * uv / 1e12
    }
}

/** The files one sample reads in one request. Only incomplete discovery needs another scan. */
data class SamplePaths(
    val policies: List<Int>,
    val gpuDir: String?,
    val cpuZones: List<String>,
    val gpuZones: List<String>,
    val batteryZones: List<String> = emptyList(),
    val skinZones: List<String> = emptyList(),
    val fanPeriod: Int = FanNodes.PERIOD_DEFAULT,
) {
    /** True when CPU policies, CPU thermal zones, and GPU sysfs were all found. */
    internal val isComplete: Boolean get() = policies.isNotEmpty() && cpuZones.isNotEmpty() && gpuDir != null

    /** Index of AYN's panel CPU zone (`thermal_zone48/temp`) inside [cpuZones], or -1 when absent or on Lite/Duo. */
    private val aynCpuIndex: Int =
        if (!fi.voima.thor.core.Thor.isLite() && !fi.voima.thor.core.Thor.isDuo()) cpuZones.indexOfFirst { it.endsWith(AYN_CPU_ZONE_SUFFIX) } else -1

    private val uiPathsCache = arrayOfNulls<List<String>>(16)

    /** Cached UI path list for the requested optional nodes. `/proc/stat` is always last. */
    fun uiPaths(
        hasRpm: Boolean = false,
        hasMeminfo: Boolean = false,
        hasFanPeriod: Boolean = false,
        hasGpuCurFreq: Boolean = false,
    ): List<String> {
        val key = (if (hasRpm) 1 else 0) or
            (if (hasMeminfo) 2 else 0) or
            (if (hasFanPeriod) 4 else 0) or
            (if (hasGpuCurFreq) 8 else 0)
        uiPathsCache[key]?.let { return it }
        return buildList {
            policies.forEach {
                add("${ThorLayout.CPUFREQ}/policy$it/scaling_cur_freq")
                add(ThorLayout.dcvshLimit(it))
            }
            gpuDir?.let {
                add("$it/gpuclk")
                if (hasGpuCurFreq) add("$it/devfreq/cur_freq")
                add("$it/gpu_busy_percentage")
            }
            addAll(cpuZones)
            addAll(gpuZones)
            addAll(batteryZones)
            addAll(skinZones)
            add(FanNodes.DUTY)
            if (hasFanPeriod) add(FanNodes.PERIOD)
            if (hasRpm) add(FanNodes.SPEED)
            if (hasMeminfo) add(ProcMeminfo.PATH)
            add(ProcStat.PATH)
        }.also { uiPathsCache[key] = it }
    }

    val paths: List<String>
        get() = uiPaths(hasRpm = true, hasMeminfo = true, hasFanPeriod = true, hasGpuCurFreq = true)

    /** Minimal set read while no UI page is collecting: skips frequencies, meminfo, constant period, and the 115 ms tach node. */
    val corePaths: List<String> = buildList {
        gpuDir?.let { add("$it/gpu_busy_percentage") }
        addAll(cpuZones)
        addAll(gpuZones)
        addAll(batteryZones)
        addAll(skinZones)
        add(FanNodes.DUTY)
        add(ProcStat.PATH)
    }

    /** Thermal zones only, for screen-off safety checks: skips GPU busy, fan duty, and `/proc/stat`. */
    val thermalPaths: List<String> = buildList {
        addAll(cpuZones)
        addAll(gpuZones)
        addAll(batteryZones)
        addAll(skinZones)
    }

    /** Full UI set without [FanNodes.SPEED] (the Thor tach driver busy-waits ~115 ms per read). */
    val uiPathsNoRpm: List<String>
        get() = uiPaths(hasRpm = false, hasMeminfo = true, hasFanPeriod = true, hasGpuCurFreq = true)

    /** The `/proc/stat` text in [texts] (always the last path in [paths], [corePaths], and [uiPathsNoRpm]). */
    fun stat(texts: List<String>): String? = texts.lastOrNull()

    /** Parses [thermalPaths] into a [PowerSample] containing only thermal zone temperatures. */
    fun parseThermal(texts: List<String>): PowerSample {
        var idx = 0
        fun next(): String = if (idx < texts.size) texts[idx++].trim() else ""
        val cpuC = hottest(cpuZones.size, ::next)
        val gpuC = hottest(gpuZones.size, ::next)
        val battC = hottestDouble(batteryZones.size, ::next)
        val skinC = hottestDouble(skinZones.size, ::next)
        return PowerSample(
            cpuC = cpuC,
            gpuC = gpuC,
            batteryC = battC,
            skinC = skinC,
        )
    }

    /** Parses [corePaths] into a [PowerSample] without intermediate list or regex allocations. */
    fun parseCore(texts: List<String>, fanPeriodOverride: Int = fanPeriod): PowerSample {
        var idx = 0
        fun next(): String = if (idx < texts.size) texts[idx++].trim() else ""
        val gpuBusy = if (gpuDir != null) parseLeadingInt(next())?.coerceIn(0, 100) else null
        val (cpuC, aynCpuC) = hottestWithIndex(cpuZones.size, aynCpuIndex, ::next)
        val gpuC = hottest(gpuZones.size, ::next)
        val battC = hottestDouble(batteryZones.size, ::next)
        val skinC = hottestDouble(skinZones.size, ::next)
        val duty = next().toIntOrNull()
        return PowerSample(
            gpuBusy = gpuBusy,
            cpuC = cpuC,
            aynCpuC = aynCpuC,
            gpuC = gpuC,
            fanPercent = duty?.let { FanNodes.percent(it, fanPeriodOverride) },
            batteryC = battC,
            skinC = skinC,
        )
    }

    internal data class ParsedUi(
        val sample: PowerSample,
        val gpuClkOk: Boolean,
        val readFanPeriod: Int?,
    )

    /** The file part of a sample from [texts], one per [uiPaths] entry matching the flags (empty when unreadable). */
    fun parse(
        texts: List<String>,
        hasRpm: Boolean = true,
        hasMeminfo: Boolean = true,
        hasFanPeriod: Boolean = true,
        hasGpuCurFreq: Boolean = true,
        fanPeriodOverride: Int = fanPeriod,
    ): PowerSample = parseUi(
        texts = texts,
        hasRpm = hasRpm,
        hasMeminfo = hasMeminfo,
        hasFanPeriod = hasFanPeriod,
        hasGpuCurFreq = hasGpuCurFreq,
        fanPeriodOverride = fanPeriodOverride,
    ).sample

    internal fun parseUi(
        texts: List<String>,
        hasRpm: Boolean = true,
        hasMeminfo: Boolean = true,
        hasFanPeriod: Boolean = true,
        hasGpuCurFreq: Boolean = true,
        fanPeriodOverride: Int = fanPeriod,
    ): ParsedUi {
        var idx = 0
        fun next(): String = if (idx < texts.size) texts[idx++].trim() else ""
        val cpu = if (policies.isEmpty()) emptyMap() else HashMap<Int, Int>(policies.size).also { m ->
            for (id in policies) clockKhz(next(), next())?.let { m[id] = it / 1000 }
        }
        var gpuMhz: Int? = null
        var gpuBusy: Int? = null
        var gpuClkOk = false
        if (gpuDir != null) {
            val clk = next().toLongOrNull()
            gpuClkOk = clk != null
            val cur = if (hasGpuCurFreq) next().toLongOrNull() else null
            gpuMhz = (clk ?: cur)?.let { (it / 1_000_000).toInt() }
            gpuBusy = parseLeadingInt(next())?.coerceIn(0, 100)
        }
        val (cpuC, aynCpuC) = hottestWithIndex(cpuZones.size, aynCpuIndex, ::next)
        val gpuC = hottest(gpuZones.size, ::next)
        val battC = hottestDouble(batteryZones.size, ::next)
        val skinC = hottestDouble(skinZones.size, ::next)
        val duty = next().toIntOrNull()
        val readPeriod = if (hasFanPeriod) next().toIntOrNull()?.takeIf { it > 0 } else null
        val period = readPeriod ?: fanPeriodOverride
        val rpm = if (hasRpm) next().toIntOrNull()?.takeIf { it > 0 } else null
        val ram = if (hasMeminfo) ProcMeminfo.parse(next()) else null
        val sample = PowerSample(
            cpuMhz = cpu,
            gpuMhz = gpuMhz,
            gpuBusy = gpuBusy,
            cpuC = cpuC,
            aynCpuC = aynCpuC,
            gpuC = gpuC,
            fanPercent = duty?.let { FanNodes.percent(it, period) },
            ram = ram,
            batteryC = battC,
            skinC = skinC,
            fanRpm = rpm,
        )
        return ParsedUi(sample, gpuClkOk, readPeriod)
    }

    companion object {
        private const val AYN_CPU_ZONE_SUFFIX = "/thermal_zone48/temp"

        fun resolve(fs: SysFs): SamplePaths {
            val zones = ThorLayout.zones(fs)
            val policies = fs.list(ThorLayout.CPUFREQ)
                .mapNotNull { it.removePrefix("policy").takeIf { id -> id != it }?.toIntOrNull() }
                .sorted()
            return SamplePaths(policies, ThorLayout.gpu(fs)?.dir, zones.cpu, zones.gpu, zones.battery, zones.skin, FanNodes.period(fs))
        }

        /** The clock the core runs at: the requested [cur] under LMh's [limit] cap, or [cur] alone without a cap. */
        internal fun clockKhz(cur: String, limit: String): Int? {
            val c = cur.toIntOrNull() ?: return null
            val l = limit.toIntOrNull()?.takeIf { it > 0 } ?: return c
            return minOf(c, l)
        }

        internal fun parseLeadingInt(s: String): Int? {
            var i = 0
            val len = s.length
            while (i < len && s[i] !in '0'..'9') i++
            if (i == len) return null
            if (i > 0 && s[i - 1] == '-') return null
            var v = 0
            while (i < len && s[i] in '0'..'9') {
                val d = s[i++] - '0'
                if (v > (Int.MAX_VALUE - d) / 10) return Int.MAX_VALUE
                v = v * 10 + d
            }
            return v
        }

        private inline fun hottest(count: Int, next: () -> String): Int? = hottestDouble(count, next)?.toInt()

        private inline fun hottestWithIndex(count: Int, pickIndex: Int, next: () -> String): Pair<Int?, Int?> {
            var max = Double.NEGATIVE_INFINITY
            var found = false
            var picked: Int? = null
            for (i in 0 until count) {
                val c = next().toIntOrNull()?.let(fi.voima.thor.power.device.ThermalZones::parseTempC) ?: continue
                if (i == pickIndex) picked = c.toInt()
                if (!found || c > max) {
                    max = c
                    found = true
                }
            }
            return (if (found) max.toInt() else null) to picked
        }

        private inline fun hottestDouble(count: Int, next: () -> String): Double? {
            var max = Double.NEGATIVE_INFINITY
            var found = false
            repeat(count) {
                val c = next().toIntOrNull()?.let(fi.voima.thor.power.device.ThermalZones::parseTempC) ?: return@repeat
                if (!found || c > max) {
                    max = c
                    found = true
                }
            }
            return if (found) max else null
        }
    }
}

/** Core background telemetry returned directly by the native C++ daemon without string parsing. */
data class NativeCoreReading(
    val sample: PowerSample,
    val stat: Map<Int, CoreTimes>?,
)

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
    private val docked: () -> Boolean = { false },
    private val nativeCore: ((SamplePaths) -> NativeCoreReading?)? = null,
    private val needRam: () -> Boolean = { false },
    private val needChargeUah: () -> Boolean = { false },
    private val chargeUah: (() -> Long?)? = null,
    private val batteryThermal: (() -> BatteryThermal?)? = null,
    private val nativeThermal: ((SamplePaths) -> PowerSample?)? = null,
) : Sensors {
    private val _sample = MutableStateFlow(PowerSample())
    private val _sampleWithRpm = MutableStateFlow(PowerSample())
    private val _live = MutableStateFlow(PowerSample())

    /** For UI pages and overlays that do not display fan RPM; its collectors keep the sample timer running. */
    val sample: StateFlow<PowerSample> = _sample.asStateFlow()

    /** For UI pages that display fan RPM (currently FanPage); its collectors also demand tachometer reads. */
    val sampleWithRpm: StateFlow<PowerSample> = _sampleWithRpm.asStateFlow()

    /** The same values for the facade's own state, without counting as a collector. */
    val live: StateFlow<PowerSample> = _live.asStateFlow()

    val hasCollectors: Boolean
        get() = _sample.subscriptionCount.value > 0 || _sampleWithRpm.subscriptionCount.value > 0

    val hasRpmCollectors: Boolean
        get() = _sampleWithRpm.subscriptionCount.value > 0

    /**
     * A page can stay subscribed while the display sleeps, and [fi.voima.thor.power.engine.PowerEngine] already takes
     * a sample every second while [engineTicking] is true.
     */
    internal fun needsTimer(
        screenOn: StateFlow<Boolean>,
        engineTicking: StateFlow<Boolean> = MutableStateFlow(false),
    ): Flow<Boolean> =
        combine(_sample.subscriptionCount, _sampleWithRpm.subscriptionCount, screenOn, engineTicking) { ui, rpm, on, ticking ->
            on && !ticking && (ui > 0 || rpm > 0)
        }.distinctUntilChanged()

    private var resolved: SamplePaths? = null
    private var resolveAttempts = 0
    private var lastResolveAt = Long.MIN_VALUE
    private var at: Long? = null
    private var lastWasUi = false
    private var lastHadRam = false
    private var lastHadChargeUah = false
    private var resolvedFanPeriod: Int? = null
    private var gpuClkConfirmed = false
    private var lastStat: Map<Int, CoreTimes>? = null
    private var lastRpm: Int? = null
    private var lastRpmAt: Long = Long.MIN_VALUE

    private fun resolvePaths(t: Long): SamplePaths {
        val current = resolved
        if (current != null && (current.isComplete || resolveAttempts >= MAX_RESOLVE_ATTEMPTS || t - lastResolveAt < RESOLVE_RETRY_MS)) {
            return current
        }
        val next = paths()
        resolveAttempts++
        lastResolveAt = t
        // A retry can find the GPU while missing a previously readable thermal directory. Keep paths, never readings.
        val found = if (current == null) {
            resolvedFanPeriod?.let { if (it != next.fanPeriod) next.copy(fanPeriod = it) else next } ?: next
        } else {
            next.copy(
                policies = next.policies.ifEmpty { current.policies },
                gpuDir = next.gpuDir ?: current.gpuDir,
                cpuZones = next.cpuZones.ifEmpty { current.cpuZones },
                gpuZones = next.gpuZones.ifEmpty { current.gpuZones },
                batteryZones = next.batteryZones.ifEmpty { current.batteryZones },
                skinZones = next.skinZones.ifEmpty { current.skinZones },
                fanPeriod = resolvedFanPeriod ?: next.fanPeriod,
            )
        }
        resolved = found
        return found
    }

    fun take(): PowerSample {
        val t = now()
        val needUi = hasCollectors
        val needRpm = hasRpmCollectors
        val readRam = needUi && needRam()
        val readCharge = needUi && needChargeUah()
        at?.let {
            if (t - it < freshMs &&
                (!needUi || lastWasUi) &&
                (!readRam || lastHadRam) &&
                (!readCharge || lastHadChargeUah)
            ) {
                return _sample.value
            }
        }
        val p = resolvePaths(t)
        // Reading /sys/class/gpio5_pwm2/speed busy-waits ~115 ms in kernel space on the Thor; never read it in the
        // background or for non-RPM UI (Home, Performance, Device, in-game overlay), and while FanPage is visible
        // sample it at most every RPM_POLL_MS when the fan is spinning.
        val readRpm = needRpm && (_live.value.fanPercent ?: 1) > 0 && (lastRpmAt == Long.MIN_VALUE || t - lastRpmAt >= RPM_POLL_MS)
        val native = if (!needUi && nativeCore != null) nativeCore(p) else null
        val parsed: PowerSample
        val stat: Map<Int, CoreTimes>?
        if (native != null) {
            parsed = native.sample
            stat = native.stat?.takeIf { it.isNotEmpty() }
        } else {
            val readFanPeriod = needUi && resolvedFanPeriod == null
            val readGpuCurFreq = needUi && p.gpuDir != null && !gpuClkConfirmed
            val reqPaths = if (!needUi) {
                p.corePaths
            } else {
                p.uiPaths(
                    hasRpm = readRpm,
                    hasMeminfo = readRam,
                    hasFanPeriod = readFanPeriod,
                    hasGpuCurFreq = readGpuCurFreq,
                )
            }
            val texts = helper(reqPaths) ?: direct(reqPaths)
            stat = p.stat(texts)?.let { ProcStat.parse(it) }?.takeIf { it.isNotEmpty() }
            if (needUi) {
                val ui = p.parseUi(
                    texts = texts,
                    hasRpm = readRpm,
                    hasMeminfo = readRam,
                    hasFanPeriod = readFanPeriod,
                    hasGpuCurFreq = readGpuCurFreq,
                    fanPeriodOverride = resolvedFanPeriod ?: p.fanPeriod,
                )
                // FanNodes.PERIOD is root-only and constant once read; cache the first valid privileged reading.
                if (ui.readFanPeriod != null) {
                    resolvedFanPeriod = ui.readFanPeriod
                    if (p.fanPeriod != ui.readFanPeriod) resolved = p.copy(fanPeriod = ui.readFanPeriod)
                }
                if (p.gpuDir != null) gpuClkConfirmed = ui.gpuClkOk
                parsed = ui.sample
            } else {
                parsed = p.parseCore(texts, fanPeriodOverride = resolvedFanPeriod ?: p.fanPeriod)
            }
        }
        val b = battery()
        val charge = if (readCharge) (chargeUah?.invoke() ?: b?.chargeUah) else null
        // On direct power the battery shows ~0 W whatever the load, so the draw is the USB input instead.
        val usbW = if (b?.bypass == true) usbInput() else null
        val batteryPartW = b?.takeIf { it.weakCharger }?.power()?.first
        val (watts, charging) = when {
            batteryPartW != null -> usbInput()?.plus(batteryPartW) to false
            else -> usbW?.let { it to false } ?: b?.power() ?: (null to false)
        }
        val busy = lastStat?.let { prev -> stat?.let { ProcStat.busyPercent(prev, it) } }.orEmpty()
        lastStat = stat
        val fanRpm = when {
            parsed.fanPercent == 0 -> null.also { lastRpm = null }
            readRpm -> parsed.fanRpm.also { lastRpm = it; lastRpmAt = t }
            needRpm -> lastRpm
            else -> null
        }
        val s = parsed.copy(
            batteryPercent = b?.percent,
            watts = watts,
            charging = charging,
            fps = fps(),
            thermalStatus = thermal(),
            coreBusy = busy,
            chargeUah = charge,
            voltageMv = b?.voltageMv,
            batteryC = b?.tempC ?: parsed.batteryC,
            fanRpm = fanRpm,
            docked = docked(),
            plugged = b?.plugged == true,
            directPower = b?.bypass == true,
            batteryZoneC = parsed.batteryC,
            wholeDrawW = usbW?.takeIf { it > 0 } ?: b?.wholeDrawW,
            batteryPartW = batteryPartW,
        )
        at = t
        lastWasUi = needUi
        lastHadRam = readRam
        lastHadChargeUah = readCharge
        _sample.value = s
        _sampleWithRpm.value = s
        _live.value = s
        return s
    }

    /**
     * Thermal-only read for screen-off safety checks. Reads all thermal zones, thermal status, and cached charger/battery
     * temperature without `/proc/stat`, GPU load, fan duty, battery current IPC, or USB input reads. Does not overwrite the
     * screen-on sample cache ([sample], [sampleWithRpm], [live]) and clears [lastStat] so the first wake tick computes a
     * fresh CPU delta.
     */
    fun takeThermal(): Readings {
        val t = now()
        val p = resolvePaths(t)
        val parsed = if (p.thermalPaths.isEmpty()) {
            PowerSample()
        } else {
            nativeThermal?.invoke(p)
                ?: p.parseThermal(helper(p.thermalPaths) ?: direct(p.thermalPaths))
        }
        val b = if (batteryThermal != null) {
            batteryThermal.invoke()
        } else {
            battery()?.let { BatteryThermal(plugged = it.plugged, tempC = it.tempC) }
        }
        lastStat = null
        return Readings(
            cpuC = parsed.cpuC,
            gpuC = parsed.gpuC,
            thermalStatus = thermal(),
            batteryC = b?.tempC ?: parsed.batteryC,
            skinC = parsed.skinC,
            plugged = b?.plugged == true,
            batteryZoneC = parsed.batteryC,
        )
    }

    private fun usbInput(): Double? = UsbInput.watts(helper(UsbInput.PATHS) ?: direct(UsbInput.PATHS))

    override fun read(): Readings = take().readings()

    override fun readThermal(): Readings = takeThermal()

    companion object {
        const val FRESH_MS = 900L
        const val RPM_POLL_MS = 5_000L
        const val RESOLVE_RETRY_MS = 10_000L
        const val MAX_RESOLVE_ATTEMPTS = 3
    }
}

/**
 * Runs a 1 Hz sample timer on [loop] only while a UI collector needs readings and [fi.voima.thor.power.engine.PowerEngine]
 * is not already ticking on the same loop.
 */
internal class SampleTimer(
    private val loop: PowerLoop,
    private val sampler: Sampler,
    private val engineTicking: () -> Boolean,
    private val periodMs: Long = PERIOD_MS,
) {
    private var cancel: (() -> Unit)? = null

    fun setRunning(on: Boolean) {
        cancel?.invoke()
        cancel = null
        if (on && !engineTicking()) tick()
    }

    private fun tick() {
        cancel = null
        if (engineTicking()) return
        sampler.take()
        cancel = loop.schedule(periodMs) { tick() }
    }

    companion object {
        const val PERIOD_MS = 1_000L
    }
}
