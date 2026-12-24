package fi.voima.thor.power.facade

import fi.voima.thor.core.Words
import fi.voima.thor.core.str
import fi.voima.thor.R
import fi.voima.thor.panel.host.PerformanceOption
import fi.voima.thor.panel.host.PowerPanelContract
import fi.voima.thor.panel.host.PowerPanelDelegate
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.games.Banner
import fi.voima.thor.power.overlay.PowerOverlays
import fi.voima.thor.power.overlay.QuickMenu
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.PowerSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The mode ids the bottom-screen panel shows and sends back. */
object PanelIds {
    const val BALANCED = 0
    const val AUTO = 1
    const val MAX = 2
    const val SAVER = 3
    const val CUSTOM = 4
    /** Stock has no panel option, so the panel shows none picked. */
    const val NONE = -1

    fun modeId(mode: PowerMode): Int = when (mode) {
        PowerMode.AUTO -> AUTO
        PowerMode.MAX -> MAX
        PowerMode.BALANCED -> BALANCED
        PowerMode.BATTERY_SAVER -> SAVER
        PowerMode.CUSTOM -> CUSTOM
    }

    /** A game's own mode: a saved setup shows as Custom. */
    fun modeId(mode: GameMode): Int = when (mode) {
        is GameMode.Of -> modeId(mode.mode)
        is GameMode.Setup -> CUSTOM
        GameMode.Stock -> NONE
    }

    fun mode(id: Int): PowerMode? = when (id) {
        AUTO -> PowerMode.AUTO
        MAX -> PowerMode.MAX
        BALANCED -> PowerMode.BALANCED
        SAVER -> PowerMode.BATTERY_SAVER
        CUSTOM -> PowerMode.CUSTOM
        else -> null
    }

    /** The store's fan mode, or the vendor's `fan_mode` while power doesn't manage the fan (Auto when unknown). */
    fun fanId(s: PowerSettings, vendor: Int?): Int = s.fanMode?.value ?: vendor ?: FanMode.AUTO.value

    fun fanMode(id: Int): FanMode? = FanMode.of(id)
}

/**
 * The bottom-screen panel's Performance and Fan controls, over the facade. With a game in front, Performance shows and
 * changes what the quick menu does under its scope; fan is always global.
 */
class PanelDelegate(
    private val core: PowerCore,
    vendorFan: Flow<Int?>,
    parentScope: CoroutineScope,
    private val screensSwapped: () -> Unit = {},
) : PowerPanelDelegate {
    private val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]))

    override val performanceMode: StateFlow<Int> = core.state.map(::modeId)
        .stateIn(scope, SharingStarted.Eagerly, modeId(core.state.value))

    override val fanMode: StateFlow<Int> = combine(core.state, vendorFan) { st, v -> PanelIds.fanId(st.settings, v) }
        .stateIn(scope, SharingStarted.Eagerly, PanelIds.fanId(core.state.value.settings, null))

    override val fanSpeed: StateFlow<Int> = core.state.map { it.settings.fanSlider }
        .stateIn(scope, SharingStarted.Eagerly, core.state.value.settings.fanSlider)

    override val performanceScopeNote: StateFlow<String?> = combine(core.state, Words.language) { st, _ ->
        when {
            st.game == null -> null
            st.settings.perGame && st.settings.quickMenuScope == fi.voima.thor.power.store.QuickMenuScope.THIS_GAME -> str(R.string.this_game)
            else -> str(R.string.all_games)
        }
    }.stateIn(scope, SharingStarted.Eagerly, null)

    override val fanCurveActive: StateFlow<Boolean> = core.state.map { st ->
        st.settings.fanMode == FanMode.CUSTOM && !st.settings.fanSliderOn
    }.stateIn(scope, SharingStarted.Eagerly, false)

    override val performanceOptions: List<PerformanceOption> get() = OPTIONS

    override val fanOptions: List<PerformanceOption> get() = FAN_OPTIONS

    override fun setPerformanceMode(mode: Int) {
        val m = PanelIds.mode(mode) ?: return
        val st = core.state.value
        val writes = PowerOverlays.writesTo(core)
        QuickMenu.modeWrites(st.settings, st.game, m).forEach(writes::apply)
    }

    private fun modeId(st: PowerState): Int = PanelIds.modeId(QuickMenu.scopedMode(st.settings, st.game))

    /** The panel shows Custom with its speed slider, so picking Custom there runs the slider's speed, not the curve. */
    override fun setFanMode(mode: Int) {
        when (val m = PanelIds.fanMode(mode)) {
            null -> Unit
            FanMode.CUSTOM -> core.setFanSlider(core.state.value.settings.fanSlider)
            else -> core.setFanMode(m)
        }
    }

    override fun setCustomFanSpeed(speed: Int) = core.setFanSlider(speed)

    override fun onScreensSwapped() = screensSwapped()

    /** Makes the panel use this delegate. */
    fun install() {
        PowerPanelContract.install(this)
    }

    /** Puts the panel back on its own controls, if this delegate is the one installed, and stops its collectors. */
    fun uninstall() {
        PowerPanelContract.uninstall(this)
        scope.cancel()
    }

    companion object {
        val OPTIONS get() = listOf(
            PerformanceOption(PanelIds.AUTO, str(R.string.auto), R.drawable.panel_ic_qs_performance),
            PerformanceOption(PanelIds.SAVER, str(R.string.battery_saver), R.drawable.panel_ic_normal_mode),
            PerformanceOption(PanelIds.BALANCED, str(R.string.balanced), R.drawable.panel_ic_performance_mode),
            PerformanceOption(PanelIds.MAX, str(R.string.max), R.drawable.panel_ic_height_performance_mode),
            PerformanceOption(PanelIds.CUSTOM, str(R.string.custom), 0),
        )

        /** Every fan mode the panel has. Its menu shows the ones picked in Power > Fan. */
        val FAN_OPTIONS get() = FanMode.PANEL_MENU.map { PerformanceOption(it.value, fanName(it), fanIcon(it)) }

        /** On the panel Custom is a slider for one speed, not a curve, so it has a name of its own. */
        fun fanName(mode: FanMode): String = if (mode == FanMode.CUSTOM) str(R.string.your_own_speed) else Banner.fanName(mode)

        private fun fanIcon(mode: FanMode): Int = when (mode) {
            FanMode.AUTO -> R.drawable.panel_ic_fan_smart_mode
            FanMode.PERFORMANCE -> R.drawable.panel_ic_fan_sport_mode
            FanMode.BALANCED -> R.drawable.panel_ic_fan_normal
            FanMode.QUIET -> R.drawable.panel_ic_fan_quiet_mode
            FanMode.CUSTOM -> R.drawable.panel_ic_fan_custom_mode
            FanMode.STOCK -> R.drawable.panel_ic_qs_fan_control
            FanMode.OFF -> R.drawable.panel_ic_ban_on_use
        }
    }
}
