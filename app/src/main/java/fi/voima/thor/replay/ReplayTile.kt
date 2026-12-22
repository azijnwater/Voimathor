package fi.voima.thor.replay

import fi.voima.thor.R
import fi.voima.thor.core.str

/**
 * How a panel tile shows replay, for any panel: its label and whether it is lit.
 */
data class ReplayTileLook(val label: String, val lit: Boolean) {
    companion object {
        fun of(status: ReplayStatus, prefs: ReplayPrefs): ReplayTileLook =
            if (status.saving) ReplayTileLook(str(R.string.saving), true)
            else when (status.state) {
                ReplayState.Off -> ReplayTileLook(str(R.string.instant_replay), false)
                ReplayState.Starting -> ReplayTileLook(str(R.string.replay_starting), true)
                ReplayState.Paused -> ReplayTileLook(str(R.string.replay_paused), false)
                ReplayState.WaitingForGame -> ReplayTileLook(str(R.string.replay_ready), false)
                is ReplayState.Recording -> ReplayTileLook(str(R.string.save_x, prefs.length.label), true)
                is ReplayState.Failed -> ReplayTileLook(str(R.string.replay_error), false)
            }

        /** The long-press dialog's save choices: every length up to the one being kept. Empty unless recording. */
        fun saveChoices(status: ReplayStatus, prefs: ReplayPrefs): List<ClipLength> =
            if (status.state is ReplayState.Recording) ClipLength.entries.filter { it.seconds <= prefs.length.seconds } else emptyList()
    }
}
