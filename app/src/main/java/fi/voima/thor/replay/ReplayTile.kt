package fi.voima.thor.replay

/**
 * How a panel tile shows replay, for any panel: its label and whether it is lit.
 */
data class ReplayTileLook(val label: String, val lit: Boolean) {
    companion object {
        fun of(status: ReplayStatus, prefs: ReplayPrefs): ReplayTileLook =
            if (status.saving) ReplayTileLook("Saving…", true)
            else when (status.state) {
                ReplayState.Off -> ReplayTileLook("Instant Replay", false)
                ReplayState.Starting -> ReplayTileLook("Replay starting", true)
                ReplayState.Paused -> ReplayTileLook("Replay paused", false)
                ReplayState.WaitingForGame -> ReplayTileLook("Replay ready", false)
                is ReplayState.Recording -> ReplayTileLook("Save ${prefs.length.label}", true)
                is ReplayState.Failed -> ReplayTileLook("Replay error", false)
            }

        /** The long-press dialog's save choices: every length up to the one being kept. Empty unless recording. */
        fun saveChoices(status: ReplayStatus, prefs: ReplayPrefs): List<ClipLength> =
            if (status.state is ReplayState.Recording) ClipLength.entries.filter { it.seconds <= prefs.length.seconds } else emptyList()
    }
}
