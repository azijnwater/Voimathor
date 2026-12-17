package fi.voima.thor.ui.power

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

/** Device health under System: section 13's readings. */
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
}

@Composable
private fun DeviceReadings(r: DeviceReport) {
    Section("Battery health") {
        val b = r.battery
        SettingRow(
            b.healthPercent?.let { "${percent(it)} of its design capacity" } ?: b.healthText,
            b.health?.text,
        ) { b.health?.let { StatusDot(it.status()) } }
        ValueRow("Design capacity", b.designText)
        ValueRow("Charge cycles", b.cyclesText)
        ValueRow("Temperature", b.tempText)
    }
    Section("Storage") {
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
            "stopped" -> "Stopped · saves ~1 GB/h of flash writes"
            "running" -> "Running · ~1 GB/h of firmware flash writes"
            else -> "Saves ~1 GB/h of firmware flash writes"
        }
        SettingRow(s.wearText) { s.wear?.let { StatusDot(if (it <= 3) Status.OK else if (it <= 7) Status.WARN else Status.ERROR) } }
        ValueRow("Written since setup", s.writtenText)
        ToggleRow("Stop Wi-Fi debug logging", appSettings.stopWifiDebugLog, diagDetail) { stop ->
            settings.update { it.copy(stopWifiDebugLog = stop) }
            scope.launch {
                withContext(Dispatchers.IO) { WifiDebugLog.apply(stop) }
                delay(150)
                diagStatus = withContext(Dispatchers.IO) { WifiDebugLog.status() }
            }
        }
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
        ValueRow("Board", r.cooling.boardText)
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

// ---- Diagnostics ----------------------------------------------------------------------------------------------

/** Copies the power report; under System > Diagnostics. */
@Composable
internal fun PowerDiagnosticsRow() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
        SettingRow("Copy power diagnostics", "Power's settings and what the Thor reads now", onClick = {
        scope.launch {
            val text = withContext(Dispatchers.IO) { VoimaPower.diagnosticsText(ctx) }
            ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Voimathor power", text))
            ctx.toast("Diagnostics copied")
        }
    }) { ActionPill("Copy") }
}
