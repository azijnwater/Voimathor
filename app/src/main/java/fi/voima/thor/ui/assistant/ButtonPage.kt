package fi.voima.thor.ui.assistant

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.StartPage
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.ToggleRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Opens on": the last page the panel showed, or always one page. */
internal enum class OpensOn(val label: String) { LAST("Last page"), MODE("Mode"), SETTINGS("Settings") }

internal fun opensOn(rememberLastTab: Boolean, layout: PanelLayout): OpensOn = when {
    !layout.modePageShown -> OpensOn.SETTINGS
    rememberLastTab -> OpensOn.LAST
    layout.startPage == StartPage.SETTINGS -> OpensOn.SETTINGS
    else -> OpensOn.MODE
}

/** The hub row's summary: who answers the AYN button, and where the panel opens. */
internal fun buttonSummary(s: PanelSettingsSnapshot, layout: PanelLayout): String {
    if (!s.replaceStock) return "Stock panel"
    val start = opensOn(s.rememberLastTab, layout)
    return if (start == OpensOn.LAST) "Reopens the last page" else "Opens on ${start.label}"
}

/** Bottom screen > AYN button & opening: what the button does, where the panel opens and its own buttons. */
@Composable
internal fun ButtonPage(panel: PanelSettings, s: PanelSettingsSnapshot) {
    val layout by panel.runtime.layout.collectAsState()
    val scope = rememberCoroutineScope()
    var switching by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val controlsEnabled = s.replaceStock && !switching

    Section("AYN button") {
        ToggleRow(
            "Use this panel for the AYN button",
            s.replaceStock,
            enabled = !switching,
            detail = when {
                switching -> "Switching panels…"
                failed || (panel.helperConnected && s.replaceStock != panel.stockDisabled) ->
                    "Switch not confirmed. Reconnect the helper in Panel connection."
                !s.replaceStock -> "The AYN button opens the stock panel."
                else -> null
            },
        ) { replace ->
            switching = true
            scope.launch {
                try {
                    failed = !withContext(Dispatchers.IO) { panel.runtime.applyReplaceStock(replace) }
                    panel.refreshStatus()
                } finally {
                    switching = false
                }
            }
        }
        val needsPanel = if (s.replaceStock) null else "Use this panel for the AYN button first."
        ToggleRow(
            "Press to open or close the panel",
            s.hwShortPressEnabled,
            detail = needsPanel ?: "A press also wakes the bottom screen in Top only mode.",
            enabled = controlsEnabled,
        ) { v -> panel.write { hwShortPressEnabled = v } }
        ToggleRow(
            "Hold turns off the bottom screen",
            s.hwLongPressEnabled,
            detail = needsPanel,
            enabled = controlsEnabled,
        ) { v -> panel.write { hwLongPressEnabled = v } }
    }

    Section("Opening") {
        if (layout.modePageShown) {
            ChoiceRow("Opens on", null, OpensOn.entries, opensOn(s.rememberLastTab, layout), { it.label }) { v ->
                if (v != OpensOn.LAST) {
                    panel.runtime.updateLayout { it.copy(startPage = if (v == OpensOn.SETTINGS) StartPage.SETTINGS else StartPage.MODE) }
                }
                panel.write { rememberLastTab = v == OpensOn.LAST }
            }
        } else {
            SettingRow("Opens on Settings", "Every Mode control is off, so the panel has only its tiles. Turn one on in Mode controls to choose.")
        }
        ToggleRow("Reopen on the last tile page", s.rememberLastQuickTogglePage) { v ->
            panel.write { rememberLastQuickTogglePage = v }
        }
    }

    Section("Panel buttons") {
        ToggleRow("Recent apps button", s.showTasksButton) { v -> panel.write { showTasksButton = v } }
        ToggleRow("Edit button", s.showEditButton, detail = "Opens Edit tiles from the panel.") { v -> panel.write { showEditButton = v } }
    }
}
