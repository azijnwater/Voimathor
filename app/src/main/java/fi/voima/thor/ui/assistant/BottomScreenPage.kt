package fi.voima.thor.ui.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.ui.LocalNav
import fi.voima.thor.ui.components.NavRow
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.SecondaryButton
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SubPageHeader
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.advanced
import fi.voima.thor.ui.components.StatusDot
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.compactWidth
import fi.voima.thor.ui.focusOnReturn
import fi.voima.thor.ui.getValue
import fi.voima.thor.ui.rememberChild
import fi.voima.thor.ui.setValue
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.launch

enum class AssistantTab(val label: String) {
    QUICK_TOGGLES("Edit tiles"),
    APPEARANCE("Appearance"),
}

/**
 * "Bottom screen": the panel at a glance with its tile actions first, then everything else that shapes it on this one
 * page; only Appearance (themes, wallpaper) and the tile editor open on their own.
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

    if (open != null) {
        SubPageHeader("Bottom screen", open.label) { child = null }
        when (open) {
            AssistantTab.APPEARANCE -> AppearancePage(panel, snap)
            AssistantTab.QUICK_TOGGLES -> QuickTogglesEditorContent(panel, snap, tile = nav?.route?.key) { child = null }
        }
        return
    }
    PanelCard(panel, snap, layout) { child = it.name }
    Section("") {
        NavRow(
            AssistantTab.APPEARANCE.label,
            icon = Icons.Rounded.Palette,
            value = "${snap.panelStyle.title}, ${themeLabel(PanelThemeId.migrate(snap.themeId))}",
            modifier = Modifier.focusOnReturn(AssistantTab.APPEARANCE.name),
        ) { child = AssistantTab.APPEARANCE.name }
    }
    MediaSettings(panel, snap.revision)
    ShowOnPanelSection(panel, snap, layout)
    ButtonSections(panel, snap)
    ReadoutsSection(panel, snap)
    if (advanced()) ModePageSection(panel, snap)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PanelCard(panel: PanelSettings, s: PanelSettingsSnapshot, layout: PanelLayout, open: (AssistantTab) -> Unit) {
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
            Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                PanelPreview(width = 200.dp, blurPercent = s.overlayBlurPercent)
                body(Modifier.weight(1f))
            }
        }
    }
}
