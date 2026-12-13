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
import fi.voima.thor.power.auto.FrameTarget
import fi.voima.thor.power.device.CpuPolicy
import fi.voima.thor.power.device.CustomGovernor
import fi.voima.thor.power.device.GpuTable
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.power.engine.Tuning
import fi.voima.thor.power.facade.Grant
import fi.voima.thor.power.facade.PowerCore
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.power.facade.PowerState
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.games.Banner
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.store.Priority
import fi.voima.thor.power.store.SavedSetup
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.components.ChoiceChips
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.Metric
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
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType

private const val NEW_SETUP = "__new_setup__"

/** The Performance tab: Manage power, what runs now, the mode and its own rows, and the clocks. */
@Composable
internal fun PerformancePage(core: PowerCore, st: PowerState, sample: PowerSample) {
    val s = st.settings
    val tables = rememberTables(st)
    Section("") {
        ToggleRow("Manage power", s.manage, if (s.manage) null else "Off: the Thor's own settings apply") { core.setManage(it) }
    }
    Attention(st)
    LiveSection(st, sample)
    Section("Mode") { ChoiceChips(PowerMode.entries, s.mode, Banner::modeName) { core.setMode(it) } }
    when (s.mode) {
        PowerMode.AUTO -> AutoSection(core, st)
        PowerMode.CUSTOM -> {
            ClockLimitsSection(core, st, tables, sample)
            SavedSetupsSection(core, st, tables)
        }
        else -> Section("System") { ThorRefreshRow() }
    }
    CpuGpuSection(st, tables, sample)
    ShortcutsSection()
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LiveSection(st: PowerState, sample: PowerSample) {
    Section("Now") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val w = Modifier.width(150.dp)
            if (st.settings.mode == PowerMode.AUTO) {
                Metric("Target fps", st.frameTarget.fps.toString(), w)
            } else {
                Metric("CPU speed", sample.cpuMhz.values.maxOrNull()?.let { "${fmt1(it / 1000.0)} GHz" } ?: "-", w)
            }
            val (label, value) = drawTile(sample)
            Metric(label, value, w)
            Metric("CPU temp", sample.cpuC?.let { "$it °C" } ?: "-", w)
            Metric("GPU temp", sample.gpuC?.let { "$it °C" } ?: "-", w)
        }
    }
}

/** The battery tile: "Power draw" while discharging, "Charging" with the watts going in. */
internal fun drawTile(sample: PowerSample): Pair<String, String> {
    val w = sample.watts ?: return "Power draw" to "-"
    return (if (sample.charging) "Charging" else "Power draw") to "${fmt1(w)} W"
}

// ---- Auto -----------------------------------------------------------------------------------------------------

@Composable
private fun AutoSection(core: PowerCore, st: PowerState) {
    val s = st.settings
    Section("Auto") {
        // The frame target is a share of the refresh rate, so the Thor's rate sits right above it.
        ThorRefreshRow()
        FrameTargetRow(st.offers, FrameTarget.resolve(s.frameShare, st.screenHz).running) { core.setFrameShare(it) }
        ChoiceRow("Priority", null, Priority.entries, s.priority, ::priorityName) { core.setPriority(it) }
        ToggleRow("Park big cores", s.park) { core.setPark(it) }
    }
}

/** "Target fps": the shares offered at the screen's rate now, each with its fps; the running one is selected. */
@Composable
internal fun FrameTargetRow(
    offers: List<fi.voima.thor.power.auto.FrameOffer>,
    running: fi.voima.thor.power.store.FrameShare,
    onPick: (fi.voima.thor.power.store.FrameShare) -> Unit,
) {
    if (offers.isEmpty()) return
    ChoiceRow("Target fps", null, offers, offers.firstOrNull { it.share == running }, { it.label }) { onPick(it.share) }
}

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
private fun ClusterStepper(policy: CpuPolicy, name: String, khz: Int, nowMhz: Int?, enabled: Boolean = true, onChange: (Int) -> Unit) {
    val freqs = policy.freqsKhz
    val index = freqs.indexOf(policy.nearest(khz))
    Stepper(
        name,
        freq(policy.nearest(khz)),
        nowMhz?.let { "Now ${freq(it * 1000)}" },
        enabled = enabled && freqs.isNotEmpty(),
        onDec = { if (index > 0) onChange(freqs[index - 1]) },
        onInc = { if (index < freqs.lastIndex) onChange(freqs[index + 1]) },
    )
}

/** The GPU limit as a stepper over its real levels (level 0 is the fastest). */
@Composable
private fun GpuStepper(gpu: GpuTable, khz: Int, nowMhz: Int?, onChange: (Int) -> Unit) {
    val level = gpu.level(khz)
    Stepper(
        "GPU",
        freq(gpu.khz(level)),
        nowMhz?.let { "Now $it MHz" },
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

// ---- Saved setups ---------------------------------------------------------------------------------------------

@Composable
private fun SavedSetupsSection(core: PowerCore, st: PowerState, tables: Tables?) {
    val s = st.settings
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val id = editing
    if (id != null && tables != null) {
        val setup = s.setups.firstOrNull { it.id == id }
        SetupEditor(
            tables = tables,
            setup = setup,
            initial = setup?.limits ?: s.customLimits,
            onDone = { editing = null },
            onSave = { name, limits ->
                if (setup == null) core.createSetup(name, limits)
                else core.updateSetup(setup.copy(name = name, cpuKhz = limits.cpuKhz, gpuKhz = limits.gpuKhz))
                editing = null
            },
            onDelete = {
                setup?.let { core.deleteSetup(it.id) }
                editing = null
            },
        )
        return
    }
    Section("Saved setups") {
        s.setups.forEach { setup ->
            val selected = setup.id == s.selectedSetup
            SetupRow(
                name = setup.name,
                detail = tables?.let { limitsPreview(setup.limits, it) } ?: "",
                selected = selected,
                onSelect = { if (selected) core.selectSetup(null) else core.applySetup(setup.id) },
                onEdit = { editing = setup.id },
            )
        }
        if (s.setups.isEmpty()) Txt("No saved setups yet.", style = VoimaType.Muted)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("New setup") { if (tables != null) editing = NEW_SETUP }
        }
    }
}

@Composable
private fun SetupRow(name: String, detail: String, selected: Boolean, onSelect: () -> Unit, onEdit: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).background(Voima.Raised, RowShape).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Txt(name, style = if (selected) VoimaType.BodyStrong.copy(color = Voima.Accent) else VoimaType.Body, maxLines = 1)
            if (detail.isNotEmpty()) Txt(detail, style = VoimaType.Muted, maxLines = 1)
        }
        Spacer(Modifier.width(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallButton(if (selected) "Selected" else "Select", onClick = onSelect)
            SmallButton("Edit", onClick = onEdit)
        }
    }
}

/** "Small 1.50 GHz · Mid 2.02 GHz · Big 2.30 GHz · GPU 492 MHz". */
internal fun limitsPreview(limits: Limits, tables: Tables): String = buildList {
    tables.policies.forEach { p ->
        add("${clusterName(p, tables.policies).substringBefore(' ')} ${freq(p.nearest(limits.cpuKhz[p.id] ?: p.top))}")
    }
    tables.gpu?.let { g -> add("GPU ${freq(g.khz(g.level(limits.gpuKhz ?: g.khz(0))))}") }
}.joinToString(" · ")

/** The setup editor, inline: name, one limit per cluster and the GPU, save / cancel / delete. */
@Composable
private fun SetupEditor(
    tables: Tables,
    setup: SavedSetup?,
    initial: Limits,
    onDone: () -> Unit,
    onSave: (String, Limits) -> Unit,
    onDelete: () -> Unit,
) {
    var name by remember(setup?.id) { mutableStateOf(setup?.name.orEmpty()) }
    var limits by remember(setup?.id) { mutableStateOf(initial) }
    var confirmDelete by remember { mutableStateOf(false) }
    BackHandler(onBack = onDone)
    Section(if (setup == null) "New setup" else "Edit ${setup.name}") {
        TextInputRow("Setup name", name, placeholder = "Name") { name = it }
        tables.policies.forEach { p ->
            ClusterStepper(p, clusterName(p, tables.policies), limits.cpuKhz[p.id] ?: p.top, null) {
                limits = limits.copy(cpuKhz = limits.cpuKhz + (p.id to it))
            }
        }
        tables.gpu?.let { g -> GpuStepper(g, limits.gpuKhz ?: g.khz(0), null) { limits = limits.copy(gpuKhz = it) } }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton("Save", enabled = name.isNotBlank()) { onSave(name, limits) }
            SecondaryButton("Cancel", onClick = onDone)
            if (setup != null) {
                if (confirmDelete) SecondaryButton("Delete for good", onClick = onDelete)
                else SecondaryButton("Delete") { confirmDelete = true }
            }
        }
        if (confirmDelete) Txt("This setup is deleted for good.", style = VoimaType.Muted)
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
                cap?.takeIf { it < p.top }?.let { "Capped at ${Math.round(it * 100f / p.top)} %" },
            ) { Txt(sample.cpuMhz[p.id]?.let { freq(it * 1000) } ?: "-", style = VoimaType.Metric) }
        }
        val gpu = tables?.gpu
        if (gpu != null || sample.gpuMhz != null) {
            val level = tuned?.gpuLevel
            SettingRow(
                "GPU",
                if (gpu != null && level != null && level > 0) "Capped at ${gpu.khz(level) / 1000} MHz" else null,
            ) { Txt(sample.gpuMhz?.let { "$it MHz" } ?: "-", style = VoimaType.Metric) }
        }
        if (policies.isEmpty() && gpu == null && sample.gpuMhz == null) Txt("The clocks could not be read.", style = VoimaType.Muted)
    }
}

// ---- Shortcuts ------------------------------------------------------------------------------------------------

/** The Quick Settings tile: Add asks System UI to place it; "Added" once it is there. */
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
