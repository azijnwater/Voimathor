package fi.voima.thor.ui.assistant

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.TileCategory
import fi.voima.thor.panel.ui.PanelIconImage
import fi.voima.thor.panel.ui.PanelIcons
import fi.voima.thor.ui.components.*
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType

@Composable
internal fun TileTray(
    board: TileEditorState,
    hits: TileHits,
    query: String,
    search: (String) -> Unit,
    placed: Boolean,
    browse: (Boolean) -> Unit,
    choose: (String) -> Unit,
) {
    var category by remember { mutableStateOf<TileCategory?>(null) }
    val available = PanelTile.entries.filter { it.key in board.supported && it.key !in board.keys }
        .sortedBy { it.category.ordinal }
    val source = if (placed) board.keys.mapNotNull(PanelTile::fromKey) else available
    val results = source.filter {
        (category == null || category == it.category) &&
            (it.defaultLabel.contains(query, true) || tileDescription(it).contains(query, true))
    }
    ChoiceChips(listOf(false, true), placed, { if (it) "On panel" else "Available" }, onSelect = browse)
    TextInputRow("Find a tile", query, "Search", onChange = search)
    Row(verticalAlignment = Alignment.CenterVertically) {
        ChoiceChips(listOf(null) + TileCategory.entries, category, { it?.let(::categoryLabel) ?: "All" }, Modifier.weight(1f)) {
            category = it
        }
        SmallButton("Clear") { category = null; search("") }
    }
    Txt(when {
        board.supported.isEmpty() -> "No supported tiles on this device"
        source.isEmpty() -> "All supported tiles placed"
        results.isEmpty() -> "No matches"
        results.size == 1 -> "1 result"
        else -> "${results.size} results"
    }, style = VoimaType.Muted)
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items(results, key = { it.key }) { tile ->
            val index = board.keys.indexOf(tile.key)
            DisposableEffect(tile.key) { onDispose { hits.tray.remove(tile.key) } }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    .onGloballyPositioned { hits.tray[tile.key] = it.boundsInRoot() }
                    .semantics {
                        if (!placed) customActions = listOf(CustomAccessibilityAction("Add") { choose(tile.key); true })
                    }
                    .focusClick { choose(tile.key) }.background(Voima.Surface, RowShape).padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PanelIconImage(PanelIcons.forTile(tile), null, Modifier.size(24.dp), tint = Voima.Accent)
                Column(Modifier.weight(1f)) {
                    Txt(tile.defaultLabel, style = VoimaType.BodyStrong)
                    Txt(if (placed) "Page ${index / board.capacity + 1} · Position ${index % board.capacity + 1}"
                        else tileDescription(tile), style = VoimaType.Muted)
                }
                Txt(if (placed) "›" else "+", style = VoimaType.Heading)
            }
        }
        val missing = PanelTile.entries.filter { it.key !in board.supported && it.defaultLabel.contains(query, true) &&
            (category == null || category == it.category) }
        if (!placed && missing.isNotEmpty()) item {
            Txt("Unavailable on this device · " + missing.joinToString { it.defaultLabel }, style = VoimaType.Muted)
        }
    }
}

internal fun categoryLabel(category: TileCategory): String = when (category) {
    TileCategory.DISPLAY -> "Display"
    TileCategory.PERFORMANCE -> "Performance"
    TileCategory.CONTROLS -> "Controls"
    TileCategory.POWER -> "Power"
    TileCategory.CONNECTIVITY -> "Connectivity"
    TileCategory.CAPTURE -> "Capture"
}

internal fun tileDescription(tile: PanelTile): String = when (tile) {
    PanelTile.FOCUS_LOCK -> "Choose focus in Dual Screen mode"
    PanelTile.PERFORMANCE_MODE -> "Switch power profile"
    PanelTile.FAN_CONTROL -> "Change fan mode or custom speed"
    PanelTile.CLEAR_MEMORY -> "Free background memory"
    PanelTile.CONTROLLER_STYLE -> "Switch between Nintendo (BAYX), Xbox (ABXY), or disabled"
    PanelTile.CHARGING_SEPARATION -> "Power directly from USB without charging"
    PanelTile.VIBRATION -> "Toggle controller vibration"
    PanelTile.AMBIENT_LIGHT -> "Choose a preset or adjust stick brightness"
    PanelTile.FORCE_LANDSCAPE -> "Keep apps in landscape orientation"
    PanelTile.THEME_MODE -> "Pick the panel's colour theme"
    PanelTile.REFRESH_RATE -> "Switch between 60 Hz and 120 Hz"
    PanelTile.WIFI -> "Toggle Wi-Fi"
    PanelTile.BLUETOOTH -> "Toggle Bluetooth"
    PanelTile.DO_NOT_DISTURB -> "Silence notifications"
    PanelTile.AIRPLANE_MODE -> "Turn off all radios"
    PanelTile.SCREEN_CAST -> "Open screen cast settings"
    PanelTile.MUTE -> "Mute or unmute media audio"
    PanelTile.NIGHT_LIGHT -> "Toggle warm screen tint"
    PanelTile.TOUCH_LOCK -> "Lock bottom screen touch in dual mode"
    PanelTile.SCREENSHOT -> "Capture screen; hold to pick target"
    PanelTile.SCREEN_RECORD -> "Record top, bottom, or both screens"
    PanelTile.INSTANT_REPLAY -> "Save recent gameplay; hold for clip length"
    PanelTile.PERF_OVERLAY -> "Show or hide in-game performance overlay"
    PanelTile.CLOSE_GAME -> "Force-stop the top screen app (tap twice)"
    PanelTile.FPS_TARGET -> "Pick Auto mode's frame rate target"
    PanelTile.WIRELESS_DEBUGGING -> "Toggle ADB over Wi-Fi"
    PanelTile.SWAP_SCREENS -> "Swap top and bottom screen apps"
    PanelTile.TRIGGER_MODE -> "Switch analogue, digital, or both triggers"
    PanelTile.CHARGE_LIMIT_80 -> "Stop charging at 80%"
    PanelTile.GAMEPAD_MOUSE_MODE -> "Control pointer with the right stick"
    PanelTile.KEY_MAPPER -> "Toggle touch key mapper"
    PanelTile.KEEP_SCREEN_ON -> "Prevent the screen from sleeping"
    PanelTile.PREVENT_ACCIDENTAL_HOME -> "Require double-press for Home"
    PanelTile.CLEAR_ALL_TASKS -> "Close all recent apps"
    PanelTile.SLEEP -> "Turn off the screens and sleep now"
    PanelTile.DISPLAYS_OFF -> "Turn off both OLED displays while keeping the system running"
    PanelTile.MIC_MUTE -> "Mute or unmute the microphone system-wide"
}
