package fi.voima.thor.ui.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import fi.voima.thor.dual.Assistant
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.ui.LocalNav
import fi.voima.thor.ui.components.NavRow
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SubPageHeader
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.StatusDot
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.compactWidth
import fi.voima.thor.ui.focusOnReturn
import fi.voima.thor.ui.getValue
import fi.voima.thor.ui.rememberChild
import fi.voima.thor.ui.setValue
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.launch

/** The Bottom screen section's children. Edit tiles and Grid & labels open the tile editor; the rest are pages. */
enum class AssistantTab(val label: String, val icon: ImageVector) {
    QUICK_TOGGLES("Edit tiles", Icons.Rounded.GridView),
    GRID("Grid & labels", Icons.Rounded.Dashboard),
    BUTTON("AYN button & opening", Icons.Rounded.TouchApp),
    MODE("Mode controls", Icons.Rounded.Tune),
    APPEARANCE("Appearance", Icons.Rounded.Palette),
    READOUTS("Readouts", Icons.Rounded.Speed),
    DIAGNOSTICS("Panel connection", Icons.Rounded.MonitorHeart),
}

/** The pages listed under the panel card, in the order an owner reaches for them. */
private val pages = listOf(AssistantTab.BUTTON, AssistantTab.MODE, AssistantTab.APPEARANCE, AssistantTab.READOUTS, AssistantTab.DIAGNOSTICS)

/**
 * "Bottom screen": the panel at a glance with its tile actions first, then the pages that shape the rest of it.
 * Reads and writes [PanelSettings] in-process so every change reflects on the panel immediately.
 */
@Composable
fun BottomScreenPage() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val nav = LocalNav.current
    val panel = remember { PanelSettings(ctx) }
    val snap by panel.snapshot.collectAsState()
    var child by rememberChild()
    val open = AssistantTab.entries.find { it.name == child }
    val layout by panel.runtime.layout.collectAsState()

    LifecycleResumeEffect(panel) {
        val job = scope.launch { runCatching { panel.refreshOnResume() } }
        onPauseOrDispose { job.cancel() }
    }

    // The tile editor covers the whole screen, over this page's menu.
    if (open == null || open == AssistantTab.QUICK_TOGGLES || open == AssistantTab.GRID) {
        PanelCard(panel, snap, layout) { child = it.name }
        Section("Panel") {
            pages.forEach { t ->
                NavRow(t.label, icon = t.icon, value = menuValue(t, panel, snap, layout), modifier = Modifier.focusOnReturn(t.name)) {
                    child = t.name
                }
            }
        }
        if (open != null) {
            QuickTogglesEditor(panel, snap, gridFirst = open == AssistantTab.GRID, tile = nav?.route?.key) { child = null }
        }
        return
    }
    SubPageHeader("Bottom screen", open.label) { child = null }
    when (open) {
        AssistantTab.BUTTON -> ButtonPage(panel, snap)
        AssistantTab.MODE -> ModeControlsPage(panel, snap)
        AssistantTab.APPEARANCE -> AppearancePage(panel, snap)
        AssistantTab.READOUTS -> ReadoutsPage(panel, snap)
        AssistantTab.DIAGNOSTICS -> DiagnosticsPage(panel)
        AssistantTab.QUICK_TOGGLES, AssistantTab.GRID -> Unit
    }
}

/** The panel as it looks now, with what most visits come for: tiles, grid, showing it, and whether it is connected. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PanelCard(panel: PanelSettings, s: PanelSettingsSnapshot, layout: PanelLayout, open: (AssistantTab) -> Unit) {
    val ctx = LocalContext.current
    val reconnect = rememberReconnector(panel)
    val tiles = QuickToggleModel(s).activeKeys.size
    val pages = TileOrder.pageCount(tiles, layout.perPage)
    // Preview beside the actions on the top screen; above them on the narrow bottom screen.
    val compact = compactWidth()
    Section("") {
        val body: @Composable (Modifier) -> Unit = { m ->
            Column(m, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Txt("Panel tiles", style = VoimaType.Heading)
                // The connection is a status line under the title; Reconnect joins the actions only when needed.
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusDot(if (panel.helperConnected) Status.OK else Status.WARN)
                    Txt(
                        "$tiles tiles on " + (if (pages == 1) "1 page" else "$pages pages") +
                            if (panel.helperConnected) "" else ", panel not connected",
                        style = VoimaType.Muted,
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton("Edit tiles", Modifier.focusOnReturn(AssistantTab.QUICK_TOGGLES.name)) { open(AssistantTab.QUICK_TOGGLES) }
                    SecondaryButton("Grid & labels", Modifier.focusOnReturn(AssistantTab.GRID.name)) { open(AssistantTab.GRID) }
                    SecondaryButton("Show panel") { Assistant.show(ctx) }
                    if (!panel.helperConnected) {
                        SecondaryButton(if (reconnect.busy) "Reconnecting…" else "Reconnect") { if (!reconnect.busy) reconnect.run() }
                    }
                }
            }
        }
        if (compact) {
            Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PanelPreview(width = 200.dp, blurPercent = s.overlayBlurPercent)
                body(Modifier.fillMaxWidth())
            }
        } else {
            Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.Top) {
                PanelPreview(width = 200.dp, blurPercent = s.overlayBlurPercent)
                body(Modifier.weight(1f))
            }
        }
    }
}

/** What a menu row shows on its right: the state a person would otherwise open the page to check. */
private fun menuValue(t: AssistantTab, panel: PanelSettings, s: PanelSettingsSnapshot, layout: PanelLayout): String? = when (t) {
    AssistantTab.QUICK_TOGGLES, AssistantTab.GRID -> null
    AssistantTab.BUTTON -> buttonSummary(s, layout)
    AssistantTab.MODE -> modeSummary(layout)
    AssistantTab.APPEARANCE -> themeLabel(s.themeId)
    AssistantTab.READOUTS -> readoutsSummary(s)
    AssistantTab.DIAGNOSTICS -> if (panel.helperConnected) "Connected" else "Disconnected"
}
