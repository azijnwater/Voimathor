package fi.voima.thor.power.facade

import fi.voima.thor.core.Words
import fi.voima.thor.core.str
import fi.voima.thor.R
import fi.voima.thor.panel.host.PerformanceOption
import fi.voima.thor.panel.host.PanelGameScope
import fi.voima.thor.panel.host.PowerPanelContract
import fi.voima.thor.panel.host.PowerPanelDelegate
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.games.Banner
import fi.voima.thor.power.overlay.PowerOverlays
import fi.voima.thor.power.overlay.PowerWrite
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
    const val SMALL = 5
    const val MEDIUM = 6
    const val LARGE = 7
    /** Stock has no panel option, so the panel shows none picked. */
    const val NONE = -1

    fun modeId(mode: PowerMode): Int = when (mode) {
        PowerMode.AUTO -> AUTO
        PowerMode.MAX -> MAX
        PowerMode.BALANCED -> BALANCED
        PowerMode.BATTERY_SAVER -> SAVER
        PowerMode.UNDERCLOCK_SMALL -> SMALL
        PowerMode.UNDERCLOCK_MEDIUM -> MEDIUM
        PowerMode.UNDERCLOCK_LARGE -> LARGE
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
        SMALL -> PowerMode.UNDERCLOCK_SMALL
        MEDIUM -> PowerMode.UNDERCLOCK_MEDIUM
        LARGE -> PowerMode.UNDERCLOCK_LARGE
        CUSTOM -> PowerMode.CUSTOM
        else -> null
    }

    /** The store's fan mode, or the vendor's `fan_mode` while power doesn't manage the fan (Auto when unknown). */
    fun fanId(s: PowerSettings, game: String?, vendor: Int?): Int = QuickMenu.scopedFan(s, game)?.value ?: vendor ?: FanMode.AUTO.value

    fun fanMode(id: Int): FanMode? = FanMode.of(id)
}

/**
 * The bottom-screen panel's Performance and Fan controls, over the facade. With a game in front they show what counts for that
 * game and change only that game ([QuickMenu]).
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

    override val fanMode: StateFlow<Int> = combine(core.state, vendorFan) { st, v -> PanelIds.fanId(st.settings, st.game, v) }
        .stateIn(scope, SharingStarted.Eagerly, PanelIds.fanId(core.state.value.settings, core.state.value.game, null))

    override val fanSpeed: StateFlow<Int> = core.state.map(::fanSpeed)
        .stateIn(scope, SharingStarted.Eagerly, fanSpeed(core.state.value))

    override val gameScope: StateFlow<PanelGameScope?> = combine(core.state, Words.language) { st, _ -> gameScope(st) }
        .stateIn(scope, SharingStarted.Eagerly, gameScope(core.state.value))

    override val fanCurveActive: StateFlow<Boolean> = core.state.map { st ->
        QuickMenu.scopedFan(st.settings, st.game) == FanMode.CUSTOM && QuickMenu.scopedFanSpeed(st.settings, st.game) == null
    }.stateIn(scope, SharingStarted.Eagerly, false)

    override val performanceOptions: List<PerformanceOption> get() = performanceOptionsFlow.value

    override val performanceOptionsFlow: StateFlow<List<PerformanceOption>> = combine(core.state, Words.language) { st, _ ->
        val visible = visiblePowerModes(st.settings, st.game).mapTo(mutableSetOf(), PanelIds::modeId)
        OPTIONS.filter { it.id in visible }
    }.stateIn(
        scope, SharingStarted.Eagerly,
        OPTIONS.filter { it.id in visiblePowerModes(core.state.value.settings, core.state.value.game).mapTo(mutableSetOf(), PanelIds::modeId) },
    )

    override val fanOptions: List<PerformanceOption> get() = fanOptionsFlow.value

    override val fanOptionsFlow: StateFlow<List<PerformanceOption>> = combine(core.state, Words.language) { st, _ ->
        visibleFanModes(st.settings, st.game).map { PerformanceOption(it.value, fanName(it), fanIcon(it)) }
    }.stateIn(scope, SharingStarted.Eagerly, visibleFanModes(core.state.value.settings, core.state.value.game).map { PerformanceOption(it.value, fanName(it), fanIcon(it)) })

    override fun setPerformanceMode(mode: Int) {
        if (mode == PanelGameScope.GENERAL) return write { s, game -> QuickMenu.modeWrites(s, game, null) }
        val m = PanelIds.mode(mode) ?: return
        write { s, game -> QuickMenu.modeWrites(s, game, m) }
    }

    /** The panel shows Custom with its speed slider, so picking Custom there runs the slider's speed, not the curve. */
    override fun setFanMode(mode: Int) {
        if (mode == PanelGameScope.GENERAL) return write { s, game -> QuickMenu.fanWrites(s, game, null) }
        when (val m = PanelIds.fanMode(mode)) {
            null -> Unit
            FanMode.CUSTOM -> setCustomFanSpeed(fanSpeed(core.state.value), temporary = false)
            else -> write { s, game -> QuickMenu.fanWrites(s, game, m) }
        }
    }

    override fun setCustomFanSpeed(speed: Int, temporary: Boolean) {
        if (speed <= 0) {
            if (!temporary) write { s, game -> QuickMenu.fanWrites(s, game, FanMode.OFF) }
            return
        }
        write { s, game -> QuickMenu.fanSpeedWrites(s, game, speed, save = !temporary) }
    }

    private fun write(writes: (PowerSettings, String?) -> List<PowerWrite>) {
        val st = core.state.value
        writes(st.settings, st.game).forEach(PowerOverlays.writesTo(core)::apply)
    }

    private fun modeId(st: PowerState): Int = PanelIds.modeId(QuickMenu.scopedMode(st.settings, st.game))

    /** The slider's speed, also while another mode runs. */
    private fun fanSpeed(st: PowerState): Int = QuickMenu.own(st.settings, st.game)?.fanSpeed ?: st.settings.fanSlider

    private fun gameScope(st: PowerState): PanelGameScope? {
        if (st.game == null || !st.settings.perGame) return null
        val s = st.settings
        val own = QuickMenu.own(s, st.game)
        fun general(name: String, icon: Int) = PerformanceOption(PanelGameScope.GENERAL, QuickMenu.useGlobal(name), icon)
        val fan = s.fanMode
        val fanLabel = if (fan == FanMode.CUSTOM) (if (s.fanSliderOn) fanName(fan) else str(R.string.custom_curve)) else QuickMenu.globalFanName(s)
        return PanelGameScope(
            generalMode = general(Banner.modeName(s.mode), OPTIONS.first { o -> o.id == PanelIds.modeId(s.mode) }.iconRes),
            generalFan = general(fanLabel, fanIcon(fan ?: FanMode.STOCK)),
            modeUsesGlobal = own?.mode == null,
            fanUsesGlobal = own?.fan == null,
        )
    }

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
            PerformanceOption(PanelIds.SMALL, Banner.modeName(PowerMode.UNDERCLOCK_SMALL), R.drawable.panel_ic_normal_mode),
            PerformanceOption(PanelIds.MEDIUM, Banner.modeName(PowerMode.UNDERCLOCK_MEDIUM), R.drawable.panel_ic_normal_mode),
            PerformanceOption(PanelIds.LARGE, Banner.modeName(PowerMode.UNDERCLOCK_LARGE), R.drawable.panel_ic_normal_mode),
            PerformanceOption(PanelIds.CUSTOM, str(R.string.custom), 0),
        )

        /** Power modes shown on the panel for [s] and [game]: Custom only once limits/profiles are set or active. */
        fun visiblePowerModes(s: PowerSettings, game: String?): List<PowerMode> {
            val active = QuickMenu.scopedMode(s, game)
            val showCustom = s.hasCustomPower || active == GameMode.Of(PowerMode.CUSTOM) || active is GameMode.Setup
            return s.offeredModes((active as? GameMode.Of)?.mode, showCustom)
        }

        /** Every fan mode the panel has. Its menu shows the ones picked in Power > Fan. */
        val FAN_OPTIONS get() = FanMode.PANEL_MENU.map { PerformanceOption(it.value, fanName(it), fanIcon(it)) }

        /** Fan modes shown on the panel for [s] and [game]: Custom once used, Thor's own when enabled or in effect. */
        fun visibleFanModes(s: PowerSettings, game: String?): List<FanMode> {
            val active = QuickMenu.scopedFan(s, game)
            return FanMode.PANEL_MENU.filter { mode ->
                when (mode) {
                    FanMode.CUSTOM -> s.hasCustomFan || active == FanMode.CUSTOM
                    FanMode.STOCK -> s.showThorsOwnFan || active == null || active == FanMode.STOCK
                    else -> true
                }
            }
        }

        fun fanName(mode: FanMode): String = Banner.fanName(mode)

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
