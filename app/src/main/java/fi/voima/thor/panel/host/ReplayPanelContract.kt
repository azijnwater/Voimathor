package fi.voima.thor.panel.host

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Live visual state for the Instant Replay quick tile.
 */
data class ReplayTileState(
    val label: String,
    val active: Boolean,
)

/**
 * A clip-length save option shown in the Instant Replay long-press dialog.
 */
data class ReplaySaveOption(
    val id: Int,
    val label: String,
)

/**
 * In-process host delegate contract for Instant Replay on the bottom-screen panel.
 */
interface ReplayPanelDelegate {
    val tile: StateFlow<ReplayTileState>
    val enabled: StateFlow<Boolean>
    val saveOptions: StateFlow<List<ReplaySaveOption>>
    val defaultOption: StateFlow<Int>
    val messages: Flow<String>

    fun press()
    fun save(optionId: Int)
    fun setEnabled(enabled: Boolean)
}

/**
 * Reactive holder for the active [ReplayPanelDelegate].
 */
object ReplayPanelContract {
    private val _delegate = MutableStateFlow<ReplayPanelDelegate?>(null)
    val delegateFlow: StateFlow<ReplayPanelDelegate?> = _delegate.asStateFlow()

    var delegate: ReplayPanelDelegate?
        get() = _delegate.value
        set(value) {
            _delegate.value = value
        }

    fun install(delegate: ReplayPanelDelegate) {
        _delegate.value = delegate
    }

    fun uninstall(delegate: ReplayPanelDelegate) {
        if (_delegate.value === delegate) {
            _delegate.value = null
        }
    }
}
