package fi.voima.thor.panel.controls

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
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
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * Snapshot of live Thor hardware telemetry for the Settings-page FPS card and ring gauges.
 */
data class TelemetrySnapshot(
    val fps: Int = 0,
    val cpuTempC: Float = 0f,
    val fanPercent: Int = 0,
    val cpuCurFreqGhz: Float = 0f,
    val cpuMaxFreqGhz: Float = TelemetryParsers.FALLBACK_CPU_MAX_GHZ,
    val cpuFreqFormatted: String = "",
    val gpuCurFreqMhz: Float = 0f,
    val gpuMaxFreqMhz: Float = TelemetryParsers.FALLBACK_GPU_MAX_MHZ,
    val gpuFreqFormatted: String = "",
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

    override fun readFile(path: String): String? = backend.readSysfsOrProc(path)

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
    const val THERMAL_ZONE_48_TYPE = "/sys/devices/virtual/thermal/thermal_zone48/type"
    const val THERMAL_ZONE_48_TEMP = "/sys/devices/virtual/thermal/thermal_zone48/temp"
    const val CPU7_INFO_CUR_FREQ = "/sys/devices/system/cpu/cpu7/cpufreq/cpuinfo_cur_freq"
    const val CPU7_INFO_MAX_FREQ = "/sys/devices/system/cpu/cpu7/cpufreq/cpuinfo_max_freq"
    const val CPU7_SCALING_CUR_FREQ = "/sys/devices/system/cpu/cpu7/cpufreq/scaling_cur_freq"
    const val CPU7_SCALING_MAX_FREQ = "/sys/devices/system/cpu/cpu7/cpufreq/scaling_max_freq"
    const val GPU_CUR_FREQ = "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq"
    const val GPU_MAX_FREQ = "/sys/class/kgsl/kgsl-3d0/devfreq/max_freq"
    const val BATTERY_CURRENT_NOW = "/sys/class/power_supply/battery/current_now"
    const val BATTERY_VOLTAGE_NOW = "/sys/class/power_supply/battery/voltage_now"
    const val PROC_MEMINFO = "/proc/meminfo"

    const val FALLBACK_CPU_MAX_GHZ = 3.2f
    const val FALLBACK_GPU_MAX_MHZ = 680f

    const val POWER_MIN_WATTS = -20f
    const val POWER_MAX_WATTS = 25f

    /** Thor top AMOLED DDIC TE oscillator ratio (~118.412 Hz at nominal 120 Hz). */
    const val TE_OSCILLATOR_RATIO = 118.412f / 120f

    private val MEM_TOTAL_REGEX = Regex("""(?m)^MemTotal:\s*(\d+)\s*kB""")
    private val MEM_AVAILABLE_REGEX = Regex("""(?m)^MemAvailable:\s*(\d+)\s*kB""")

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

    /** Converts °C to °F rounded to 1 decimal place (or returns rounded °C if [fahrenheit] is false). */
    fun convertTemp(celsius: Float, fahrenheit: Boolean): Float {
        return if (fahrenheit) round1(celsius * 9f / 5f + 32f) else round1(celsius)
    }

    /** Converts vendor `IFanControlProvider` ratio (`0.0f..1.0f`) to integer `0..100`. */
    fun parseFanPercent(ratio: Float): Int {
        if (!ratio.isFinite()) return 0
        return (ratio * 100f).roundToInt().coerceIn(0, 100)
    }

    /**
     * Parses CPU frequency in kHz.
     * Returns `(ghz, formattedString)` where `>= 1_000_000` kHz formats as GHz (2 decimals)
     * and `>= 1_000` kHz formats as MHz (2 decimals).
     */
    fun parseCpuFreqKhz(rawKhz: String?): Pair<Float, String>? {
        val khz = rawKhz?.trim()?.toLongOrNull() ?: return null
        if (khz < 0L) return null
        val ghz = khz / 1_000_000f
        val formatted = when {
            khz >= 1_000_000L -> String.format(Locale.US, "%.2f GHz", khz / 1_000_000.0)
            khz >= 1_000L -> String.format(Locale.US, "%.2f MHz", khz / 1_000.0)
            else -> "$khz kHz"
        }
        return ghz to formatted
    }

    /**
     * Parses GPU frequency in Hz.
     * Returns `(mhz, formattedString)` where `>= 1_000_000_000` Hz formats as GHz (2 decimals)
     * and `>= 1_000_000` Hz formats as MHz (2 decimals).
     */
    fun parseGpuFreqHz(rawHz: String?): Pair<Float, String>? {
        val hz = rawHz?.trim()?.toLongOrNull() ?: return null
        if (hz < 0L) return null
        val mhz = hz / 1_000_000f
        val formatted = when {
            hz >= 1_000_000_000L -> String.format(Locale.US, "%.2f GHz", hz / 1_000_000_000.0)
            hz >= 1_000_000L -> String.format(Locale.US, "%.2f MHz", hz / 1_000_000.0)
            else -> "$hz Hz"
        }
        return mhz to formatted
    }

    /**
     * Computes battery power in Watts: `current_now (µA) * voltage_now (µV) / 1e12`,
     * rounded to 2 decimal places and clamped to `-20f..25f`.
     */
    fun computeBatteryPowerWatts(currentNowUaRaw: String?, voltageNowUvRaw: String?): Float? {
        val currentUa = currentNowUaRaw?.trim()?.toLongOrNull() ?: return null
        val voltageUv = voltageNowUvRaw?.trim()?.toLongOrNull() ?: return null
        val watts = (currentUa.toDouble() * voltageUv.toDouble()) / 1e12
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
    fun parseRamUsageGb(
        memInfoText: String?,
        fallbackMemory: SystemMemoryBytes?,
    ): Pair<Float, Float>? {
        val nominalTotal = when {
            fallbackMemory != null && fallbackMemory.totalBytes > 0L ->
                nominalTotalRamGb(fallbackMemory.totalBytes)
            else -> null
        }

        if (!memInfoText.isNullOrBlank()) {
            val totalKb = MEM_TOTAL_REGEX.find(memInfoText)?.groupValues?.get(1)?.toLongOrNull()
            val availKb = MEM_AVAILABLE_REGEX.find(memInfoText)?.groupValues?.get(1)?.toLongOrNull()
            if (totalKb != null && totalKb > 0L && availKb != null && availKb >= 0L) {
                val totalGb = nominalTotal ?: nominalTotalRamGb(totalKb * 1024L)
                val availFraction = (availKb.toDouble() / totalKb.toDouble()).coerceIn(0.0, 1.0)
                val usedGb = round2(((1.0 - availFraction) * totalGb).toFloat())
                return usedGb to totalGb
            }
        }

        if (fallbackMemory != null && fallbackMemory.totalBytes > 0L) {
            val totalGb = nominalTotalRamGb(fallbackMemory.totalBytes)
            val availFraction = (fallbackMemory.availableBytes.toDouble() / fallbackMemory.totalBytes.toDouble())
                .coerceIn(0.0, 1.0)
            val usedGb = round2(((1.0 - availFraction) * totalGb).toFloat())
            return usedGb to totalGb
        }
        return null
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
 * gauge values (`cpuCurFreqGhz`, `gpuCurFreqMhz`, `powerWatts`, `ramUsedGb`) and `fps`.
 */
class TelemetryCollector(
    private val dataSource: TelemetryDataSource,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _snapshot = MutableStateFlow(TelemetrySnapshot())
    val snapshot: StateFlow<TelemetrySnapshot> = _snapshot.asStateFlow()

    private var fpsJob: Job? = null
    private var metricsJob: Job? = null
    private var thermalZoneVerified: Boolean? = null

    val isRunning: Boolean
        get() = fpsJob?.isActive == true || metricsJob?.isActive == true

    /**
     * Starts live FPS and hardware metrics polling. Calling [start] while already running restarts
     * the loops with the supplied providers.
     */
    fun start(
        accurateGameFps: () -> Boolean,
        cpuFreqScalingMode: () -> Boolean,
        peakRefreshRate: () -> Int,
    ) {
        stopInternal(resetValues = false)

        fpsJob = scope.launch(ioDispatcher) {
            var lastFlips: Long? = null
            var lastFlipTimeMs: Long? = null
            var initializedLegacyDelay = false

            while (isActive) {
                val accurate = accurateGameFps()
                val peakHz = peakRefreshRate().takeIf { it > 0 } ?: 60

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
                    if (computedFps != null) {
                        _snapshot.update { it.copy(fps = computedFps) }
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
                        _snapshot.update { it.copy(fps = fps) }
                    }
                    delay(LEGACY_FPS_POLL_MS)
                }
            }
        }

        metricsJob = scope.launch(ioDispatcher) {
            delay(INITIAL_DELAY_MS)
            while (isActive) {
                pollHardwareMetricsOnce(cpuFreqScalingMode())
                delay(METRICS_POLL_MS)
            }
        }
    }

    /**
     * Stops polling immediately and zeroes ring-gauge values (`cpuCurFreqGhz`, `gpuCurFreqMhz`,
     * `powerWatts`, `ramUsedGb`) and `fps`.
     */
    fun stop() {
        stopInternal(resetValues = true)
    }

    internal fun pollHardwareMetricsOnce(useScalingFreq: Boolean) {
        val verified = thermalZoneVerified ?: run {
            val ok = TelemetryParsers.isCpuThermalType(dataSource.readFile(TelemetryParsers.THERMAL_ZONE_48_TYPE))
            thermalZoneVerified = ok
            ok
        }
        val cpuTempC = if (verified) {
            TelemetryParsers.parseCpuTempC(dataSource.readFile(TelemetryParsers.THERMAL_ZONE_48_TEMP))
        } else {
            null
        }

        val fanPercent = TelemetryParsers.parseFanPercent(dataSource.readFanSpeedPercentage())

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

        val cpuCur = TelemetryParsers.parseCpuFreqKhz(
            dataSource.readFile(curCpuPath) ?: dataSource.readFile(fallbackCurCpuPath),
        )
        val cpuMax = TelemetryParsers.parseCpuFreqKhz(
            dataSource.readFile(maxCpuPath) ?: dataSource.readFile(fallbackMaxCpuPath),
        )

        val gpuCur = TelemetryParsers.parseGpuFreqHz(dataSource.readFile(TelemetryParsers.GPU_CUR_FREQ))
        val gpuMax = TelemetryParsers.parseGpuFreqHz(dataSource.readFile(TelemetryParsers.GPU_MAX_FREQ))

        val powerWatts = TelemetryParsers.computeBatteryPowerWatts(
            dataSource.readFile(TelemetryParsers.BATTERY_CURRENT_NOW),
            dataSource.readFile(TelemetryParsers.BATTERY_VOLTAGE_NOW),
        )

        val ram = TelemetryParsers.parseRamUsageGb(
            dataSource.readFile(TelemetryParsers.PROC_MEMINFO),
            dataSource.readSystemMemory(),
        )

        _snapshot.update { prev ->
            prev.copy(
                cpuTempC = cpuTempC ?: prev.cpuTempC,
                fanPercent = fanPercent,
                cpuCurFreqGhz = cpuCur?.first ?: prev.cpuCurFreqGhz,
                cpuMaxFreqGhz = cpuMax?.first?.takeIf { it > 0f } ?: TelemetryParsers.FALLBACK_CPU_MAX_GHZ,
                cpuFreqFormatted = cpuCur?.second ?: prev.cpuFreqFormatted,
                gpuCurFreqMhz = gpuCur?.first ?: prev.gpuCurFreqMhz,
                gpuMaxFreqMhz = gpuMax?.first?.takeIf { it > 0f } ?: TelemetryParsers.FALLBACK_GPU_MAX_MHZ,
                gpuFreqFormatted = gpuCur?.second ?: prev.gpuFreqFormatted,
                powerWatts = powerWatts ?: prev.powerWatts,
                ramUsedGb = ram?.first ?: prev.ramUsedGb,
                ramTotalGb = ram?.second ?: prev.ramTotalGb,
            )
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

    private fun stopInternal(resetValues: Boolean) {
        fpsJob?.cancel()
        fpsJob = null
        metricsJob?.cancel()
        metricsJob = null
        if (resetValues) {
            _snapshot.update {
                it.copy(
                    fps = 0,
                    cpuCurFreqGhz = 0f,
                    gpuCurFreqMhz = 0f,
                    powerWatts = 0f,
                    ramUsedGb = 0f,
                )
            }
        }
    }

    companion object {
        const val INITIAL_DELAY_MS = 500L
        const val ACCURATE_FPS_POLL_MS = 500L
        const val LEGACY_FPS_POLL_MS = 1_500L
        const val METRICS_POLL_MS = 1_500L
    }
}
