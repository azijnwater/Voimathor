package fi.voima.thor.panel.host

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A selectable performance mode exposed by Voimathor's power code to the bottom-screen panel.
 */
data class PerformanceOption(
    val id: Int,
    val label: String,
    val iconRes: Int = 0,
)

/**
 * In-process host delegate contract for Performance Mode and Fan Control on the bottom-screen panel.
 *
 * When installed, the panel reads and writes performance mode, fan mode, and custom fan speed
 * through this delegate instead of stock AYN `Settings.System` keys.
 */
interface PowerPanelDelegate {
    val performanceOptions: List<PerformanceOption>
    val performanceMode: StateFlow<Int>
    val fanMode: StateFlow<Int>
    val fanSpeed: StateFlow<Int>

    fun setPerformanceMode(mode: Int)
    fun setFanMode(mode: Int)
    fun setCustomFanSpeed(speed: Int)
}

/**
 * Reactive holder for the active [PowerPanelDelegate].
 */
object PowerPanelContract {
    private val _delegate = MutableStateFlow<PowerPanelDelegate?>(null)
    val delegateFlow: StateFlow<PowerPanelDelegate?> = _delegate.asStateFlow()

    var delegate: PowerPanelDelegate?
        get() = _delegate.value
        set(value) {
            _delegate.value = value
        }

    fun install(delegate: PowerPanelDelegate) {
        _delegate.value = delegate
    }

    fun uninstall(delegate: PowerPanelDelegate) {
        if (_delegate.value === delegate) {
            _delegate.value = null
        }
    }
}
