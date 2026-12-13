package fi.voima.thor.ui.assistant

import android.content.Context
import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import fi.voima.thor.dual.Assistant
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.replay.ReplaySettingsPage
import fi.voima.thor.ui.components.NavRow
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.SubPageHeader
import kotlinx.coroutines.launch

enum class AssistantTab(val label: String, val icon: ImageVector) {
    QUICK_TOGGLES("Toggles", Icons.Rounded.GridView),
    LAYOUT("Layout", Icons.Rounded.Dashboard),
    // The panel's Instant Replay tile records and saves; its settings sit with the panel's other settings.
    REPLAY("Instant replay", Icons.Rounded.Replay),
    GENERAL("Behaviour", Icons.Rounded.Tune),
    APPEARANCE("Look", Icons.Rounded.Palette),
    DIAGNOSTICS("Diagnostics", Icons.Rounded.MonitorHeart),
}

/**
 * "Bottom screen": Voimathor's bottom-screen panel settings. Reads and writes [PanelSettings]
 * directly in-process so every change reflects on the panel immediately.
 */
@Composable
fun BottomScreenPage(openToggles: Boolean = false, onTogglesOpened: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val panel = remember { PanelSettings(ctx) }
    val snap by panel.snapshot.collectAsState()
    var tab by rememberSaveable { mutableStateOf<AssistantTab?>(null) }
    val replayOn = remember { fi.voima.thor.replay.ReplaySettings.get(ctx) }.state.collectAsState().value.enabled
    val panelLayout by panel.runtime.layout.collectAsState()

    LifecycleResumeEffect(panel) {
        val job = scope.launch { runCatching { panel.refreshOnResume() } }
        onPauseOrDispose { job.cancel() }
    }

    // The panel's Edit button lands straight in the toggle editor.
    LaunchedEffect(openToggles) {
        if (openToggles) {
            tab = AssistantTab.QUICK_TOGGLES
            onTogglesOpened()
        }
    }

    val open = tab
    // The toggle editor covers the whole screen, over this page's menu.
    if (open == null || open == AssistantTab.QUICK_TOGGLES) {
        Section("") {
            SettingRow("Panel", icon = Icons.Rounded.ViewAgenda) { SmallButton("Show") { Assistant.show(ctx) } }
            AssistantTab.entries.forEach { t -> NavRow(t.label, icon = t.icon, value = menuValue(t, panel, snap, replayOn, panelLayout)) { tab = t } }
        }
        if (open == AssistantTab.QUICK_TOGGLES) QuickTogglesEditor(panel, snap) { tab = null }
        return
    }
    SubPageHeader("Bottom screen", open.label) { tab = null }
    when (open) {
        AssistantTab.GENERAL -> GeneralPage(panel, snap)
        AssistantTab.QUICK_TOGGLES -> Unit
        AssistantTab.LAYOUT -> LayoutPage(panel, snap)
        AssistantTab.REPLAY -> ReplaySettingsPage()
        AssistantTab.APPEARANCE -> AppearancePage(panel, snap)
        AssistantTab.DIAGNOSTICS -> DiagnosticsPage(panel, snap)
    }
}

/** What a menu row shows on its right: the state a person would otherwise open the page to check. */
private fun menuValue(t: AssistantTab, panel: PanelSettings, s: PanelSettingsSnapshot, replayOn: Boolean, layout: PanelLayout): String? = when (t) {
    AssistantTab.QUICK_TOGGLES -> QuickToggleModel(s).activeKeys.size.let { if (it == 1) "1 toggle" else "$it toggles" }
    AssistantTab.LAYOUT -> layoutSummary(layout)
    AssistantTab.REPLAY -> if (replayOn) "On" else "Off"
    AssistantTab.GENERAL -> if (panel.stockDisabled) null else "Stock panel"
    AssistantTab.APPEARANCE -> themeLabel(s.themeId)
    AssistantTab.DIAGNOSTICS -> if (panel.helperConnected) null else "Disconnected"
}

internal fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

/** The Layout row's value: the toggle grid's size, the part an owner most often changes. */
internal fun layoutSummary(l: PanelLayout) = "${l.shownColumns} x ${l.shownRows}"
