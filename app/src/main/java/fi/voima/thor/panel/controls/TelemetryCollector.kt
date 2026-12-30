package fi.voima.thor.panel.controls

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import fi.voima.thor.core.Thor
import fi.voima.thor.power.device.FanNodes
import fi.voima.thor.power.device.MemInfo
import fi.voima.thor.power.device.ProcMeminfo
import fi.voima.thor.power.device.RealSysFs
import fi.voima.thor.power.device.ThorLayout
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * Snapshot of live Thor hardware telemetry for the Settings-page FPS card and ring gauges.
 */
data class TelemetrySnapshot(
    val fps: Int = 0,
    /** Mean frame interval for each FPS sample, oldest first. */
    val frameTimesMs: List<Float> = emptyList(),
    val cpuTempC: Float = 0f,
    val fanPercent: Int = 0,
    val cpuCurFreqMhz: Float = 0f,
    val cpuMaxFreqMhz: Float = TelemetryParsers.FALLBACK_CPU_MAX_MHZ,
    val gpuCurFreqMhz: Float = 0f,
    val gpuMaxFreqMhz: Float = TelemetryParsers.FALLBACK_GPU_MAX_MHZ,
    val powerWatts: Float = 0f,
    val ramUsedGb: Float = 0f,
    val ramTotalGb: Float = 0f,
)

/**
 * Memory snapshot from Android's `ActivityManager.MemoryInfo` (in bytes).
 */
data class SystemMemoryBytes(
    val totalBytes: Long,
    val availableBytes: Long,
)

/**
 * Platform I/O abstraction for [TelemetryCollector] so all polling and fallback logic can be
 * thoroughly unit-tested on the JVM.
 */
interface TelemetryDataSource {
    fun readFile(path: String): String?
    fun readFiles(paths: List<String>): List<String?> = paths.map { readFile(it) }
    /** The thermal zone directory of the CPU temperature; its `type` is checked before it is shown. */
    val cpuThermalZone: String get() = TelemetryParsers.THERMAL_ZONE_48
    /** Whether [FanNodes] is the fan on this model. */
    val hasFanNodes: Boolean get() = true
    fun readFanSpeedPercentage(): Float
    fun readPerGameFps(): Float?
    fun readSurfaceFlingerFlips(): Long?
    fun readSystemMemory(): SystemMemoryBytes?
    fun elapsedRealtimeMs(): Long
}

class AndroidTelemetryDataSource(
    private val context: Context,
    private val backend: PrivilegedControlBackend,
    private val fanClient: FanControlClient = FanControlBinder(),
) : TelemetryDataSource {
    private val activityManager = context.applicationContext.getSystemService(ActivityManager::class.java)

    /** Zone 48 is a QCS8550 fact; Lite and Duo number their zones differently, so there the CPU's zone is looked up without falling back to zone 48. */
    override val cpuThermalZone: String by lazy {
        val profile = Thor.profile
        profile.cpuZone ?: ThorLayout.cpuZone(RealSysFs, profile.cpuZoneType)
            ?: if (Thor.isLite() || Thor.isDuo()) "" else TelemetryParsers.THERMAL_ZONE_48
    }

    /** Measured on the QCS8550 models only. */
    override val hasFanNodes: Boolean get() = Thor.profile.hasFanReading

    override fun readFile(path: String): String? = backend.readSysfsOrProc(path)

    override fun readFiles(paths: List<String>): List<String?> = backend.readSysfsOrProcBatch(paths)

    override fun readFanSpeedPercentage(): Float = fanClient.getSpeedPercentage()

    override fun readPerGameFps(): Float? = backend.getPerGameFps()

    override fun readSurfaceFlingerFlips(): Long? = backend.getSurfaceFlingerFlips()

    override fun readSystemMemory(): SystemMemoryBytes? {
        val am = activityManager ?: return null
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        if (info.totalMem <= 0L) return null
        return SystemMemoryBytes(totalBytes = info.totalMem, availableBytes = info.availMem)
    }

    override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()
}

/**
 * Pure parsing and normalization functions for Thor hardware telemetry.
 */
object TelemetryParsers {
    const val THERMAL_ZONE_48 = "/sys/devices/virtual/thermal/thermal_zone48"
    const val THERMAL_ZONE_48_TYPE = "$THERMAL_ZONE_48/type"
    const val THERMAL_ZONE_48_TEMP = "$THERMAL_ZONE_48/temp"
    const val CPU7_INFO_CUR_FREQ = "/sys/devices/system/cpu/cpu7/cpufreq/cpuinfo_cur_freq"
    const val CPU7_INFO_MAX_FREQ = "/sys/devices/system/cpu/cpu7/cpufreq/cpuinfo_max_freq"
    const val CPU7_SCALING_CUR_FREQ = "/sys/devices/system/cpu/cpu7/cpufreq/scaling_cur_freq"
    const val CPU7_SCALING_MAX_FREQ = "/sys/devices/system/cpu/cpu7/cpufreq/scaling_max_freq"
    const val CPU7_DCVSH_FREQ_LIMIT = "/sys/devices/system/cpu/cpu7/dcvsh_freq_limit"
    const val CPU7_ONLINE = "/sys/devices/system/cpu/cpu7/online"
    const val CPU3_INFO_CUR_FREQ = "/sys/devices/system/cpu/cpu3/cpufreq/cpuinfo_cur_freq"
    const val CPU3_SCALING_CUR_FREQ = "/sys/devices/system/cpu/cpu3/cpufreq/scaling_cur_freq"
    const val CPU3_DCVSH_FREQ_LIMIT = "/sys/devices/system/cpu/cpu3/dcvsh_freq_limit"
    const val GPU_CUR_FREQ = "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq"
    const val GPU_MAX_FREQ = "/sys/class/kgsl/kgsl-3d0/devfreq/max_freq"
    const val BATTERY_CURRENT_NOW = "/sys/class/power_supply/battery/current_now"
    const val BATTERY_VOLTAGE_NOW = "/sys/class/power_supply/battery/voltage_now"
    const val PROC_MEMINFO = "/proc/meminfo"

    const val FALLBACK_CPU_MAX_MHZ = 3200f
    const val FALLBACK_GPU_MAX_MHZ = 680f

    const val POWER_MIN_WATTS = -20f
    const val POWER_MAX_WATTS = 25f

    /** Thor top AMOLED DDIC TE oscillator ratio (~118.412 Hz at nominal 120 Hz). */
    const val TE_OSCILLATOR_RATIO = 118.412f / 120f

    /** Verifies `thermal_zone48/type` belongs to CPU thermal sensor (`contains("cpu")`). */
    fun isCpuThermalType(typeText: String?): Boolean {
        return typeText?.trim()?.contains("cpu", ignoreCase = true) == true
    }

    /**
     * Parses CPU temperature in °C. Raw millidegrees (`> 1000`) are divided by `1000`,
     * rounded to 1 decimal place.
     */
    fun parseCpuTempC(raw: String?): Float? {
        val value = raw?.trim()?.toFloatOrNull() ?: return null
        val celsius = if (value > 1000f) value / 1000f else value
        return round1(celsius)
    }

    /** Converts vendor `IFanControlProvider` ratio (`0.0f..1.0f`) to integer `0..100`. */
    fun parseFanPercent(ratio: Float): Int {
        if (!ratio.isFinite()) return 0
        return (ratio * 100f).roundToInt().coerceIn(0, 100)
    }

    /** The fan's speed in percent from its [FanNodes] duty and period, or null when the duty can't be read. */
    fun fanPercentFromNodes(dutyRaw: String?, periodRaw: String?): Int? {
        val duty = dutyRaw?.trim()?.toIntOrNull()?.takeIf { it >= 0 } ?: return null
        val period = periodRaw?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: FanNodes.PERIOD_DEFAULT
        return parseFanPercent(duty.toFloat() / period)
    }

    /** Parses a CPU frequency read in kHz into MHz. */
    fun parseCpuFreqKhz(rawKhz: String?): Float? {
        val khz = rawKhz?.trim()?.toLongOrNull() ?: return null
        if (khz < 0L) return null
        return khz / 1_000f
    }

    /** The clock the core runs at: [curMhz] under Qualcomm LMh's cap ([limitKhzRaw], kHz), or [curMhz] without one. */
    fun limitedCpuMhz(curMhz: Float?, limitKhzRaw: String?): Float? {
        val cur = curMhz ?: return null
        val limit = parseCpuFreqKhz(limitKhzRaw)?.takeIf { it > 0f } ?: return cur
        return min(cur, limit)
    }

    /** Parses a GPU frequency read in Hz into MHz. */
    fun parseGpuFreqHz(rawHz: String?): Float? {
        val hz = rawHz?.trim()?.toLongOrNull() ?: return null
        if (hz < 0L) return null
        return hz / 1_000_000f
    }

    /**
     * Computes the power drawn from the battery in Watts: `-current_now (µA) * voltage_now (µV) / 1e12`. The Thor
     * reports `current_now` negative while discharging and positive while charging, so draw comes out positive and
     * charging negative (shown as "Charging"). Rounded to 2 decimal places and clamped to `-20f..25f`.
     */
    fun computeBatteryPowerWatts(currentNowUaRaw: String?, voltageNowUvRaw: String?): Float? {
        val currentUa = currentNowUaRaw?.trim()?.toLongOrNull() ?: return null
        val voltageUv = voltageNowUvRaw?.trim()?.toLongOrNull() ?: return null
        val watts = -(currentUa.toDouble() * voltageUv.toDouble()) / 1e12
        val rounded = (round(watts * 100.0) / 100.0).toFloat()
        return rounded.coerceIn(POWER_MIN_WATTS, POWER_MAX_WATTS)
    }

    /**
     * Rounds raw kernel/ActivityManager total memory bytes (e.g. 11.52 GB) up to the nearest
     * nominal decimal GB (e.g. 12.0 GB).
     */
    fun nominalTotalRamGb(totalBytes: Long): Float {
        if (totalBytes <= 0L) return 0f
        val decimalGb = totalBytes.toDouble() / 1_000_000_000.0
        return ceil(decimalGb).toFloat()
    }

    /**
     * Computes `(ramUsedGb, ramTotalGb)` from `/proc/meminfo` (`MemTotal` / `MemAvailable` in kB),
     * scaling the available fraction against the nominal decimal total RAM (from [fallbackMemory]
     * or `MemTotal`), falling back directly to [fallbackMemory] if `/proc/meminfo` is unavailable.
     */
    fun ramUsageGb(memInfo: MemInfo?, fallbackMemory: SystemMemoryBytes?): Pair<Float, Float>? {
        val totalBytes = fallbackMemory?.totalBytes?.takeIf { it > 0L }
        val totalGb: Float
        val available: Double
        if (memInfo != null) {
            totalGb = nominalTotalRamGb(totalBytes ?: memInfo.totalKb * 1024L)
            available = memInfo.availableKb.toDouble() / memInfo.totalKb
        } else {
            if (fallbackMemory == null || totalBytes == null) return null
            totalGb = nominalTotalRamGb(totalBytes)
            available = fallbackMemory.availableBytes.toDouble() / totalBytes
        }
        return round2(((1.0 - available.coerceIn(0.0, 1.0)) * totalGb).toFloat()) to totalGb
    }

    /**
     * Normalizes raw FPS readings against the Thor top AMOLED panel's TE oscillator (~118.412 Hz
     * in 120 Hz mode, ~59.206 Hz in 60 Hz mode) so 0 missed VSYNCs reports exact `120` / `60`.
     */
    fun normalizeTeFps(rawFps: Float, nominalPeakHz: Float): Int {
        if (!rawFps.isFinite() || rawFps <= 0f) return 0
        val peak = if (nominalPeakHz > 0f) nominalPeakHz else 60f

        val highRampStart = peak * (110f / 120f)
        val highRampEnd = peak * TE_OSCILLATOR_RATIO

        val normalized = when {
            rawFps > highRampEnd && rawFps <= peak -> peak
            rawFps > highRampStart && rawFps <= highRampEnd -> {
                val t = (rawFps - highRampStart) / (highRampEnd - highRampStart)
                highRampStart + t * (peak - highRampStart)
            }
            peak >= 115f -> {
                val halfTe = 60f * TE_OSCILLATOR_RATIO
                when {
                    rawFps > halfTe && rawFps <= 60f -> 60f
                    rawFps > 55f && rawFps <= halfTe -> {
                        val t = (rawFps - 55f) / (halfTe - 55f)
                        55f + t * (60f - 55f)
                    }
                    else -> rawFps
                }
            }
            else -> rawFps
        }
        return normalized.roundToInt().coerceIn(0, peak.roundToInt())
    }

    /**
     * Legacy SurfaceFlinger page-flip FPS: `min(ceil(deltaFlips * 1000 / deltaMs), peakRefreshRate)`.
     */
    fun computeLegacyFlipFps(deltaFlips: Long, deltaMs: Long, peakRefreshRate: Int): Int {
        if (deltaFlips <= 0L || deltaMs <= 0L) return 0
        val raw = ceil(deltaFlips.toDouble() * 1000.0 / deltaMs.toDouble()).toInt()
        val cap = if (peakRefreshRate > 0) peakRefreshRate else 60
        return min(raw, cap)
    }

    private fun round1(v: Float): Float = (round(v * 10f) / 10f)
    private fun round2(v: Float): Float = (round(v * 100f) / 100f)
}

/**
 * Live hardware telemetry polling manager for the bottom-screen panel.
 *
 * Polling runs only while started (when the panel is visible on the Settings tab and either the
 * FPS card or readouts are enabled). Calling [stop] cancels polling immediately and zeroes ring
 * gauge values (`cpuCurFreqMhz`, `gpuCurFreqMhz`, `powerWatts`, `ramUsedGb`) and `fps`. [pause] keeps them.
 */
class TelemetryCollector(
    private val dataSource: TelemetryDataSource,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _snapshot = MutableStateFlow(TelemetrySnapshot())
    val snapshot: StateFlow<TelemetrySnapshot> = _snapshot.asStateFlow()

    /** A read under way can't be cancelled. Held to publish its values, so one that ends after a stop changes nothing. */
    private val publishing = Any()

    private var fpsJob: Job? = null
    private var metricsJob: Job? = null
    private var thermalZoneVerified: Boolean? = null
    private var systemMemory: SystemMemoryBytes? = null
    private var paused = false

    @Volatile private var accurateFpsProvider: () -> Boolean = { true }
    @Volatile private var cpuFreqScalingProvider: () -> Boolean = { false }
    @Volatile private var peakRefreshRateProvider: () -> Int = { 60 }
    @Volatile private var showFrameTimesProvider: () -> Boolean = { true }

    val isFpsRunning: Boolean
        get() = fpsJob?.isActive == true

    val isHardwareRunning: Boolean
        get() = metricsJob?.isActive == true

    val isRunning: Boolean
        get() = isFpsRunning || isHardwareRunning

    /**
     * Starts live FPS and hardware metrics polling. Calling [start] while already running restarts
     * the loops with the supplied providers.
     */
    fun start(
        accurateGameFps: () -> Boolean,
        cpuFreqScalingMode: () -> Boolean,
        peakRefreshRate: () -> Int,
        showFrameTimes: () -> Boolean = { true },
    ) {
        stopInternal(resetValues = false)
        update(
            pollFps = true,
            pollHardware = true,
            accurateGameFps = accurateGameFps,
            cpuFreqScalingMode = cpuFreqScalingMode,
            peakRefreshRate = peakRefreshRate,
            showFrameTimes = showFrameTimes,
        )
    }

    /**
     * Reconciles independent FPS and hardware polling jobs against what is currently visible.
     * Turning off one job cancels and zeroes only that job's fields without disturbing the other.
     */
    fun update(
        pollFps: Boolean,
        pollHardware: Boolean,
        accurateGameFps: () -> Boolean,
        cpuFreqScalingMode: () -> Boolean,
        peakRefreshRate: () -> Int,
        showFrameTimes: () -> Boolean = { true },
    ) {
        accurateFpsProvider = accurateGameFps
        cpuFreqScalingProvider = cpuFreqScalingMode
        peakRefreshRateProvider = peakRefreshRate
        showFrameTimesProvider = showFrameTimes

        if (pollFps) {
            if (fpsJob?.isActive != true) {
                // The worker follows the game anew after a pause, and says 0 until the game's first report.
                val zeroCountsFromMs = if (paused) dataSource.elapsedRealtimeMs() + RESUME_GRACE_MS else 0L
                fpsJob = scope.launch(ioDispatcher) {
                    var lastFlips: Long? = null
                    var lastFlipTimeMs: Long? = null
                    var initializedLegacyDelay = false

                    while (isActive) {
                        val accurate = accurateFpsProvider()
                        val peakHz = peakRefreshRateProvider().takeIf { it > 0 } ?: 60

                        if (accurate) {
                            val gameFps = dataSource.readPerGameFps()
                            val computedFps = if (gameFps != null && gameFps >= 0f) {
                                lastFlips = null
                                lastFlipTimeMs = null
                                TelemetryParsers.normalizeTeFps(gameFps, peakHz.toFloat())
                            } else {
                                val nowMs = dataSource.elapsedRealtimeMs()
                                val curFlips = dataSource.readSurfaceFlingerFlips()
                                val fps = computeFlipFallback(curFlips, nowMs, lastFlips, lastFlipTimeMs, peakHz)
                                if (curFlips != null) {
                                    lastFlips = curFlips
                                    lastFlipTimeMs = nowMs
                                }
                                fps
                            }
                            if (computedFps != null && (computedFps > 0 || dataSource.elapsedRealtimeMs() >= zeroCountsFromMs)) {
                                recordFps(computedFps, showFrameTimesProvider()) { isActive }
                            }
                            delay(ACCURATE_FPS_POLL_MS)
                        } else {
                            if (!initializedLegacyDelay) {
                                initializedLegacyDelay = true
                                delay(INITIAL_DELAY_MS)
                                if (!isActive) break
                            }
                            val nowMs = dataSource.elapsedRealtimeMs()
                            val curFlips = dataSource.readSurfaceFlingerFlips()
                            val fps = computeFlipFallback(curFlips, nowMs, lastFlips, lastFlipTimeMs, peakHz)
                            if (curFlips != null) {
                                lastFlips = curFlips
                                lastFlipTimeMs = nowMs
                            }
                            if (fps != null) {
                                recordFps(fps, showFrameTimesProvider()) { isActive }
                            }
                            delay(LEGACY_FPS_POLL_MS)
                        }
                    }
                }
            }
        } else {
            synchronized(publishing) {
                fpsJob?.cancel()
                fpsJob = null
                _snapshot.update { it.copy(fps = 0, frameTimesMs = emptyList()) }
            }
        }

        if (pollHardware) {
            if (metricsJob?.isActive != true) {
                metricsJob = scope.launch(ioDispatcher) {
                    delay(INITIAL_DELAY_MS)
                    while (isActive) {
                        pollHardwareMetricsOnce(cpuFreqScalingProvider()) { isActive }
                        delay(METRICS_POLL_MS)
                    }
                }
            }
        } else {
            synchronized(publishing) {
                metricsJob?.cancel()
                metricsJob = null
                _snapshot.update {
                    it.copy(
                        cpuCurFreqMhz = 0f,
                        gpuCurFreqMhz = 0f,
                        powerWatts = 0f,
                        ramUsedGb = 0f,
                    )
                }
            }
        }
        paused = false
    }

    /** Stops polling and leaves the last readings in place, for a panel that is dimmed but still in sight. */
    fun pause() {
        stopInternal(resetValues = false)
        paused = true
    }

    /**
     * Stops polling immediately and zeroes ring-gauge values (`cpuCurFreqMhz`, `gpuCurFreqMhz`,
     * `powerWatts`, `ramUsedGb`) and `fps`.
     */
    fun stop() {
        stopInternal(resetValues = true)
    }

    internal fun pollHardwareMetricsOnce(useScalingFreq: Boolean, wanted: () -> Boolean = { true }) {
        val needVerifyThermal = thermalZoneVerified == null
        val includeTemp = thermalZoneVerified != false

        val (curCpuPath, fallbackCurCpuPath) = if (useScalingFreq) {
            TelemetryParsers.CPU7_SCALING_CUR_FREQ to TelemetryParsers.CPU7_INFO_CUR_FREQ
        } else {
            TelemetryParsers.CPU7_INFO_CUR_FREQ to TelemetryParsers.CPU7_SCALING_CUR_FREQ
        }
        val (maxCpuPath, fallbackMaxCpuPath) = if (useScalingFreq) {
            TelemetryParsers.CPU7_SCALING_MAX_FREQ to TelemetryParsers.CPU7_INFO_MAX_FREQ
        } else {
            TelemetryParsers.CPU7_INFO_MAX_FREQ to TelemetryParsers.CPU7_SCALING_MAX_FREQ
        }

        val batchPaths = ArrayList<String>(13)
        val thermalTypeIdx = if (needVerifyThermal) {
            batchPaths.add("${dataSource.cpuThermalZone}/type")
            batchPaths.lastIndex
        } else {
            -1
        }
        val thermalTempIdx = if (includeTemp) {
            batchPaths.add("${dataSource.cpuThermalZone}/temp")
            batchPaths.lastIndex
        } else {
            -1
        }
        val curCpuIdx = batchPaths.size.also { batchPaths.add(curCpuPath) }
        val maxCpuIdx = batchPaths.size.also { batchPaths.add(maxCpuPath) }
        val cpuLimitIdx = batchPaths.size.also { batchPaths.add(TelemetryParsers.CPU7_DCVSH_FREQ_LIMIT) }
        val cpuOnlineIdx = batchPaths.size.also { batchPaths.add(TelemetryParsers.CPU7_ONLINE) }
        val gpuCurIdx = batchPaths.size.also { batchPaths.add(TelemetryParsers.GPU_CUR_FREQ) }
        val gpuMaxIdx = batchPaths.size.also { batchPaths.add(TelemetryParsers.GPU_MAX_FREQ) }
        val battCurrIdx = batchPaths.size.also { batchPaths.add(TelemetryParsers.BATTERY_CURRENT_NOW) }
        val battVoltIdx = batchPaths.size.also { batchPaths.add(TelemetryParsers.BATTERY_VOLTAGE_NOW) }
        val memInfoIdx = batchPaths.size.also { batchPaths.add(TelemetryParsers.PROC_MEMINFO) }
        val fanDutyIdx = if (dataSource.hasFanNodes) batchPaths.size.also { batchPaths.add(FanNodes.DUTY) } else -1
        val fanPeriodIdx = if (dataSource.hasFanNodes) batchPaths.size.also { batchPaths.add(FanNodes.PERIOD) } else -1

        val values = dataSource.readFiles(batchPaths)
        fun valueAt(idx: Int): String? = if (idx in values.indices) values[idx] else null

        val verified = thermalZoneVerified ?: run {
            val rawType = valueAt(thermalTypeIdx)
            if (rawType == null) {
                false
            } else {
                val ok = TelemetryParsers.isCpuThermalType(rawType)
                thermalZoneVerified = ok
                ok
            }
        }
        val cpuTempC = if (verified) {
            TelemetryParsers.parseCpuTempC(valueAt(thermalTempIdx))
        } else {
            null
        }

        // AYN's fan service is the fallback: on the Thor its own processes get busier with every question.
        val fanPercent = TelemetryParsers.fanPercentFromNodes(valueAt(fanDutyIdx), valueAt(fanPeriodIdx))
            ?: TelemetryParsers.parseFanPercent(dataSource.readFanSpeedPercentage())

        // Auto can take the fastest core offline. Its clock then reads "<unknown>" or stays at an old value, so the
        // fastest core still running is shown.
        val cpuCur = if (valueAt(cpuOnlineIdx)?.trim() == "0") {
            val cpu3Cur = if (useScalingFreq) TelemetryParsers.CPU3_SCALING_CUR_FREQ else TelemetryParsers.CPU3_INFO_CUR_FREQ
            val cpu3 = dataSource.readFiles(listOf(cpu3Cur, TelemetryParsers.CPU3_DCVSH_FREQ_LIMIT))
            TelemetryParsers.limitedCpuMhz(TelemetryParsers.parseCpuFreqKhz(cpu3.getOrNull(0)), cpu3.getOrNull(1))
        } else {
            TelemetryParsers.limitedCpuMhz(
                TelemetryParsers.parseCpuFreqKhz(valueAt(curCpuIdx) ?: dataSource.readFile(fallbackCurCpuPath)),
                valueAt(cpuLimitIdx),
            )
        }
        val cpuMax = TelemetryParsers.parseCpuFreqKhz(
            valueAt(maxCpuIdx) ?: dataSource.readFile(fallbackMaxCpuPath),
        )

        val gpuCur = TelemetryParsers.parseGpuFreqHz(valueAt(gpuCurIdx))
        val gpuMax = TelemetryParsers.parseGpuFreqHz(valueAt(gpuMaxIdx))

        val powerWatts = TelemetryParsers.computeBatteryPowerWatts(
            valueAt(battCurrIdx),
            valueAt(battVoltIdx),
        )

        // The total never changes, so with meminfo for the free part Android is asked only once.
        val memInfo = valueAt(memInfoIdx)?.let(ProcMeminfo::parse)
        val memory = systemMemory?.takeIf { memInfo != null }
            ?: dataSource.readSystemMemory()?.also { systemMemory = it }
        val ram = TelemetryParsers.ramUsageGb(memInfo, memory)

        publish(wanted) { prev ->
            prev.copy(
                cpuTempC = cpuTempC ?: prev.cpuTempC,
                fanPercent = fanPercent,
                cpuCurFreqMhz = cpuCur ?: prev.cpuCurFreqMhz,
                cpuMaxFreqMhz = cpuMax?.takeIf { it > 0f } ?: TelemetryParsers.FALLBACK_CPU_MAX_MHZ,
                gpuCurFreqMhz = gpuCur ?: prev.gpuCurFreqMhz,
                gpuMaxFreqMhz = gpuMax?.takeIf { it > 0f } ?: TelemetryParsers.FALLBACK_GPU_MAX_MHZ,
                powerWatts = powerWatts ?: prev.powerWatts,
                ramUsedGb = ram?.first ?: prev.ramUsedGb,
                ramTotalGb = ram?.second ?: prev.ramTotalGb,
            )
        }
    }

    private fun publish(wanted: () -> Boolean, change: (TelemetrySnapshot) -> TelemetrySnapshot) =
        synchronized(publishing) { if (wanted()) _snapshot.update(change) }

    private fun recordFps(fps: Int, showFrameTimes: Boolean, wanted: () -> Boolean) {
        publish(wanted) {
            val history = if (showFrameTimes && fps > 0) it.frameTimesMs.takeLast(29) + 1000f / fps else emptyList()
            it.copy(fps = fps, frameTimesMs = history)
        }
    }

    private fun computeFlipFallback(
        curFlips: Long?,
        nowMs: Long,
        prevFlips: Long?,
        prevMs: Long?,
        peakHz: Int,
    ): Int? {
        if (curFlips == null || prevFlips == null || prevMs == null) return null
        val deltaFlips = curFlips - prevFlips
        val deltaMs = nowMs - prevMs
        if (deltaFlips < 0L || deltaMs <= 0L) return null
        return TelemetryParsers.computeLegacyFlipFps(deltaFlips, deltaMs, peakHz)
    }

    private fun stopInternal(resetValues: Boolean) = synchronized(publishing) {
        fpsJob?.cancel()
        fpsJob = null
        metricsJob?.cancel()
        metricsJob = null
        paused = false
        if (resetValues) {
            _snapshot.update {
                it.copy(
                    fps = 0,
                    frameTimesMs = emptyList(),
                    cpuCurFreqMhz = 0f,
                    gpuCurFreqMhz = 0f,
                    powerWatts = 0f,
                    ramUsedGb = 0f,
                )
            }
        }
    }

    companion object {
        const val INITIAL_DELAY_MS = 500L
        const val ACCURATE_FPS_POLL_MS = 1_000L
        const val LEGACY_FPS_POLL_MS = 1_500L
        const val METRICS_POLL_MS = 1_500L
        const val RESUME_GRACE_MS = 3_000L
    }
}
