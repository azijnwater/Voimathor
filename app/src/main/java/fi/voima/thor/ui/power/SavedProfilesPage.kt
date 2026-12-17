package fi.voima.thor.ui.power

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.power.facade.ImportResult
import fi.voima.thor.power.facade.PowerCore
import fi.voima.thor.power.facade.PowerState
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.store.SavedSetup
import fi.voima.thor.ui.GuardDraft
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.TextInputRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.khzAsMhz
import fi.voima.thor.ui.rememberDraftGate
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Power's child route for the Saved profiles page. */
internal const val PROFILES = "PROFILES"

private const val NEW_PROFILE = "__new_setup__"

/** Games whose own mode is this profile; their link is the profile's id, so renaming or editing keeps it. */
internal fun gamesUsing(id: String, s: PowerSettings): Int = s.games.values.count { it.mode == GameMode.Setup(id) }

/**
 * Power > Saved profiles: browse, edit and back up clock-limit profiles. Opening one only shows it; Use applies it
 * (Custom mode with its limits).
 */
@Composable
internal fun SavedProfilesPage(core: PowerCore, st: PowerState, tables: Tables?) {
    val s = st.settings
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    editing?.let { id ->
        val setup = s.setups.firstOrNull { it.id == id }
        ProfileEditor(
            tables = tables,
            setup = setup,
            initial = setup?.limits ?: s.customLimits,
            onDone = { editing = null },
            onSave = { name, limits ->
                if (setup == null) core.createSetup(name, limits)
                else core.updateSetup(setup.copy(name = name, cpuKhz = limits.cpuKhz, gpuKhz = limits.gpuKhz))
            },
            onDelete = { setup?.let { core.deleteSetup(it.id) } },
        )
        return
    }
    Section("") {
        Txt("Each profile holds clock limits. Opening one only shows it; Use runs it in Custom mode.", style = VoimaType.Muted)
        s.setups.forEach { setup ->
            val inUse = setup.id == s.selectedSetup && s.mode == PowerMode.CUSTOM
            val games = gamesUsing(setup.id, s)
            val detail = listOfNotNull(
                tables?.let { limitsPreview(setup.limits, it) },
                if (games == 1) "1 game" else if (games > 1) "$games games" else null,
            ).joinToString(" · ")
            SettingRow(setup.name, detail.ifEmpty { null }, onClick = { editing = setup.id }) {
                if (inUse) Txt("In use", style = VoimaType.BodyStrong) else SmallButton("Use") { core.applySetup(setup.id) }
            }
        }
        if (s.setups.isEmpty()) Txt("No saved profiles yet.", style = VoimaType.Muted)
        Row { SecondaryButton("New profile") { editing = NEW_PROFILE } }
    }
    ProfilesBackup(core)
}

/** "Small 1500 MHz · Mid 2016 MHz · Big 2304 MHz · GPU 492 MHz". */
internal fun limitsPreview(limits: Limits, tables: Tables): String = buildList {
    tables.policies.forEach { p ->
        add("${clusterName(p, tables.policies).substringBefore(' ')} ${khzAsMhz(p.nearest(limits.cpuKhz[p.id] ?: p.top))}")
    }
    tables.gpu?.let { g -> add("GPU ${khzAsMhz(g.khz(g.level(limits.gpuKhz ?: g.khz(0))))}") }
}.joinToString(" · ")

/** One profile: name, a limit per cluster and the GPU, then Save, Cancel and a confirmed Delete. */
@Composable
private fun ProfileEditor(
    tables: Tables?,
    setup: SavedSetup?,
    initial: Limits,
    onDone: () -> Unit,
    onSave: (String, Limits) -> Unit,
    onDelete: () -> Unit,
) {
    var name by rememberSaveable(setup?.id) { mutableStateOf(setup?.name.orEmpty()) }
    var limits by remember(setup?.id) { mutableStateOf(initial) }
    var confirmDelete by remember { mutableStateOf(false) }
    val dirty = name != setup?.name.orEmpty() || limits != initial
    val gate = rememberDraftGate()
    fun save(): Boolean {
        if (name.isBlank()) return false
        onSave(name, limits)
        return true
    }
    GuardDraft(gate, name.ifBlank { "this profile" }, dirty) { save() }
    BackHandler { gate.leave(onDone) }

    Section(if (setup == null) "New profile" else "Edit ${setup.name}") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton("Save", enabled = name.isNotBlank()) { if (save()) onDone() }
            SecondaryButton("Cancel", onClick = onDone)
        }
        TextInputRow("Profile name", name, placeholder = "Name") { name = it }
        if (tables == null) {
            Txt("The clock tables could not be read, so the limits can't be changed here.", style = VoimaType.Muted)
        } else {
            tables.policies.forEach { p ->
                ClusterStepper(p, clusterName(p, tables.policies), limits.cpuKhz[p.id] ?: p.top, null) {
                    limits = limits.copy(cpuKhz = limits.cpuKhz + (p.id to it))
                }
            }
            tables.gpu?.let { g -> GpuStepper(g, limits.gpuKhz ?: g.khz(0), null) { limits = limits.copy(gpuKhz = it) } }
        }
        if (setup != null) {
            if (confirmDelete) {
                Txt("Delete ${setup.name} for good? This cannot be undone.", style = VoimaType.Muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton("Delete for good") { onDelete(); onDone() }
                    SecondaryButton("Keep it") { confirmDelete = false }
                }
            } else {
                Row { SecondaryButton("Delete") { confirmDelete = true } }
            }
        }
    }
}

@Composable
private fun ProfilesBackup(core: PowerCore) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmDelete by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        val json = core.exportSetups() ?: return@rememberLauncherForActivityResult ctx.toast("No saved profiles to export")
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) } != null }.getOrDefault(false)
            }
            ctx.toast(if (ok) "Exported your profiles" else "Could not write the file")
        }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val json = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }.getOrNull()
            }
            ctx.toast(
                when (val r = json?.let(core::importSetups)) {
                    null -> "Could not read the file"
                    is ImportResult.Imported -> r.text
                    is ImportResult.Failed -> r.reason
                },
            )
        }
    }
    Section("Back up") {
        SettingRow("Back up or restore") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallButton("Import") { import.launch(arrayOf("application/json", "text/*")) }
                SmallButton("Export") { export.launch("voimathor-setups.json") }
            }
        }
        SettingRow("Delete all saved profiles") {
            if (confirmDelete) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallButton("Delete all") {
                        confirmDelete = false
                        core.deleteAllSetups()
                    }
                    SmallButton("Cancel") { confirmDelete = false }
                }
            } else {
                SmallButton("Delete all") { confirmDelete = true }
            }
        }
        if (confirmDelete) Txt("This cannot be undone.", style = VoimaType.Muted)
    }
}
