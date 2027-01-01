package fi.voima.thor.ui.power

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import fi.voima.thor.R
import fi.voima.thor.core.plural
import fi.voima.thor.core.str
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
import fi.voima.thor.core.readPickedText
import fi.voima.thor.core.replaceText
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.power.facade.ImportResult
import fi.voima.thor.power.facade.PowerCore
import fi.voima.thor.power.facade.PowerState
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.store.SavedSetup
import fi.voima.thor.ui.GuardDraft
import fi.voima.thor.ui.NO_FILE_PICKER
import fi.voima.thor.ui.components.FocusStrip
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.TextInputRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.khzAsMhz
import fi.voima.thor.ui.openOther
import fi.voima.thor.ui.rememberDraftGate
import fi.voima.thor.ui.search.soughtAs
import fi.voima.thor.ui.setup.EmptySpot
import fi.voima.thor.ui.setup.SealMood
import fi.voima.thor.ui.setup.SealWear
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
        Txt(str(R.string.each_profile_holds_clock_limits_opening_one), style = VoimaType.Muted)
        s.setups.forEach { setup ->
            val inUse = setup.id == s.selectedSetup && s.mode == PowerMode.CUSTOM
            val games = gamesUsing(setup.id, s)
            val detail = listOfNotNull(
                tables?.let { limitsPreview(setup.limits, it) },
                if (games > 0) plural(R.plurals.games, games) else null,
            ).joinToString(" · ")
            SettingRow(setup.name, detail.ifEmpty { null }, onClick = { editing = setup.id }) {
                if (inUse) Txt(str(R.string.in_use), style = VoimaType.BodyStrong) else SmallButton(str(R.string.use)) { core.applySetup(setup.id) }
            }
        }
        if (s.setups.isEmpty()) EmptySpot(SealMood.BREEZY, str(R.string.no_saved_profiles_yet), SealWear.SCARF)
        FocusStrip { Row { SecondaryButton(str(R.string.new_profile), Modifier.soughtAs(str(R.string.new_profile))) { editing = NEW_PROFILE } } }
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
    var limits by rememberSaveable(setup?.id) { mutableStateOf(initial) }
    var confirmDelete by remember { mutableStateOf(false) }
    val dirty = name != setup?.name.orEmpty() || limits != initial
    val gate = rememberDraftGate()
    fun save(): Boolean {
        if (name.isBlank()) return false
        onSave(name, limits)
        return true
    }
    GuardDraft(gate, name.ifBlank { str(R.string.this_profile) }, dirty) { save() }
    BackHandler { gate.leave(onDone) }

    Section(if (setup == null) str(R.string.new_profile) else str(R.string.edit_x, setup.name)) {
        FocusStrip {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                SecondaryButton(str(R.string.cancel), onClick = onDone)
                PrimaryButton(str(R.string.save), enabled = name.isNotBlank()) { if (save()) onDone() }
            }
        }
        TextInputRow(str(R.string.profile_name), name, placeholder = str(R.string.name)) { name = it }
        if (tables == null) {
            Txt(str(R.string.the_clock_tables_could_not_be_read_so_the), style = VoimaType.Muted)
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
                Txt(str(R.string.delete_x_for_good_this_cannot_be_undone, setup.name), style = VoimaType.Muted)
                FocusStrip {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SecondaryButton(str(R.string.keep_it)) { confirmDelete = false }
                        SecondaryButton(str(R.string.delete_for_good)) { onDelete(); onDone() }
                    }
                }
            } else {
                FocusStrip { Row { SecondaryButton(str(R.string.delete)) { confirmDelete = true } } }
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
        scope.launch {
            val message = withContext(Dispatchers.IO) {
                try {
                    val json = core.exportSetups() ?: return@withContext str(R.string.no_saved_profiles_to_export)
                    ctx.contentResolver.replaceText(uri, json)
                    str(R.string.exported_your_profiles)
                } catch (_: Exception) {
                    str(R.string.could_not_write_the_file)
                }
            }
            ctx.toast(message)
        }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val read = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.readPickedText(uri) } }
            val json = read.getOrNull()
            ctx.toast(
                when {
                    read.isFailure -> str(R.string.could_not_read_the_file)
                    json == null -> str(R.string.this_file_is_too_large_to_hold_profiles)
                    else -> when (val r = core.importSetups(json)) {
                        is ImportResult.Imported -> r.text
                        is ImportResult.Failed -> r.reason
                    }
                },
            )
        }
    }
    Section(str(R.string.back_up)) {
        SettingRow(str(R.string.back_up_or_restore)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallButton(str(R.string.t_import)) { ctx.openOther(NO_FILE_PICKER) { import.launch(arrayOf("application/json", "text/*")) } }
                SmallButton(str(R.string.export)) {
                    // Asked first: picking a place creates the file.
                    if (core.store.value.setups.isEmpty()) ctx.toast(str(R.string.no_saved_profiles_to_export))
                    else ctx.openOther(NO_FILE_PICKER) { export.launch("voimathor-setups.json") }
                }
            }
        }
        SettingRow(str(R.string.delete_all_saved_profiles)) {
            if (confirmDelete) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallButton(str(R.string.delete_all)) {
                        confirmDelete = false
                        core.deleteAllSetups()
                    }
                    SmallButton(str(R.string.cancel)) { confirmDelete = false }
                }
            } else {
                SmallButton(str(R.string.delete_all)) { confirmDelete = true }
            }
        }
        if (confirmDelete) Txt(str(R.string.this_cannot_be_undone), style = VoimaType.Muted)
    }
}
