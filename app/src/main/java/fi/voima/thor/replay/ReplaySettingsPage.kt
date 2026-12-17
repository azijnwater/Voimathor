package fi.voima.thor.replay

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.StatusDot
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.VoimaType

/** What replay is doing right now, in the words of what to do next. Null while it is simply off. */
internal fun replayStatusText(state: ReplayState): Pair<Status, String>? = when (state) {
    ReplayState.Off -> null
    ReplayState.Starting -> Status.WARN to "Starting. The recorder needs a moment."
    ReplayState.Paused -> Status.WARN to "Paused while the top screen is off. Recording resumes when it turns on."
    ReplayState.Recording -> Status.OK to "Recording. Tap the panel tile to save. Hold for shorter clips."
    is ReplayState.Failed -> Status.ERROR to state.problem.message
}

/**
 * Instant replay's settings: its state first (with the fix when it failed), then one row each. [openAccess] leads
 * to where root access is granted; [tile] shows where the panel's replay tile is.
 */
@Composable
internal fun ReplaySettingsRows(
    prefs: ReplayPrefs,
    state: ReplayState,
    openAccess: (() -> Unit)? = null,
    tile: @Composable () -> Unit = {},
    update: ((ReplayPrefs) -> ReplayPrefs) -> Unit,
) {
    Section("") {
        replayStatusText(state)?.let { (status, text) ->
            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusDot(status)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) { Txt(text, style = VoimaType.BodyStrong) }
                if (openAccess != null && (state as? ReplayState.Failed)?.problem == ReplayProblem.NoRoot) {
                    Spacer(Modifier.width(12.dp))
                    SmallButton("Open Access & setup") { openAccess() }
                }
            }
        }
        ToggleRow("Instant replay", prefs.enabled) { on -> update { it.copy(enabled = on) } }
        ChoiceRow("Length", options = ClipLength.entries, selected = prefs.length, optionLabel = { it.label }) { v -> update { it.copy(length = v) } }
        ChoiceRow("Quality", options = ReplayQuality.entries, selected = prefs.quality, optionLabel = { it.label }) { v -> update { it.copy(quality = v) } }
        ChoiceRow(
            "Audio",
            detail = when (prefs.audio) {
                ReplayAudio.OFF -> "Clips have no sound."
                ReplayAudio.GAME -> "Game sound only. Your microphone is not recorded."
                ReplayAudio.GAME_AND_MIC -> "Game sound and your microphone."
            },
            options = ReplayAudio.entries,
            selected = prefs.audio,
            optionLabel = { it.label },
        ) { v -> update { it.copy(audio = v) } }
        tile()
    }
}
