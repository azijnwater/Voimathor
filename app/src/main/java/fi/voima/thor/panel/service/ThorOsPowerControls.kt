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
internal class ThorOsPowerControls(private val scope: CoroutineScope, private val onError: () -> Unit) : PowerPanelDelegate {
    private val fan = "vendor.ayn.hardware.handheld.IFan/default"
    private val performance = "vendor.ayn.hardware.handheld.IPerformance/default"
    private val _mode = MutableStateFlow(-1)
    private val _fan = MutableStateFlow(-1)
    private val _speed = MutableStateFlow(50)
    override val performanceMode = _mode.asStateFlow()
    override val fanMode = _fan.asStateFlow()
    override val fanSpeed = _speed.asStateFlow()
    private val lock = Mutex()
    private val speedVersion = AtomicLong()
    // Refresh on panel open and after writes. Avoid repeated su prompts in the background.

    // IDs used by the panel's fixed speed dialog are mapped to the HAL's FanMode values.
    override val fanOptions: List<PerformanceOption> get() = listOf(
        PerformanceOption(7, str(R.string.auto)),
        PerformanceOption(1, str(R.string.quiet_mode)),
        PerformanceOption(4, str(R.string.balanced)),
        PerformanceOption(5, str(R.string.performance)),
        PerformanceOption(8, str(R.string.smooth_balanced)),
        PerformanceOption(6, str(R.string.custom)),
    )
    override val performanceOptions: List<PerformanceOption> get() = listOf(
        PerformanceOption(0, str(R.string.battery)),
        PerformanceOption(1, str(R.string.balanced)),
        PerformanceOption(2, str(R.string.performance)),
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

    private fun refresh() {
        read(performance, 1)?.takeIf { it in 0..2 }?.let { _mode.value = it }
        read(fan, 1)?.let {
            _fan.value = when (it) { 0 -> 7; 1 -> 1; 2 -> 4; 3 -> 5; 4 -> 8; 5 -> 6; else -> -1 }
        }
        read(fan, 5)?.takeIf { it in 0..100 }?.let { _speed.value = it }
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

    private fun update(action: () -> Boolean) {
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                val ok = runCatching { action() }.getOrDefault(false)
                refresh()
                if (!ok) {
                    Log.w("ThorOsPower", "HAL request failed")
                    onError()
                }
            }
        }
    }

    override fun setPerformanceMode(mode: Int) {
        if (mode in 0..2) update { call(performance, 2, mode) != null && read(performance, 1) == mode }
    }

    override fun setFanMode(mode: Int) {
        if (mode == 8) {
            update {
                // Points stay at or above the measured balanced curve. The HAL owns
                // temperature control and any firmware thermal overrides.
                val points = listOf(45 to 25, 50 to 30, 54 to 35, 58 to 43,
                    66 to 62, 72 to 78, 75 to 87, 82 to 100)
                val args = points.joinToString(" ") { (temp, duty) ->
                    "i32 1 i32 12 i32 $temp i32 $duty"
                }
                val result = RootClient.shared.exec("service call $fan 4 i32 ${points.size} $args").getOrNull()
                result?.contains(Regex("Parcel\\(\\s*00000000(?:\\s|\\))")) == true &&
                    call(fan, 2, 4) != null && read(fan, 1) == 4
            }
            return
        }
        val hal = when (mode) { 7 -> 0; 1 -> 1; 4 -> 2; 5 -> 3; 6 -> 5; else -> return }
        update { call(fan, 2, hal) != null && read(fan, 1) == hal }
    }

    override fun setCustomFanSpeed(speed: Int, temporary: Boolean) {
        val version = speedVersion.incrementAndGet()
        val value = speed.coerceIn(0, 100)
        _speed.value = value
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                if (version != speedVersion.get()) return@withLock
                val ok = call(fan, 6, value) != null &&
                    (read(fan, 1) == 5 || call(fan, 2, 5) != null)
                if (!temporary || !ok) {
                    refresh()
                    if (!ok) onError()
                }
            }
        }
    }
}
