package fi.voima.thor.panel.controls

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import fi.voima.thor.core.Thor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Abstraction over Android refresh-rate `Settings.System` and `DisplayManager` I/O so
 * [RefreshRateController] can be unit-tested on the JVM.
 */
interface RefreshRateSettingsIo {
    fun readPeakRefreshRate(): Float?
    fun readMinRefreshRate(): Float?
    fun writeRefreshRates(minHz: Float, peakHz: Float): Boolean
    fun readActiveDisplayRefreshRate(): Float
    fun readMaxSupportedRefreshRate(): Float
}

/**
 * Scheduler abstraction for the main-looper 220 ms deferred write timer.
 */
interface MainLooperScheduler {
    interface Cancellable {
        fun cancel()
    }

    fun postDelayed(delayMs: Long, action: Runnable): Cancellable
}

class AndroidMainLooperScheduler(
    private val handler: Handler = Handler(Looper.getMainLooper()),
) : MainLooperScheduler {
    override fun postDelayed(delayMs: Long, action: Runnable): MainLooperScheduler.Cancellable {
        handler.postDelayed(action, delayMs)
        return object : MainLooperScheduler.Cancellable {
            override fun cancel() {
                handler.removeCallbacks(action)
            }
        }
    }
}

class AndroidRefreshRateSettingsIo(
    private val context: Context,
    private val backend: PrivilegedControlBackend,
) : RefreshRateSettingsIo {
    private val resolver = context.applicationContext.contentResolver
    private val displayManager = context.applicationContext.getSystemService(DisplayManager::class.java)

    override fun readPeakRefreshRate(): Float? {
        return runCatching { Settings.System.getFloat(resolver, KEY_PEAK_REFRESH_RATE) }.getOrNull()
    }

    override fun readMinRefreshRate(): Float? {
        return runCatching { Settings.System.getFloat(resolver, KEY_MIN_REFRESH_RATE) }.getOrNull()
    }

    override fun writeRefreshRates(minHz: Float, peakHz: Float): Boolean {
        val minOk = writeFloatSetting(KEY_MIN_REFRESH_RATE, minHz)
        val peakOk = writeFloatSetting(KEY_PEAK_REFRESH_RATE, peakHz)
        return minOk && peakOk
    }

    override fun readActiveDisplayRefreshRate(): Float {
        val rate = runCatching { displayManager?.getDisplay(Thor.TOP_DISPLAY)?.refreshRate }.getOrNull()
        return if (rate != null && rate > 0f) rate else RefreshRateController.DEFAULT_LOW_HZ
    }

    override fun readMaxSupportedRefreshRate(): Float {
        val modes = runCatching { displayManager?.getDisplay(Thor.TOP_DISPLAY)?.supportedModes }.getOrNull()
        val maxRate = modes?.maxOfOrNull { it.refreshRate }
        return if (maxRate != null && maxRate > 0f) maxRate else RefreshRateController.DEFAULT_MAX_HZ
    }

    private fun writeFloatSetting(key: String, value: Float): Boolean {
        val direct = runCatching { Settings.System.putFloat(resolver, key, value) }.getOrDefault(false)
        if (direct) return true
        return backend.putSetting(SettingsNamespace.SYSTEM, key, value.toString())
    }

    companion object {
        const val KEY_MIN_REFRESH_RATE = "min_refresh_rate"
        const val KEY_PEAK_REFRESH_RATE = "peak_refresh_rate"
    }
}

/**
 * Deadlock-safe refresh-rate controller for the AYN Thor (60 / 120 Hz).
 *
 * Updates the UI state immediately while coalescing and deferring the `Settings.System` writes
 * (`min_refresh_rate` and `peak_refresh_rate`) by exactly **220 ms** on the main looper to avoid
 * the Thor Android 13 `DisplayModeDirector` / `DisplayManagerService$SyncRoot` AB-BA deadlock
 * during Display 4 tap/focus-bounce traversal bursts.
 */
class RefreshRateController(
    private val io: RefreshRateSettingsIo,
    private val scheduler: MainLooperScheduler = AndroidMainLooperScheduler(),
) {
    private val lock = Any()

    private val _maxSupportedRefreshRateHz = MutableStateFlow(readMaxHz())
    val maxSupportedRefreshRateHz: StateFlow<Float> = _maxSupportedRefreshRateHz.asStateFlow()

    private val _currentRefreshRateHz = MutableStateFlow(readCurrentHzInternal())
    val currentRefreshRateHz: StateFlow<Int> = _currentRefreshRateHz.asStateFlow()

    private var pendingTargetHz: Float? = null
    private var pendingTask: MainLooperScheduler.Cancellable? = null

    val isHighRefreshRate: Boolean
        get() = _currentRefreshRateHz.value >= HIGH_RATE_THRESHOLD_HZ

    /**
     * Re-reads hardware refresh rate and max supported rate.
     * If a deferred write is still pending, preserves the pending target as the UI state.
     */
    fun refresh(): Int = synchronized(lock) {
        _maxSupportedRefreshRateHz.value = readMaxHz()
        val pending = pendingTargetHz
        if (pending != null) {
            return pending.roundToInt()
        }
        val current = readCurrentHzInternal()
        _currentRefreshRateHz.value = current
        current
    }

    /**
     * Toggles between 60 Hz and the display's max supported refresh rate (120 Hz on Thor).
     * Rule: if current `>= 90` -> `60f`, else max supported rate (`120f`).
     */
    fun toggleRefreshRate(): Float {
        val target = synchronized(lock) {
            if (_currentRefreshRateHz.value >= HIGH_RATE_THRESHOLD_HZ) {
                DEFAULT_LOW_HZ
            } else {
                _maxSupportedRefreshRateHz.value
            }
        }
        requestRefreshRate(target)
        return target
    }

    /**
     * Requests a target refresh rate in Hz. Updates [currentRefreshRateHz] immediately and
     * coalesces the actual `Settings.System` commit behind a [DEBOUNCE_DELAY_MS] (220 ms) delay.
     */
    fun requestRefreshRate(hz: Float) = synchronized(lock) {
        if (!hz.isFinite() || hz <= 0f) return@synchronized
        _currentRefreshRateHz.value = hz.roundToInt()
        pendingTask?.cancel()
        pendingTargetHz = hz
        pendingTask = scheduler.postDelayed(DEBOUNCE_DELAY_MS) {
            commitPendingWrite()
        }
    }

    /**
     * Immediately flushes any pending deferred write (e.g. on repository/service unregister).
     */
    fun unregister() {
        commitPendingWrite()
    }

    /**
     * Flushes any pending deferred write immediately. Returns `true` if a write was executed.
     */
    fun flush(): Boolean = commitPendingWrite()

    private fun commitPendingWrite(): Boolean {
        val target = synchronized(lock) {
            val t = pendingTargetHz ?: return false
            pendingTask?.cancel()
            pendingTask = null
            pendingTargetHz = null
            t
        }
        val curMin = io.readMinRefreshRate()
        val curPeak = io.readPeakRefreshRate()
        if (curMin != null && curPeak != null &&
            abs(curMin - target) <= TOLERANCE_HZ && abs(curPeak - target) <= TOLERANCE_HZ
        ) {
            return false
        }
        val ok = io.writeRefreshRates(minHz = target, peakHz = target)
        // Also after a write that worked: a refresh between taking the target and writing it read the old rate.
        val actual = if (ok) target.roundToInt() else readCurrentHzInternal()
        synchronized(lock) {
            if (pendingTargetHz == null) {
                _currentRefreshRateHz.value = actual
            }
        }
        return ok
    }

    private fun readMaxHz(): Float =
        io.readMaxSupportedRefreshRate().takeIf { it.isFinite() && it > 0f } ?: DEFAULT_MAX_HZ

    private fun readCurrentHzInternal(): Int {
        val rate = io.readPeakRefreshRate()?.takeIf { it.isFinite() && it > 0f }
            ?: io.readActiveDisplayRefreshRate().takeIf { it.isFinite() && it > 0f }
            ?: DEFAULT_LOW_HZ
        return rate.roundToInt()
    }

    companion object {
        const val DEBOUNCE_DELAY_MS = 220L
        const val TOLERANCE_HZ = 0.5f
        const val HIGH_RATE_THRESHOLD_HZ = 90
        const val DEFAULT_LOW_HZ = 60f
        const val DEFAULT_MAX_HZ = 120f
    }
}
