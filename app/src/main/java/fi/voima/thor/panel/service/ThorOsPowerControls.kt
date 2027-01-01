package fi.voima.thor.panel.service

import android.util.Log
import fi.voima.thor.R
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.str
import fi.voima.thor.panel.host.PerformanceOption
import fi.voima.thor.panel.host.PowerPanelContract
import fi.voima.thor.panel.host.PowerPanelDelegate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/** Uses the same AYN HAL interfaces as Thor Center on ThorOS. */
internal class ThorOsPowerControls(private val scope: CoroutineScope, private val onError: (String) -> Unit) : PowerPanelDelegate {
    private val fan = "vendor.ayn.hardware.handheld.IFan/default"
    private val performance = "vendor.ayn.hardware.handheld.IPerformance/default"
    private val _mode = MutableStateFlow(-1)
    private val _fan = MutableStateFlow(-1)
    private val _speed = MutableStateFlow(DEFAULT_FIXED_SPEED)
    override val performanceMode = _mode.asStateFlow()
    override val fanMode = _fan.asStateFlow()
    override val fanSpeed = _speed.asStateFlow()
    private val lock = Mutex()
    private val speedVersion = AtomicLong()
    /** What the fan was last known to have, for when a drag is refused and can't be read back either. */
    private var knownSpeed = DEFAULT_FIXED_SPEED
    // Refresh on panel open and after writes. Avoid repeated su prompts in the background.

    // Marked as the Thor's own, so the panel has AYN's lowest fixed speed and no Off: no guard of ours runs here.
    // IDs used by the panel's fixed speed dialog are mapped to the HAL's FanMode values.
    override val fanOptions: List<PerformanceOption> get() = listOf(
        PerformanceOption(7, str(R.string.auto), thorsOwn = true),
        PerformanceOption(1, str(R.string.quiet_mode), thorsOwn = true),
        PerformanceOption(4, str(R.string.balanced), thorsOwn = true),
        PerformanceOption(5, str(R.string.performance), thorsOwn = true),
        PerformanceOption(6, str(R.string.custom), thorsOwn = true),
    )
    override val performanceOptions: List<PerformanceOption> get() = listOf(
        PerformanceOption(0, str(R.string.battery), thorsOwn = true),
        PerformanceOption(1, str(R.string.balanced), thorsOwn = true),
        PerformanceOption(2, str(R.string.performance), thorsOwn = true),
    )

    private fun call(service: String, transaction: Int, value: Int? = null): String? {
        val command = "service call $service $transaction" + (value?.let { " i32 $it" } ?: "")
        val result = RootClient.shared.exec(command).getOrNull() ?: return null
        // AIDL replies begin with the exception code (zero on success).
        return result.takeIf { it.contains(Regex("Parcel\\(\\s*00000000(?:\\s|\\))")) }
    }

    private fun read(service: String, transaction: Int): Int? {
        val reply = call(service, transaction) ?: return null
        return Regex("Parcel\\(\\s*00000000\\s+([0-9a-fA-F]{8})")
            .find(reply)?.groupValues?.get(1)?.toLongOrNull(16)?.toInt()
    }

    private fun readPerformance(): Int? = read(performance, 1)?.takeIf { it in 0..2 }

    /** The panel's id of the fan's mode, -1 for one it doesn't know. */
    private fun readFan(): Int? = read(fan, 1)?.let {
        when (it) { 0 -> 7; 1 -> 1; 2 -> 4; 3 -> 5; 5 -> 6; else -> -1 }
    }

    private fun refresh() {
        readPerformance()?.let { _mode.value = it }
        readFan()?.let { _fan.value = it }
        read(fan, 5)?.takeIf { it in 0..100 }?.let {
            knownSpeed = it
            _speed.value = it
        }
    }

    fun start() {
        PowerPanelContract.install(this)
    }

    fun refreshPanel() {
        scope.launch(Dispatchers.IO) { lock.withLock { refresh() } }
    }

    fun stop() {
        PowerPanelContract.uninstall(this)
    }

    private fun update(failed: Int, action: () -> Boolean) {
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                val ok = runCatching { action() }.getOrDefault(false)
                refresh()
                if (!ok) {
                    Log.w("ThorOsPower", "HAL request failed")
                    onError(str(failed))
                }
            }
        }
    }

    override fun setPerformanceMode(mode: Int) {
        if (mode in 0..2) update(R.string.couldnt_change_performance_mode) { writePerformance(mode) }
    }

    private fun writePerformance(mode: Int) = call(performance, 2, mode) != null && read(performance, 1) == mode

    override fun setFanMode(mode: Int) {
        if (fanOptions.any { it.id == mode }) update(R.string.couldnt_change_fan_mode) { writeFan(mode) }
    }

    private fun writeFan(mode: Int): Boolean {
        val hal = when (mode) { 7 -> 0; 1 -> 1; 4 -> 2; 5 -> 3; 6 -> 5; else -> return false }
        // The speed kept there can be from another app, and too low to stay on.
        return (mode != 6 || call(fan, 6, (read(fan, 5) ?: DEFAULT_FIXED_SPEED).coerceIn(MIN_FIXED_SPEED, 100)) != null) &&
            call(fan, 2, hal) != null && read(fan, 1) == hal
    }

    /** Nothing follows the modes while the panel is closed, so it asks before it decides. */
    override fun readAndStep(ofFan: Boolean, say: (String) -> Unit): Boolean {
        update(if (ofFan) R.string.couldnt_change_fan_mode else R.string.couldnt_change_performance_mode) {
            val now = (if (ofFan) readFan() else readPerformance()) ?: return@update false
            val options = if (ofFan) fanOptions else performanceOptions
            val pick = options[(options.indexOfFirst { it.id == now } + 1) % options.size]
            (if (ofFan) writeFan(pick.id) else writePerformance(pick.id)).also { done -> if (done) say(pick.label) }
        }
        return true
    }

    override fun setCustomFanSpeed(speed: Int, temporary: Boolean) {
        val version = speedVersion.incrementAndGet()
        val value = speed.coerceIn(MIN_FIXED_SPEED, 100)
        _speed.value = value
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                if (version != speedVersion.get()) return@withLock
                val ok = call(fan, 6, value) != null &&
                    (read(fan, 1) == 5 || call(fan, 2, 5) != null)
                if (ok) knownSpeed = value else if (version == speedVersion.get()) _speed.value = knownSpeed
                if (!temporary || !ok) {
                    refresh()
                    if (!ok) onError(str(R.string.couldnt_set_fan_speed))
                }
            }
        }
    }

    private companion object {
        /** AYN's own panel goes no lower. */
        const val MIN_FIXED_SPEED = 35
        const val DEFAULT_FIXED_SPEED = 50
    }
}
