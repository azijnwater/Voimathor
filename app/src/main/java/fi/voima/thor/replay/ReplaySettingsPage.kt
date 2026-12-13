package fi.voima.thor.replay

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.StatusDot
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.VoimaType

/** Instant replay's settings: one row each. While replay has failed, what went wrong and how to fix it sits on top. */
@Composable
fun ReplaySettingsPage() {
    val ctx = LocalContext.current
    val replay = remember { Replay.get(ctx) }
    val prefs by replay.settings.state.collectAsState()
    val status by replay.status.collectAsState()
    ReplaySettingsRows(prefs, status.state, replay.settings::update)
}

@Composable
internal fun ReplaySettingsRows(prefs: ReplayPrefs, state: ReplayState, update: ((ReplayPrefs) -> ReplayPrefs) -> Unit) {
    Section("") {
        (state as? ReplayState.Failed)?.let { failed ->
            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusDot(Status.ERROR)
                Spacer(Modifier.width(12.dp))
                Txt(failed.problem.message, style = VoimaType.BodyStrong)
            }
        }
        ToggleRow("Instant replay", prefs.enabled) { on -> update { it.copy(enabled = on) } }
        ChoiceRow("Length", options = ClipLength.entries, selected = prefs.length, optionLabel = { it.label }) { v -> update { it.copy(length = v) } }
        ChoiceRow("Quality", options = ReplayQuality.entries, selected = prefs.quality, optionLabel = { it.label }) { v -> update { it.copy(quality = v) } }
        ChoiceRow("Audio", options = ReplayAudio.entries, selected = prefs.audio, optionLabel = { it.label }) { v -> update { it.copy(audio = v) } }
    }
}
