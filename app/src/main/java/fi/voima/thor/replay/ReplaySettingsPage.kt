package fi.voima.thor.replay

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Timer
import fi.voima.thor.R
import fi.voima.thor.core.str
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fi.voima.thor.core.Thor
import fi.voima.thor.ui.components.ChoiceRow
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.Status
import fi.voima.thor.ui.components.StatusDot
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.VoimaType

internal val YOUR_GAMES_EMPTY: String get() = str(R.string.add_a_game_or_emulator_before_recording)

/** What replay is doing right now, in the words of what to do next. Null while it is simply off. */
internal fun replayStatusText(state: ReplayState): Pair<Status, String>? = when (state) {
    ReplayState.Off -> null
    ReplayState.Starting -> Status.WARN to str(R.string.starting_the_recorder_needs_a_moment)
    ReplayState.Paused -> Status.WARN to str(R.string.paused_while_the_top_screen_is_off)
    ReplayState.WaitingForGame -> Status.OK to str(R.string.ready_open_an_app_from_your_games_to_start)
    ReplayState.Recording -> Status.OK to str(R.string.recording_tap_the_panel_tile_to_save_hold)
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
    yourGamesCount: Int? = null,
    openYourGames: (() -> Unit)? = null,
    tile: @Composable () -> Unit = {},
    update: ((ReplayPrefs) -> ReplayPrefs) -> Unit,
) {
    Section("") {
        val needsGames = prefs.mode == ReplayMode.GAMES_ONLY && yourGamesCount == 0
        replayStatusText(state)?.takeUnless { needsGames && state == ReplayState.WaitingForGame }?.let { (status, text) ->
            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusDot(status)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) { Txt(text, style = VoimaType.BodyStrong) }
                if (openAccess != null && (state as? ReplayState.Failed)?.problem == ReplayProblem.NoRoot) {
                    Spacer(Modifier.width(12.dp))
                    SmallButton(str(R.string.open_permissions)) { openAccess() }
                }
            }
        }
        ToggleRow(str(R.string.instant_replay_2), prefs.enabled, icon = Icons.Rounded.History) { on -> update { it.copy(enabled = on) } }
        ChoiceRow(
            str(R.string.record),
            detail = when (prefs.mode) {
                ReplayMode.ALWAYS -> str(R.string.records_whenever_the_top_screen_is_on)
                ReplayMode.GAMES_ONLY -> str(R.string.records_while_an_app_from_your_games_is_on)
            },
            // Games only follows the game power sees, and power doesn't run on a Thor Lite.
            options = if (Thor.isLite()) listOf(ReplayMode.ALWAYS) else ReplayMode.entries,
            selected = prefs.mode,
            optionLabel = { it.label },
            icon = Icons.Rounded.FiberManualRecord,
        ) { v -> update { it.copy(mode = v) } }
        if (needsGames) {
            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusDot(Status.WARN)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Txt(YOUR_GAMES_EMPTY, style = VoimaType.BodyStrong)
                }
                if (openYourGames != null) {
                    Spacer(Modifier.width(12.dp))
                    SmallButton(str(R.string.open_your_games)) { openYourGames() }
                }
            }
        }
        ChoiceRow(str(R.string.length), options = ClipLength.entries, selected = prefs.length, optionLabel = { it.label }, icon = Icons.Rounded.Timer) { v -> update { it.copy(length = v) } }
        ChoiceRow(str(R.string.quality), options = ReplayQuality.entries, selected = prefs.quality, optionLabel = { it.label }, icon = Icons.Rounded.HighQuality) { v -> update { it.copy(quality = v) } }
        ChoiceRow(
            str(R.string.audio),
            options = ReplayAudio.entries,
            selected = prefs.audio,
            optionLabel = { it.label },
            icon = Icons.AutoMirrored.Rounded.VolumeUp,
        ) { v -> update { it.copy(audio = v) } }
        tile()
    }
}
