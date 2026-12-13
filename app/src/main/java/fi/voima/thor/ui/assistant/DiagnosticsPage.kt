package fi.voima.thor.ui.assistant

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fi.voima.thor.BuildConfig
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.theme.ThorMetrics
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.StatusDot
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Diagnostics tab for Voimathor's bottom-screen panel helper and Thor displays. */
@Composable
internal fun DiagnosticsPage(panel: PanelSettings, s: PanelSettingsSnapshot) {
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    fun reconnect() {
        if (refreshing) return
        refreshing = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val replace = panel.runtime.replaceStockPreferred
                    panel.runtime.bridge.initialize(replace)
                    if (replace) {
                        panel.runtime.bridge.setStockSuppressionActive(true)
                        panel.runtime.bridge.suppressStockAssistant()
                    }
                    panel.runtime.controls.refreshAll()
                    panel.runtime.refreshRate.refresh()
                }
                panel.refreshStatus()
            } finally {
                refreshing = false
            }
        }
    }

    Section("Status") {
        SettingRow("Panel helper") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusState(if (panel.helperConnected) "Connected" else "Disconnected", panel.helperConnected)
                Spacer(Modifier.width(12.dp))
                SmallButton(if (refreshing) "Reconnecting…" else "Reconnect", enabled = !refreshing) { reconnect() }
            }
        }
        StatusRow("Root access", if (panel.rootAvailable) "Available" else "Unavailable", panel.rootAvailable)
        StatusRow("Stock assistant", if (panel.stockDisabled) "Replaced" else "Active", panel.stockDisabled)
    }

    Section("Device") {
        SettingRow(
            "Displays (AYN Thor)",
            "Top display ${Thor.TOP_DISPLAY}, bottom display ${Thor.BOTTOM_DISPLAY}; bottom " +
                "${ThorMetrics.THOR_BOTTOM_WIDTH_PX}x${ThorMetrics.THOR_BOTTOM_HEIGHT_PX} at ${ThorMetrics.THOR_DPI.toInt()} dpi",
        )
        SettingRow("App version", "${BuildConfig.APPLICATION_ID} · v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
    }
}

@Composable
private fun StatusRow(label: String, state: String, ok: Boolean) {
    SettingRow(label) { StatusState(state, ok) }
}

@Composable
private fun StatusState(state: String, ok: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusDot(if (ok) Status.OK else Status.WARN)
        Spacer(Modifier.width(8.dp))
        Txt(state, style = VoimaType.BodyStrong)
    }
}
