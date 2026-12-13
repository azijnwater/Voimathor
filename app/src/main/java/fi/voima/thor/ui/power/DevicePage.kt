package fi.voima.thor.ui.power

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.voima.thor.power.facade.BatteryHealth
import fi.voima.thor.power.facade.DeviceReport
import fi.voima.thor.power.facade.ImportResult
import fi.voima.thor.power.facade.PowerCore
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.StatusDot
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Device tab: section 13's readings, saved setups' backup and diagnostics. */
@Composable
internal fun DevicePage(core: PowerCore) {
    val ctx = LocalContext.current
    val report by remember { VoimaPower.device(ctx) }.collectAsStateWithLifecycle(null)
    val r = report
    if (r == null) {
        Section("This device") { Txt("Reading this device…", style = VoimaType.Muted) }
    } else {
        DeviceReadings(r)
    }
    SetupsBackup(core)
    Diagnostics()
}

@Composable
private fun DeviceReadings(r: DeviceReport) {
    Section("Battery health") {
        val b = r.battery
        SettingRow(
            b.healthPercent?.let { "$it % of its design capacity" } ?: b.healthText,
            b.health?.text,
        ) { b.health?.let { StatusDot(it.status()) } }
        ValueRow("Design capacity", b.designText)
        ValueRow("Charge cycles", b.cyclesText)
        ValueRow("Temperature", b.tempText)
    }
    Section("Storage") {
        val s = r.storage
        SettingRow(s.wearText) { s.wear?.let { StatusDot(if (it <= 3) Status.OK else if (it <= 7) Status.WARN else Status.ERROR) } }
        ValueRow("Written since setup", s.writtenText)
    }
    Section("Charging") {
        SettingRow(r.charging.text)
        ValueRow("Port", r.charging.portText)
    }
    Section("Displays") {
        r.displays.forEach { d -> SettingRow(d.name, d.resolutionText) { Txt(d.refreshText, style = VoimaType.Metric) } }
        if (r.displays.isEmpty()) SettingRow("-")
    }
    Section("Cooling") {
        ValueRow("Fan", "${r.cooling.fanModeText} · ${r.cooling.fanSpeedText}")
        ValueRow("Temperatures", "CPU ${r.cooling.cpuText} · GPU ${r.cooling.gpuText}")
    }
    Section("Spec sheet") {
        val spec = r.spec
        ValueRow("Chip", spec.socText)
        spec.clustersText.forEachIndexed { i, line -> ValueRow(if (i == 0) "CPU" else "", line) }
        ValueRow("GPU", spec.gpuText)
        ValueRow("RAM", spec.ramText)
        ValueRow("Storage", spec.storageText)
        ValueRow("Android", spec.android)
    }
}

private fun BatteryHealth.status(): Status = when (this) {
    BatteryHealth.HEALTHY -> Status.OK
    BatteryHealth.SOME_WEAR -> Status.WARN
    BatteryHealth.WORN -> Status.ERROR
}

/** A read-only fact: label left, value right. */
@Composable
private fun ValueRow(label: String, value: String) {
    SettingRow(label) {
        Txt(value, Modifier.widthIn(max = 380.dp), style = VoimaType.BodyStrong.copy(color = Voima.Muted), maxLines = 1)
    }
}

// ---- Saved setups backup --------------------------------------------------------------------------------------

@Composable
private fun SetupsBackup(core: PowerCore) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmDelete by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        val json = core.exportSetups() ?: return@rememberLauncherForActivityResult ctx.toast("No saved setups to export")
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) } != null }.getOrDefault(false)
            }
            ctx.toast(if (ok) "Exported your setups" else "Could not write the file")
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
    Section("Saved setups") {
        SettingRow("Back up or restore") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallButton("Import") { import.launch(arrayOf("application/json", "text/*")) }
                SmallButton("Export") { export.launch("voimathor-setups.json") }
            }
        }
        SettingRow("Delete all saved setups") {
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

// ---- Diagnostics ----------------------------------------------------------------------------------------------

@Composable
private fun Diagnostics() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    Section("Diagnostics") {
        SettingRow("Copy diagnostics", "Power's settings and what the Thor reads now", onClick = {
            scope.launch {
                val text = withContext(Dispatchers.IO) { VoimaPower.diagnosticsText(ctx) }
                ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Voimathor power", text))
                ctx.toast("Diagnostics copied")
            }
        }) { ActionPill("Copy") }
    }
}
