package fi.voima.thor.dual

import fi.voima.thor.R
import fi.voima.thor.core.Words
import fi.voima.thor.core.str
import android.content.Context
import fi.voima.thor.panel.host.ReplayPanelContract
import fi.voima.thor.panel.host.ReplayPanelDelegate
import fi.voima.thor.panel.host.ReplaySaveOption
import fi.voima.thor.panel.host.ReplayTileState
import fi.voima.thor.replay.ClipLength
import fi.voima.thor.replay.Replay
import fi.voima.thor.replay.ReplayTileLook
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Plugs [Replay] into the panel's Instant Replay tile ([ReplayPanelContract]). */
object ReplayPanel {
    fun install(context: Context) {
        if (ReplayPanelContract.delegate == null) {
            ReplayPanelContract.install(Delegate(Replay.get(context)))
        }
    }

    private class Delegate(private val replay: Replay) : ReplayPanelDelegate {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val settings = replay.settings.state

        override val tile = combine(replay.status, settings, Words.language) { s, p, _ -> ReplayTileLook.of(s, p).let { ReplayTileState(it.label, it.lit) } }
            .stateIn(scope, SharingStarted.Eagerly, ReplayTileLook.of(replay.status.value, settings.value).let { ReplayTileState(it.label, it.lit) })

        override val enabled = settings.map { it.enabled }.stateIn(scope, SharingStarted.Eagerly, settings.value.enabled)

        override val saveOptions = combine(replay.status, settings, Words.language) { s, p, _ -> options(ReplayTileLook.saveChoices(s, p)) }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

        override val defaultOption = settings.map { it.length.ordinal }.stateIn(scope, SharingStarted.Eagerly, settings.value.length.ordinal)

        override val messages = replay.messages

        override fun press() = replay.press()
        override fun save(optionId: Int) {
            ClipLength.entries.getOrNull(optionId)?.let { replay.save(it) }
        }
        override fun setEnabled(enabled: Boolean) = replay.setEnabled(enabled)

        private fun options(lengths: List<ClipLength>) = lengths.map { ReplaySaveOption(it.ordinal, str(R.string.save_last_x, it.label)) }
    }
}
