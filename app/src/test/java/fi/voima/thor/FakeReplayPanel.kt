package fi.voima.thor

import fi.voima.thor.panel.host.ReplayPanelDelegate
import fi.voima.thor.panel.host.ReplaySaveOption
import fi.voima.thor.panel.host.ReplayTileState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow

/** Replay as the panel sees it, off: with it the Instant Replay tile is there, as on a Thor. */
class FakeReplayPanel : ReplayPanelDelegate {
    override val tile = MutableStateFlow(ReplayTileState(shown("Instant Replay"), false))
    override val enabled = MutableStateFlow(false)
    override val saveOptions = MutableStateFlow(listOf(ReplaySaveOption(30, "Save last 30 s")))
    override val defaultOption = MutableStateFlow(30)
    override val messages: Flow<String> = emptyFlow()
    override fun press() = Unit
    override fun save(optionId: Int) = Unit
    override fun setEnabled(enabled: Boolean) { this.enabled.value = enabled }
}
