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
import fi.voima.thor.ui.components.advanced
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

/** On Bottom screen: what the AYN button does and where the panel opens; with Advanced settings, the panel's buttons. */
@Composable
internal fun ButtonSections(panel: PanelSettings, s: PanelSettingsSnapshot) {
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
                    "The switch didn't go through. Try Reconnect above."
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
            SettingRow("Opens on Settings", "The Mode page is off, so the panel has only its tiles.")
        }
        ToggleRow("Reopen on the last tile page", s.rememberLastQuickTogglePage) { v ->
            panel.write { rememberLastQuickTogglePage = v }
        }
    }

    if (advanced()) Section("Panel buttons") {
        ToggleRow("Recent apps button", s.showTasksButton) { v -> panel.write { showTasksButton = v } }
        ToggleRow("Edit button", s.showEditButton, detail = "Opens Edit tiles from the panel.") { v -> panel.write { showEditButton = v } }
    }
}
