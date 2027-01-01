package fi.voima.thor.panel.host

import fi.voima.thor.core.str
import fi.voima.thor.R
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
    /** A vendor mode, which the panel marks as the Thor's own. */
    val thorsOwn: Boolean = false,
)

/** The panel's mark for the vendor's own modes, shown while Voimathor does not run power or fan. */
val THORS_OWN: String get() = str(R.string.thors_own)

/**
 * In-process host delegate contract for Performance Mode and Fan Control on the bottom-screen panel.
 *
 * When installed, the panel reads and writes performance mode, fan mode, and custom fan speed
 * through this delegate instead of stock AYN `Settings.System` keys.
 */
interface PowerPanelDelegate {
    val performanceOptions: List<PerformanceOption>
    /** Live updates of [performanceOptions] when custom limits or saved profiles change. */
    val performanceOptionsFlow: StateFlow<List<PerformanceOption>> get() = MutableStateFlow(performanceOptions)
    val performanceMode: StateFlow<Int>
    val fanMode: StateFlow<Int>
    val fanSpeed: StateFlow<Int>

    /** The fan modes the panel offers, in order, by the ids [fanMode] and [setFanMode] use; empty for the vendor's. */
    val fanOptions: List<PerformanceOption> get() = emptyList()

    /** Live updates of [fanOptions] when settings such as Show Thor's own change. */
    val fanOptionsFlow: StateFlow<List<PerformanceOption>> get() = MutableStateFlow(fanOptions)

    /** Set while a game is in front: a pick in the mode and fan menus is then for that game. */
    val gameScope: StateFlow<PanelGameScope?> get() = MutableStateFlow(null)

    /** True when Custom fan mode is running a curve rather than the fixed-speed slider. */
    val fanCurveActive: StateFlow<Boolean> get() = MutableStateFlow(false)

    /** [PanelGameScope.GENERAL] here and in [setFanMode] takes the game's own choice away. */
    fun setPerformanceMode(mode: Int)
    fun setFanMode(mode: Int)

    /**
     * A shortcut's step to the next fan or performance mode, for a host that has to read the one in force first; [say]
     * gets the name of the new one. False where [fanMode] and [performanceMode] are live: the panel steps from those.
     */
    fun readAndStep(ofFan: Boolean, say: (String) -> Unit): Boolean = false

    /** A drag's steps are [temporary]: the fan follows them, and the last one comes again to be saved. */
    fun setCustomFanSpeed(speed: Int, temporary: Boolean)

    /** Swap Screens moved the apps: another game may be in front now. */
    fun onScreensSwapped() {}
}

/**
 * What the general settings say while Per-game settings are on and a game is in front. Each is the menu's first option,
 * picked as [GENERAL], and selected while the game follows the general setting.
 */
data class PanelGameScope(
    val generalMode: PerformanceOption? = null,
    val generalFan: PerformanceOption? = null,
    val modeUsesGlobal: Boolean = false,
    val fanUsesGlobal: Boolean = false,
) {
    companion object {
        const val GENERAL = -2
    }
}

/**
 * Reactive holder for the active [PowerPanelDelegate].
 */
object PowerPanelContract {
    /** The vendor's own `fan_mode` values, written straight to `Settings.System` while no host owns the fan. */
    val STOCK_FAN_OPTIONS: List<PerformanceOption> get() = listOf(
        PerformanceOption(id = 1, label = str(R.string.quiet_mode), iconRes = R.drawable.panel_ic_fan_quiet_mode, thorsOwn = true),
        PerformanceOption(id = 4, label = str(R.string.smart_mode), iconRes = R.drawable.panel_ic_fan_smart_mode, thorsOwn = true),
        PerformanceOption(id = 5, label = str(R.string.sports_mode), iconRes = R.drawable.panel_ic_fan_sport_mode, thorsOwn = true),
        PerformanceOption(id = 6, label = str(R.string.custom), iconRes = R.drawable.panel_ic_fan_custom_mode, thorsOwn = true),
        PerformanceOption(id = 0, label = str(R.string.off), iconRes = R.drawable.panel_ic_ban_on_use, thorsOwn = true),
    )

    /** The vendor's own `performance_mode` values, used while no host owns power. */
    val STOCK_PERFORMANCE_OPTIONS: List<PerformanceOption> get() = listOf(
        PerformanceOption(id = 0, label = str(R.string.standard), thorsOwn = true),
        PerformanceOption(id = 1, label = str(R.string.performance), thorsOwn = true),
        PerformanceOption(id = 2, label = str(R.string.high_performance), thorsOwn = true),
    )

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
