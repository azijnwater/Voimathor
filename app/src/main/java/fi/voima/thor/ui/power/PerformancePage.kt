package fi.voima.thor.ui.power

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Balance
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Power
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerticalAlignTop
import androidx.compose.material.icons.rounded.ViewInAr
import fi.voima.thor.core.LocalLanguage
import fi.voima.thor.R
import fi.voima.thor.core.plural
import fi.voima.thor.core.str
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Add
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.power.auto.FrameTarget
import fi.voima.thor.power.device.CpuPolicy
import fi.voima.thor.power.device.CustomGovernor
import fi.voima.thor.power.device.GpuTable
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.engine.Source
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.power.engine.Tuning
import fi.voima.thor.power.facade.Blocked
import fi.voima.thor.power.facade.Grant
import fi.voima.thor.power.facade.PowerCore
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.power.facade.PowerState
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.games.Banner
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.store.Priority
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.ui.EnglishLines
import fi.voima.thor.ui.LocalNav
import fi.voima.thor.ui.celsius
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.screens.underclockName
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.FocusStrip
import fi.voima.thor.ui.components.Metric
import fi.voima.thor.ui.components.CheckChip
import fi.voima.thor.ui.components.NavRow
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.SliderRow
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.Stepper
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.advanced
import fi.voima.thor.ui.focusOnReturn
import fi.voima.thor.ui.khzAsMhz
import fi.voima.thor.ui.mhz
import fi.voima.thor.ui.percent
import fi.voima.thor.ui.theme.VoimaType
import fi.voima.thor.ui.watts

/**
 * The Performance tab: Manage power, then the mode with what decides it and the way to saved profiles, the mode's
 * own rows, what runs now and the clocks.
 */
@Composable
internal fun PerformancePage(core: PowerCore, st: PowerState, openProfiles: () -> Unit) {
    val ctx = LocalContext.current
    val sample by remember { VoimaPower.sample(ctx) }.collectAsStateWithLifecycle()
    val s = st.settings
    val tables = rememberTables(st)
    val advanced = advanced()
    Section("") {
        ToggleRow(str(R.string.manage_power), s.manage, if (s.manage) null else str(R.string.off_the_thors_own_settings_apply), icon = Icons.Rounded.Bolt) { core.setManage(it) }
    }
    Attention(core, st)
    Section(str(R.string.mode)) {
        fi.voima.thor.ui.screens.ModePicker(s, advanced) { core.setMode(it) }
        val held = st.source == Source.GAME || st.source == Source.STOCK
        fi.voima.thor.ui.screens.powerReason(s.manage, held, if (s.perGame) s.games.size else 0)?.let {
            Txt(it, style = VoimaType.Muted)
        }
        if (advanced) NavRow(str(R.string.saved_profiles), value = profilesSummary(s), modifier = Modifier.focusOnReturn(PROFILES), icon = Icons.Rounded.Bookmarks) { openProfiles() }
    }
    when (s.mode) {
        PowerMode.AUTO -> AutoSection(core, st, advanced)
        PowerMode.CUSTOM -> ClockLimitsSection(core, st, tables, sample)
        else -> Section(str(R.string.system)) { ThorRefreshRow() }
    }
    if (s.usesMax) MaxSection(core, s.maxGpuTop)
    LiveSection(st, sample)
    ModesOnPanel(core, st)
    if (advanced) CpuGpuSection(st, tables, sample)
    ChargingSection()
    if (advanced) QuickSettingsSection()
}

/** Only for who uses Max, so the warning stands next to the one switch it is about. */
@Composable
internal fun MaxSection(core: PowerCore, gpuTop: Boolean) {
    Section(str(R.string.max)) {
        ToggleRow(str(R.string.gpu_at_680_mhz), gpuTop, str(R.string.gpu_at_680_mhz_warning), icon = Icons.Rounded.Thermostat) { core.setMaxGpuTop(it) }
    }
}

/** Which modes the bottom panel offers, and with it the quick menu and the picker above. At least one stays, and the one in use always shows. */
@Composable
internal fun ModesOnPanel(core: PowerCore, st: PowerState) {
    Section(str(R.string.modes_on_the_bottom_panel)) {
        // Kept from the search, which means the Mode section above.
        CompositionLocalProvider(LocalNav provides null) {
            ShownModesRow(core, st, str(R.string.mode), Icons.Rounded.Bolt, PowerMode.PLAIN.toList(), Banner::modeName)
        }
        ShownModesRow(core, st, str(R.string.underclock), Icons.Rounded.Speed, PowerMode.UNDERCLOCKS, ::underclockName)
    }
}

/** A chip keeps its width when it goes on or off, so the others stay where they are. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShownModesRow(core: PowerCore, st: PowerState, title: String, icon: ImageVector, modes: List<PowerMode>, name: (PowerMode) -> String) {
    val shown = st.settings.modesShown
    SettingRow(title, icon = icon) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            modes.forEach { mode ->
                val on = mode in shown
                CheckChip(name(mode), on, if (on) Icons.Rounded.Check else Icons.Rounded.Add) {
                    core.setModesShown(if (on) (shown - mode).ifEmpty { shown } else shown + mode)
                }
            }
        }
    }
}

/** The Saved profiles row: how many there are, and the one Custom runs. */
internal fun profilesSummary(s: fi.voima.thor.power.store.PowerSettings): String {
    val inUse = s.setups.firstOrNull { it.id == s.selectedSetup && s.mode == PowerMode.CUSTOM }
    return when {
        inUse != null -> str(R.string.x_in_use, inUse.name)
        s.setups.isEmpty() -> str(R.string.none_yet)
        else -> plural(R.plurals.profiles_saved, s.setups.size)
    }
}

/** What keeps power from doing what the page says, each with the fix when there is one. */
@Composable
private fun Attention(core: PowerCore, st: PowerState) {
    val ctx = LocalContext.current
    val s = st.settings
    val lines = buildList<@Composable () -> Unit> {
        if (st.blocked == null && !st.grants.usageAccess) add {
            SettingRow(str(R.string.allow_usage_access_so_per_game_settings_can), onClick = { ctx.openGrant(Grant.USAGE_ACCESS) }, icon = Icons.Rounded.QueryStats) {
                ActionPill(str(R.string.allow))
            }
        }
        if (st.blocked == null && s.overlay && !st.grants.overlay) add {
            SettingRow(str(R.string.allow_display_over_other_apps_for_the_in), onClick = { ctx.openGrant(Grant.OVERLAY) }, icon = Icons.Rounded.Layers) { ActionPill(str(R.string.allow)) }
        }
        val down = (st.helper as? HelperStatus.NotRunning)?.takeIf { st.managing }
        if (down != null) add {
            SettingRow(str(R.string.the_root_helper_is_not_running), onClick = core::retryHelper, icon = Icons.Rounded.Refresh) { ActionPill(str(R.string.try_again)) }
        }
        if (st.managing && st.gpuTaker != null) add { Notice(str(R.string.droiddeck_controls_the_gpu)) }
        // The engine reports the helper as its problem too.
        st.problem?.takeIf { st.managing && it != down?.message }?.let {
            add { Notice(remember(it, LocalLanguage.current) { EnglishLines(R.array.power_problems).of(it) }, Status.ERROR) }
        }
    }
    if (lines.isNotEmpty()) Section(str(R.string.needs_attention)) { lines.forEach { it() } }
}

/** Four readings in one balanced row, so none wraps onto a line of its own. */
@Composable
internal fun LiveSection(st: PowerState, sample: PowerSample) {
    Section(str(R.string.now)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val w = Modifier.weight(1f)
            if (st.settings.mode == PowerMode.AUTO && st.blocked != Blocked.LITE) {
                Metric(str(R.string.target_fps), st.frameTarget.fps.toString(), Icons.Rounded.Speed, w)
            } else {
                Metric(str(R.string.cpu_speed), sample.cpuMhz.values.maxOrNull()?.let(::mhz) ?: "-", Icons.Rounded.Memory, w)
            }
            val (label, value) = drawTile(sample)
            Metric(label, value, Icons.Rounded.Bolt, w)
            Metric(str(R.string.cpu_temp), sample.shownCpuC?.let(::celsius) ?: "-", Icons.Rounded.Thermostat, w)
            Metric(str(R.string.gpu_temp), sample.gpuC?.let(::celsius) ?: "-", Icons.Rounded.Thermostat, w)
        }
    }
}

/** The battery tile: "Power draw" while discharging, "Charging" with the watts going in. */
internal fun drawTile(sample: PowerSample): Pair<String, String> {
    val w = sample.watts ?: return str(R.string.power_draw) to "-"
    return (if (sample.charging) str(R.string.charging_2) else str(R.string.power_draw)) to watts(w)
}

// ---- Auto -----------------------------------------------------------------------------------------------------

@Composable
private fun AutoSection(core: PowerCore, st: PowerState, advanced: Boolean) {
    val s = st.settings
    Section(str(R.string.auto)) {
        // The rate decides which targets the screen can hold, so it sits right above them; switching it keeps the target.
        ThorRefreshRow()
        FrameTargetRow(st.offers, FrameTarget.resolve(s.frameShare, st.screenHz).running, frameGenNote(st)) { core.setFrameShare(it) }
        if (advanced) {
            ChoiceRow(str(R.string.priority), null, Priority.entries, s.priority, ::priorityName, icon = Icons.Rounded.Balance) { core.setPriority(it) }
            ToggleRow(str(R.string.park_big_cores), s.park, PARK_DETAIL, icon = Icons.Rounded.Memory) { core.setPark(it) }
        }
        if (advanced || s.wattLimit != 0) WattLimitRow(s.wattLimit) { core.setWattLimit(it) }
    }
}

/** Off stands above the highest limit, so moving left always means fewer watts. */
@Composable
private fun WattLimitRow(watts: Int, onChange: (Int) -> Unit) {
    val off = PowerSettings.WATT_LIMITS.last + 1
    fun limit(position: Int) = if (position == off) 0 else position
    var limit by rememberDebounced(watts, commit = onChange)
    SliderRow(
        str(R.string.power_limit), if (limit == 0) off else limit, PowerSettings.WATT_LIMITS.first..off, step = 1,
        valueText = { wattLimitName(limit(it)) }, detail = wattLimitDetail(limit), icon = Icons.Rounded.VerticalAlignTop,
    ) { limit = limit(it) }
}

internal fun wattLimitName(watts: Int): String = if (watts == 0) str(R.string.off) else "$watts W"

/** Only while a limit is set: without this line the title promises more than Auto can keep. */
internal fun wattLimitDetail(watts: Int): String? = if (watts == 0) null else str(R.string.not_while_charging_some_games_can_still)

/** "Target fps": the targets the screen can hold at its rate now; the running one is selected. [note] goes under it. */
@Composable
internal fun FrameTargetRow(
    offers: List<fi.voima.thor.power.auto.FrameOffer>,
    running: fi.voima.thor.power.store.FrameShare,
    note: String? = null,
    onPick: (fi.voima.thor.power.store.FrameShare) -> Unit,
) {
    if (offers.isEmpty()) return
    ChoiceRow(str(R.string.target_fps), note, offers.reversed(), offers.firstOrNull { it.share == running }, { it.label }, icon = Icons.Rounded.Speed) { onPick(it.share) }
}

/** What the target does now, when frame generation makes that something else than usual. */
internal fun frameGenNote(st: PowerState): String? = fi.voima.thor.power.auto.FrameGenText.note(st.auto)

/** What parking does, in plain words. */
internal val PARK_DETAIL: String get() = str(R.string.turns_the_big_core_off_while_the_game)

internal fun priorityName(p: Priority): String = when (p) {
    Priority.EFFICIENT -> str(R.string.efficient)
    Priority.BALANCED -> str(R.string.balanced)
    Priority.SMOOTH -> str(R.string.smooth)
}

internal fun governorName(g: CustomGovernor): String = when (g) {
    CustomGovernor.PERFORMANCE -> str(R.string.performance)
    CustomGovernor.BALANCED -> str(R.string.balanced)
    CustomGovernor.POWER_SAVE -> str(R.string.power_save)
}

/**
 * The Thor's refresh rate: one device-wide setting, the same as the panel's 60/120 tile, written through the panel's
 * 220 ms deferred write (which avoids a firmware display-lock deadlock). Auto's frame target follows it.
 */
@Composable
private fun ThorRefreshRow() {
    val ctx = LocalContext.current
    val refreshRate = remember { fi.voima.thor.panel.service.PanelRuntime.get(ctx).refreshRate }
    val current by refreshRate.currentRefreshRateHz.collectAsStateWithLifecycle()
    ChoiceRow(str(R.string.refresh_rate_2), null, listOf(60, 120), current, { "$it Hz" }, icon = Icons.Rounded.MonitorHeart) { refreshRate.requestRefreshRate(it.toFloat()) }
}

// ---- Custom ---------------------------------------------------------------------------------------------------

@Composable
private fun ClockLimitsSection(core: PowerCore, st: PowerState, tables: Tables?, sample: PowerSample) {
    val s = st.settings
    Section(str(R.string.clock_limits)) {
        if (tables == null || tables.policies.isEmpty()) {
            Txt(str(R.string.the_clock_tables_could_not_be_read), style = VoimaType.Muted)
        } else {
            val limits = s.customLimits
            tables.policies.forEach { p ->
                ClusterStepper(p, clusterName(p, tables.policies), limits.cpuKhz[p.id] ?: p.top, sample.cpuMhz[p.id]) {
                    core.setCustomCpu(p.id, it)
                }
            }
            tables.gpu?.let { g -> GpuStepper(g, limits.gpuKhz ?: g.khz(0), sample.gpuMhz) { core.setCustomGpu(it) } }
            FocusStrip { Row { PrimaryButton(if (s.selectedSetup == null) str(R.string.apply_limits) else str(R.string.apply_these_limits)) { core.applyLimits() } } }
        }
        ChoiceRow(str(R.string.cpu_governor), null, CustomGovernor.entries, s.customGovernor, ::governorName, icon = Icons.Rounded.Tune) { core.setCustomGovernor(it) }
        ThorRefreshRow()
    }
}

/** One cluster's limit as a stepper over its real frequency table. */
@Composable
internal fun ClusterStepper(policy: CpuPolicy, name: String, khz: Int, nowMhz: Int?, enabled: Boolean = true, onChange: (Int) -> Unit) {
    val freqs = policy.freqsKhz
    val index = freqs.indexOf(policy.nearest(khz))
    Stepper(
        name,
        khzAsMhz(policy.nearest(khz)),
        nowMhz?.let { str(R.string.now_x_2, mhz(it)) },
        enabled = enabled && freqs.isNotEmpty(),
        onDec = { if (index > 0) onChange(freqs[index - 1]) },
        onInc = { if (index < freqs.lastIndex) onChange(freqs[index + 1]) },
        icon = Icons.Rounded.Memory,
    )
}

/** The GPU limit as a stepper over its real levels (level 0 is the fastest). */
@Composable
internal fun GpuStepper(gpu: GpuTable, khz: Int, nowMhz: Int?, onChange: (Int) -> Unit) {
    val level = gpu.level(khz)
    Stepper(
        "GPU",
        khzAsMhz(gpu.khz(level)),
        nowMhz?.let { str(R.string.now_x_2, mhz(it)) },
        onDec = { if (level < gpu.slowest) onChange(gpu.khz(level + 1)) },
        onInc = { if (level > 0) onChange(gpu.khz(level - 1)) },
        icon = Icons.Rounded.ViewInAr,
    )
}

/** A cluster's name by its order among the clusters: small, mid, big. */
internal fun clusterName(policy: CpuPolicy, policies: List<CpuPolicy>): String {
    val sorted = policies.sortedBy { it.id }
    val i = sorted.indexOfFirst { it.id == policy.id }
    return when {
        sorted.size <= 1 || i < 0 -> "CPU"
        i == 0 -> str(R.string.small_cores)
        i == sorted.lastIndex -> str(R.string.big_cores)
        else -> str(R.string.mid_cores)
    }
}

// ---- CPU and GPU ----------------------------------------------------------------------------------------------

@Composable
private fun CpuGpuSection(st: PowerState, tables: Tables?, sample: PowerSample) {
    val tuned = st.desired?.tuning as? Tuning.Tuned
    Section(str(R.string.cpu_and_gpu)) {
        val policies = tables?.policies.orEmpty().sortedBy { it.id }
        policies.forEach { p ->
            val cap = tuned?.cpuKhz?.get(p.id)
            SettingRow(
                "${clusterName(p, policies)} ×${p.cpus.size}",
                cap?.takeIf { it < p.top }?.let { str(R.string.capped_at_x, percent(Math.round(it * 100f / p.top))) },
                icon = Icons.Rounded.Memory,
            ) { Txt(sample.cpuMhz[p.id]?.let(::mhz) ?: "-", style = VoimaType.Metric) }
        }
        val gpu = tables?.gpu
        if (gpu != null || sample.gpuMhz != null) {
            val level = tuned?.gpuLevel
            SettingRow(
                "GPU",
                if (gpu != null && level != null && level > 0) str(R.string.capped_at_x, khzAsMhz(gpu.khz(level))) else null,
                icon = Icons.Rounded.ViewInAr,
            ) { Txt(sample.gpuMhz?.let(::mhz) ?: "-", style = VoimaType.Metric) }
        }
        if (policies.isEmpty() && gpu == null && sample.gpuMhz == null) Txt(str(R.string.the_clocks_could_not_be_read), style = VoimaType.Muted)
    }
}

// ---- Charging -------------------------------------------------------------------------------------------------

internal val NO_CHARGE_LIMIT: String get() = str(R.string.a_charge_limit_isnt_available_voimathor)

/** The charge limit and Direct Power Supply, which are tiles on the panel too. */
@Composable
internal fun ChargingSection() {
    val ctx = LocalContext.current
    val limiter = remember { fi.voima.thor.power.charge.ChargeLimiter.get(ctx) }
    val cap by limiter.cap.collectAsStateWithLifecycle()
    val runtime = remember { fi.voima.thor.panel.service.PanelRuntime.get(ctx) }
    val ctrl by runtime.thorSettings.collectAsStateWithLifecycle(runtime.controls.state.value)
    val sleep by remember { VoimaSleep.settings(ctx) }.collectAsStateWithLifecycle()
    val limited = cap != fi.voima.thor.power.charge.ChargeCap.OFF
    Section(str(R.string.charging_2)) {
        if (!limiter.supported) {
            Txt(NO_CHARGE_LIMIT, Modifier.padding(vertical = 12.dp), style = VoimaType.Muted)
            return@Section
        }
        ChoiceRow(
            str(R.string.charge_limit_2),
            detail = when {
                limited ->
                    str(R.string.at_x_the_thor_stops_charging_and_runs_from, cap.label, (cap.percent ?: 0) - fi.voima.thor.power.charge.ChargeCap.RESUME_BELOW)
                ctrl.chargeLimit80 -> str(R.string.the_thors_own_80_limit_is_on_choosing_a)
                else -> null
            },
            options = fi.voima.thor.power.charge.ChargeCap.entries,
            selected = cap,
            optionLabel = { it.label },
            icon = Icons.Rounded.BatteryChargingFull,
        ) { limiter.setCap(it) }
        ToggleRow(
            str(R.string.direct_power_supply),
            ctrl.chargingSeparation,
            listOfNotNull(
                str(if (limited) R.string.direct_power_with_a_charge_limit else R.string.direct_power_runs_from_the_charger),
                if (!sleep.enabled || !sleep.lidCharge) null
                else str(if (limited) R.string.direct_power_off_with_the_lid_below_the_limit else R.string.direct_power_off_with_the_lid),
            ).joinToString("\n"),
            icon = Icons.Rounded.Power,
        ) { runtime.pressTile(PanelTile.CHARGING_SEPARATION) }
    }
}

// ---- Quick Settings ------------------------------------------------------------------------------------------------

/** Android's Quick Settings tile (not a panel tile): Add asks System UI to place it; "Added" once it is there. */
@Composable
private fun QuickSettingsSection() {
    val ctx = LocalContext.current
    var added by remember { mutableStateOf(VoimaPower.tileAdded(ctx)) }
    Section("") {
        SettingRow(
            str(R.string.quick_settings_tile),
            if (added) str(R.string.added) else str(R.string.tap_cycles_the_mode_long_press_opens_power),
            onClick = {
                if (!added) VoimaPower.requestTile(ctx) { ok ->
                    added = ok
                    if (!ok) ctx.toast(str(R.string.the_tile_was_not_added))
                }
            },
            icon = Icons.Rounded.TouchApp,
        ) { if (!added) ActionPill(str(R.string.add)) }
    }
}
