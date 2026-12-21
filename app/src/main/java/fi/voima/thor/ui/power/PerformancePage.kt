package fi.voima.thor.ui.power

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.auto.FrameTarget
import fi.voima.thor.power.device.CpuPolicy
import fi.voima.thor.power.device.CustomGovernor
import fi.voima.thor.power.device.GpuTable
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.engine.Source
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.power.engine.Tuning
import fi.voima.thor.power.facade.Grant
import fi.voima.thor.power.facade.PowerCore
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.power.facade.PowerState
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.games.Banner
import fi.voima.thor.power.store.Priority
import fi.voima.thor.power.store.SavedSetup
import fi.voima.thor.ui.celsius
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.components.ChoiceChips
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.Metric
import fi.voima.thor.ui.components.NavRow
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.RowShape
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.Stepper
import fi.voima.thor.ui.components.TextInputRow
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.advanced
import fi.voima.thor.ui.focusOnReturn
import fi.voima.thor.ui.khzAsMhz
import fi.voima.thor.ui.mhz
import fi.voima.thor.ui.percent
import fi.voima.thor.ui.theme.Voima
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
        ToggleRow("Manage power", s.manage, if (s.manage) null else "Off: the Thor's own settings apply") { core.setManage(it) }
    }
    Attention(st)
    Section("Mode") {
        ChoiceChips(fi.voima.thor.ui.screens.shownModes(s.mode, advanced), s.mode, Banner::modeName) { core.setMode(it) }
        val held = st.source == Source.GAME || st.source == Source.STOCK
        fi.voima.thor.ui.screens.powerReason(s.manage, held, if (s.perGame) s.games.size else 0)?.let {
            Txt(it, style = VoimaType.Muted)
        }
        if (advanced) NavRow("Saved profiles", value = profilesSummary(s), modifier = Modifier.focusOnReturn(PROFILES)) { openProfiles() }
    }
    when (s.mode) {
        PowerMode.AUTO -> AutoSection(core, st, advanced)
        PowerMode.CUSTOM -> ClockLimitsSection(core, st, tables, sample)
        else -> Section("System") { ThorRefreshRow() }
    }
    LiveSection(st, sample)
    if (advanced) CpuGpuSection(st, tables, sample)
    ChargingSection()
    if (advanced) ShortcutsSection()
}

/** The Saved profiles row: how many there are, and the one Custom runs. */
internal fun profilesSummary(s: fi.voima.thor.power.store.PowerSettings): String {
    val inUse = s.setups.firstOrNull { it.id == s.selectedSetup && s.mode == PowerMode.CUSTOM }
    return when {
        inUse != null -> "${inUse.name} in use"
        s.setups.isEmpty() -> "None yet"
        s.setups.size == 1 -> "1 saved"
        else -> "${s.setups.size} saved"
    }
}

/** What keeps power from doing what the page says, each with the fix when there is one. */
@Composable
private fun Attention(st: PowerState) {
    val ctx = LocalContext.current
    val s = st.settings
    val lines = buildList<@Composable () -> Unit> {
        if (st.blocked == null && !st.grants.usageAccess) add {
            SettingRow("Allow usage access so per-game settings can tell which game is open", onClick = { ctx.openGrant(Grant.USAGE_ACCESS) }) {
                ActionPill("Allow")
            }
        }
        if (st.blocked == null && s.overlay && !st.grants.overlay) add {
            SettingRow("Allow display over other apps for the in-game overlay", onClick = { ctx.openGrant(Grant.OVERLAY) }) { ActionPill("Allow") }
        }
        (st.helper as? HelperStatus.NotRunning)?.takeIf { st.managing }?.let { add { Notice(it.message, Status.ERROR) } }
        st.problem?.takeIf { st.managing }?.let { add { Notice(it, Status.ERROR) } }
    }
    if (lines.isNotEmpty()) Section("Needs attention") { lines.forEach { it() } }
}

/** Four readings in one balanced row, so none wraps onto a line of its own. */
@Composable
private fun LiveSection(st: PowerState, sample: PowerSample) {
    Section("Now") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val w = Modifier.weight(1f)
            if (st.settings.mode == PowerMode.AUTO) {
                Metric("Target fps", st.frameTarget.fps.toString(), w)
            } else {
                Metric("CPU speed", sample.cpuMhz.values.maxOrNull()?.let(::mhz) ?: "-", w)
            }
            val (label, value) = drawTile(sample)
            Metric(label, value, w)
            Metric("CPU temp", sample.cpuC?.let(::celsius) ?: "-", w)
            Metric("GPU temp", sample.gpuC?.let(::celsius) ?: "-", w)
        }
    }
}

/** The battery tile: "Power draw" while discharging, "Charging" with the watts going in. */
internal fun drawTile(sample: PowerSample): Pair<String, String> {
    val w = sample.watts ?: return "Power draw" to "-"
    return (if (sample.charging) "Charging" else "Power draw") to watts(w)
}

// ---- Auto -----------------------------------------------------------------------------------------------------

@Composable
private fun AutoSection(core: PowerCore, st: PowerState, advanced: Boolean) {
    val s = st.settings
    Section("Auto") {
        // The rate decides which targets the screen can hold, so it sits right above them; switching it keeps the target.
        ThorRefreshRow()
        FrameTargetRow(st.offers, FrameTarget.resolve(s.frameShare, st.screenHz).running, frameGenNote(st)) { core.setFrameShare(it) }
        if (advanced) {
            ChoiceRow("Priority", null, Priority.entries, s.priority, ::priorityName) { core.setPriority(it) }
            ToggleRow("Park big cores", s.park, PARK_DETAIL) { core.setPark(it) }
        }
    }
}

/** "Target fps": the targets the screen can hold at its rate now; the running one is selected. [note] goes under it. */
@Composable
internal fun FrameTargetRow(
    offers: List<fi.voima.thor.power.auto.FrameOffer>,
    running: fi.voima.thor.power.store.FrameShare,
    note: String? = null,
    onPick: (fi.voima.thor.power.store.FrameShare) -> Unit,
) {
    if (offers.isEmpty()) return
    ChoiceRow("Target fps", note, offers, offers.firstOrNull { it.share == running }, { it.label }) { onPick(it.share) }
}

/** Why the target isn't capping the game now, when frame generation is the reason. */
internal fun frameGenNote(st: PowerState): String? =
    fi.voima.thor.power.auto.FrameGenText.PACES.takeIf { st.auto?.frameGenPaces == true }

/** What parking does, in plain words. */
internal const val PARK_DETAIL = "Turns the big core off while the game doesn't need it, to save battery."

internal fun priorityName(p: Priority): String = when (p) {
    Priority.EFFICIENT -> "Efficient"
    Priority.BALANCED -> "Balanced"
    Priority.SMOOTH -> "Smooth"
}

internal fun governorName(g: CustomGovernor): String = when (g) {
    CustomGovernor.PERFORMANCE -> "Performance"
    CustomGovernor.BALANCED -> "Balanced"
    CustomGovernor.POWER_SAVE -> "Power save"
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
    ChoiceRow("Refresh rate", null, listOf(60, 120), current, { "$it Hz" }) { refreshRate.requestRefreshRate(it.toFloat()) }
}

// ---- Custom ---------------------------------------------------------------------------------------------------

@Composable
private fun ClockLimitsSection(core: PowerCore, st: PowerState, tables: Tables?, sample: PowerSample) {
    val s = st.settings
    Section("Clock limits") {
        if (tables == null || tables.policies.isEmpty()) {
            Txt("The clock tables could not be read.", style = VoimaType.Muted)
        } else {
            val limits = s.customLimits
            tables.policies.forEach { p ->
                ClusterStepper(p, clusterName(p, tables.policies), limits.cpuKhz[p.id] ?: p.top, sample.cpuMhz[p.id]) {
                    core.setCustomCpu(p.id, it)
                }
            }
            tables.gpu?.let { g -> GpuStepper(g, limits.gpuKhz ?: g.khz(0), sample.gpuMhz) { core.setCustomGpu(it) } }
            Row { PrimaryButton(if (s.selectedSetup == null) "Apply limits" else "Apply these limits") { core.applyLimits() } }
        }
        ChoiceRow("CPU governor", null, CustomGovernor.entries, s.customGovernor, ::governorName) { core.setCustomGovernor(it) }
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
        nowMhz?.let { "Now ${mhz(it)}" },
        enabled = enabled && freqs.isNotEmpty(),
        onDec = { if (index > 0) onChange(freqs[index - 1]) },
        onInc = { if (index < freqs.lastIndex) onChange(freqs[index + 1]) },
    )
}

/** The GPU limit as a stepper over its real levels (level 0 is the fastest). */
@Composable
internal fun GpuStepper(gpu: GpuTable, khz: Int, nowMhz: Int?, onChange: (Int) -> Unit) {
    val level = gpu.level(khz)
    Stepper(
        "GPU",
        khzAsMhz(gpu.khz(level)),
        nowMhz?.let { "Now ${mhz(it)}" },
        onDec = { if (level < gpu.slowest) onChange(gpu.khz(level + 1)) },
        onInc = { if (level > 0) onChange(gpu.khz(level - 1)) },
    )
}

/** A cluster's name by its order among the clusters: small, mid, big. */
internal fun clusterName(policy: CpuPolicy, policies: List<CpuPolicy>): String {
    val sorted = policies.sortedBy { it.id }
    val i = sorted.indexOfFirst { it.id == policy.id }
    return when {
        sorted.size <= 1 || i < 0 -> "CPU"
        i == 0 -> "Small cores"
        i == sorted.lastIndex -> "Big cores"
        else -> "Mid cores"
    }
}

// ---- CPU and GPU ----------------------------------------------------------------------------------------------

@Composable
private fun CpuGpuSection(st: PowerState, tables: Tables?, sample: PowerSample) {
    val tuned = st.desired?.tuning as? Tuning.Tuned
    Section("CPU and GPU") {
        val policies = tables?.policies.orEmpty().sortedBy { it.id }
        policies.forEach { p ->
            val cap = tuned?.cpuKhz?.get(p.id)
            SettingRow(
                "${clusterName(p, policies)} ×${p.cpus.size}",
                cap?.takeIf { it < p.top }?.let { "Capped at ${percent(Math.round(it * 100f / p.top))}" },
            ) { Txt(sample.cpuMhz[p.id]?.let(::mhz) ?: "-", style = VoimaType.Metric) }
        }
        val gpu = tables?.gpu
        if (gpu != null || sample.gpuMhz != null) {
            val level = tuned?.gpuLevel
            SettingRow(
                "GPU",
                if (gpu != null && level != null && level > 0) "Capped at ${khzAsMhz(gpu.khz(level))}" else null,
            ) { Txt(sample.gpuMhz?.let(::mhz) ?: "-", style = VoimaType.Metric) }
        }
        if (policies.isEmpty() && gpu == null && sample.gpuMhz == null) Txt("The clocks could not be read.", style = VoimaType.Muted)
    }
}

// ---- Charging -------------------------------------------------------------------------------------------------

/** The charge limit, which also drives the panel's charge-limit tile. */
@Composable
private fun ChargingSection() {
    val ctx = LocalContext.current
    val limiter = remember { fi.voima.thor.power.charge.ChargeLimiter.get(ctx) }
    val cap by limiter.cap.collectAsStateWithLifecycle()
    val controls = remember { fi.voima.thor.panel.service.PanelRuntime.get(ctx).controls }
    val ctrl by controls.state.collectAsStateWithLifecycle()
    Section("Charging") {
        ChoiceRow(
            "Charge limit",
            detail = when {
                cap != fi.voima.thor.power.charge.ChargeCap.OFF ->
                    "At ${cap.label} the Thor stops charging and runs from the charger. Charging starts again " +
                        "at ${(cap.percent ?: 0) - fi.voima.thor.power.charge.ChargeCap.RESUME_BELOW}% or lower, or after you unplug."
                ctrl.chargeLimit80 -> "The Thor's own 80% limit is on. Choosing a limit here replaces it."
                else -> null
            },
            options = fi.voima.thor.power.charge.ChargeCap.entries,
            selected = cap,
            optionLabel = { it.label },
        ) { limiter.setCap(it) }
    }
}

// ---- Shortcuts ------------------------------------------------------------------------------------------------

/** Android's Quick Settings tile (not a panel tile): Add asks System UI to place it; "Added" once it is there. */
@Composable
private fun ShortcutsSection() {
    val ctx = LocalContext.current
    var added by remember { mutableStateOf(VoimaPower.tileAdded(ctx)) }
    Section("Shortcuts") {
        SettingRow(
            "Quick Settings tile",
            if (added) "Added" else "Tap cycles the mode, long press opens Power",
            onClick = {
                if (!added) VoimaPower.requestTile(ctx) { ok ->
                    added = ok
                    if (!ok) ctx.toast("The tile was not added")
                }
            },
        ) { if (!added) ActionPill("Add") }
    }
}
