package fi.voima.thor.ui.power

import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.ui.percent
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.voima.thor.core.ReportScrub
import fi.voima.thor.core.WifiDebugLog
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.power.facade.BatteryHealth
import fi.voima.thor.power.facade.DeviceReport
import fi.voima.thor.power.facade.PowerCore
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.StatusDot
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** System > Device health. */
@Composable
internal fun DevicePage(core: PowerCore) {
    val ctx = LocalContext.current
    val report by remember { VoimaPower.device(ctx) }.collectAsStateWithLifecycle(null)
    val r = report
    if (r == null) {
        Section(str(R.string.this_device)) { Txt(str(R.string.reading_this_device), style = VoimaType.Muted) }
    } else {
        DeviceReadings(r)
    }
}

@Composable
private fun DeviceReadings(r: DeviceReport) {
    Section(str(R.string.battery_health)) {
        val b = r.battery
        SettingRow(
            b.healthPercent?.let { str(R.string.x_of_its_design_capacity, percent(it)) } ?: b.healthText,
            b.health?.text,
        ) { b.health?.let { StatusDot(it.status()) } }
        ValueRow(str(R.string.design_capacity), b.designText)
        ValueRow(str(R.string.charge_cycles), b.cyclesText)
        ValueRow(str(R.string.temperature), b.tempText)
    }
    Section(str(R.string.storage)) {
        val s = r.storage
        val ctx = LocalContext.current
        val scope = rememberCoroutineScope()
        val settings = remember(ctx) { VoimaSettings.get(ctx) }
        val appSettings by settings.state.collectAsState()
        var diagStatus by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(appSettings.stopWifiDebugLog) {
            diagStatus = withContext(Dispatchers.IO) { WifiDebugLog.status() }
        }
        val diagDetail = when (diagStatus) {
            "stopped" -> str(R.string.stopped_saves_1_gb_h_of_flash_writes)
            "running" -> str(R.string.running_1_gb_h_of_firmware_flash_writes)
            else -> str(R.string.saves_1_gb_h_of_firmware_flash_writes)
        }
        SettingRow(s.wearText) { s.wear?.let { StatusDot(if (it <= 3) Status.OK else if (it <= 7) Status.WARN else Status.ERROR) } }
        ValueRow(str(R.string.written_since_setup), s.writtenText)
        ToggleRow(str(R.string.stop_wi_fi_debug_logging), appSettings.stopWifiDebugLog, diagDetail) { stop ->
            settings.update { it.copy(stopWifiDebugLog = stop) }
            WifiDebugLog.applySetting(ctx) {
                scope.launch {
                    delay(150)
                    diagStatus = withContext(Dispatchers.IO) { WifiDebugLog.status() }
                }
            }
        }
    }
    Section(str(R.string.charging_2)) {
        SettingRow(r.charging.text)
        ValueRow(str(R.string.port), r.charging.portText)
    }
    Section(str(R.string.displays)) {
        r.displays.forEach { d -> SettingRow(d.name, d.resolutionText) { Txt(d.refreshText, style = VoimaType.Metric) } }
        if (r.displays.isEmpty()) SettingRow("-")
    }
    Section(str(R.string.cooling_2)) {
        ValueRow(str(R.string.fan), "${r.cooling.fanModeText} · ${r.cooling.fanSpeedText}")
        ValueRow(str(R.string.temperatures), "CPU ${r.cooling.cpuText} · GPU ${r.cooling.gpuText}")
        ValueRow(str(R.string.board_2), r.cooling.boardText)
    }
    Section(str(R.string.spec_sheet)) {
        val spec = r.spec
        ValueRow(str(R.string.chip), spec.socText)
        spec.clustersText.forEachIndexed { i, line -> ValueRow(if (i == 0) "CPU" else "", line) }
        ValueRow("GPU", spec.gpuText)
        ValueRow("RAM", spec.ramText)
        ValueRow(str(R.string.storage), spec.storageText)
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

// ---- Diagnostics ----------------------------------------------------------------------------------------------

/** Copies the power report; under System > Diagnostics. */
@Composable
internal fun PowerDiagnosticsRow() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
        SettingRow(str(R.string.copy_power_diagnostics), str(R.string.powers_settings_and_what_the_thor_reads_now), onClick = {
        scope.launch {
            val text = withContext(Dispatchers.IO) { ReportScrub.diagnostics { VoimaPower.diagnosticsText(ctx) } }
            ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Voimathor power", text))
            ctx.toast(str(R.string.diagnostics_copied_2))
        }
    }) { ActionPill(str(R.string.copy)) }
}
