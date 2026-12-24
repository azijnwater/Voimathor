package fi.voima.thor.ui.assistant

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Splitscreen
import fi.voima.thor.R
import fi.voima.thor.core.str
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
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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

/** Use the live connection immediately, while the slower root and stock panel checks run. */
@Composable
internal fun PanelSettings.connectionStatus(): Boolean {
    val connected by connection.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    LifecycleResumeEffect(this, connected) {
        val job = scope.launch { refreshStatus() }
        onPauseOrDispose { job.cancel() }
    }
    return connected
}

/**
 * The bottom screen panel's connection, on System > Diagnostics: whether the helper that draws the panel is running,
 * what it needs and what it replaced. When the helper is down, Reconnect comes first; when it is up, it stays available
 * beside the state. The Bottom screen card offers Reconnect too, so nobody needs this page to fix the panel.
 */
@Composable
internal fun PanelConnection(panel: PanelSettings) {
    val reconnect = rememberReconnector(panel)
    val connected = panel.connectionStatus()
    val label = if (reconnect.busy) str(R.string.reconnecting) else str(R.string.reconnect)

    if (!connected) {
        Section("") {
            SettingRow(str(R.string.the_panel_is_not_connected), str(R.string.the_bottom_screen_panel_and_its_tiles_stay), icon = Icons.Rounded.LinkOff) {
                PrimaryButton(label, enabled = !reconnect.busy) { reconnect.run() }
            }
        }
    }

    Section(str(R.string.bottom_screen_panel)) {
        SettingRow(str(R.string.panel_helper), str(R.string.draws_the_panel_on_the_bottom_screen), icon = Icons.Rounded.Dashboard) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusState(if (connected) str(R.string.connected) else str(R.string.disconnected), connected)
                if (connected) {
                    Spacer(Modifier.width(12.dp))
                    SmallButton(label, enabled = !reconnect.busy) { reconnect.run() }
                }
            }
        }
        StatusRow(
            str(R.string.root_access),
            str(R.string.built_into_the_thor_starts_the_helper_and),
            if (panel.rootAvailable) str(R.string.available) else str(R.string.unavailable),
            panel.rootAvailable,
        )
        val stock = when {
            !connected -> str(R.string.unknown)
            panel.stockDisabled -> str(R.string.replaced)
            else -> str(R.string.active)
        }
        StatusRow(
            str(R.string.stock_assistant),
            str(R.string.ayns_own_panel_replaced_while_this_panel),
            stock,
            connected && panel.stockDisabled == panel.runtime.takesOverStock,
        )
    }

    Section(str(R.string.device)) {
        SettingRow(
            str(R.string.displays_ayn_thor),
            str(R.string.top_display_x_bottom_display_x_bottom_x_x_x, Thor.TOP_DISPLAY, Thor.BOTTOM_DISPLAY, ThorMetrics.THOR_BOTTOM_WIDTH_PX, ThorMetrics.THOR_BOTTOM_HEIGHT_PX, ThorMetrics.THOR_DPI.toInt()),
            icon = Icons.Rounded.Splitscreen,
        )
        SettingRow(str(R.string.app_version), "${BuildConfig.APPLICATION_ID} · v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", icon = Icons.Rounded.Info)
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
