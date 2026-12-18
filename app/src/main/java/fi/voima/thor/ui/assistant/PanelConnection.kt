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
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.StatusDot
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.launch

/** A Reconnect action shared by the Bottom screen card and the panel connection rows, so a second press waits for the first. */
internal class Reconnector(private val panel: PanelSettings, private val launch: (suspend () -> Unit) -> Unit) {
    var busy by mutableStateOf(false)
        private set

    fun run() {
        if (busy) return
        busy = true
        launch {
            try { panel.reconnect() } finally { busy = false }
        }
    }
}

@Composable
internal fun rememberReconnector(panel: PanelSettings): Reconnector {
    val scope = rememberCoroutineScope()
    return remember(panel) { Reconnector(panel) { block -> scope.launch { block() } } }
}

/**
 * The bottom screen panel's connection, on System > Diagnostics: whether the helper that draws the panel is running,
 * what it needs and what it replaced. When the helper is down, Reconnect comes first; when it is up, it stays available
 * beside the state. The Bottom screen card offers Reconnect too, so nobody needs this page to fix the panel.
 */
@Composable
internal fun PanelConnection(panel: PanelSettings) {
    val reconnect = rememberReconnector(panel)
    val label = if (reconnect.busy) "Reconnecting…" else "Reconnect"

    if (!panel.helperConnected) {
        Section("") {
            SettingRow("The panel is not connected", "The bottom screen panel and its tiles stay off until the helper runs.") {
                PrimaryButton(label, enabled = !reconnect.busy) { reconnect.run() }
            }
        }
    }

    Section("Bottom screen panel") {
        SettingRow("Panel helper", "Draws the panel on the bottom screen.") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusState(if (panel.helperConnected) "Connected" else "Disconnected", panel.helperConnected)
                if (panel.helperConnected) {
                    Spacer(Modifier.width(12.dp))
                    SmallButton(label, enabled = !reconnect.busy) { reconnect.run() }
                }
            }
        }
        StatusRow(
            "Root access",
            "Built into the Thor. Starts the helper and lets the panel take over the AYN button.",
            if (panel.rootAvailable) "Available" else "Unavailable",
            panel.rootAvailable,
        )
        val stock = when {
            !panel.helperConnected -> "Unknown"
            panel.stockDisabled -> "Replaced"
            else -> "Active"
        }
        StatusRow(
            "Stock assistant",
            "AYN's own panel. Replaced while this panel owns the AYN button.",
            stock,
            panel.helperConnected && panel.stockDisabled == panel.runtime.replaceStockPreferred,
        )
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
private fun StatusRow(label: String, detail: String, state: String, ok: Boolean) {
    SettingRow(label, detail) { StatusState(state, ok) }
}

@Composable
internal fun StatusState(state: String, ok: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusDot(if (ok) Status.OK else Status.WARN)
        Spacer(Modifier.width(8.dp))
        Txt(state, style = VoimaType.BodyStrong)
    }
}
