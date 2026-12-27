package fi.voima.thor.panel.host

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Identifiers for Voimathor-owned host tiles displayed in the bottom-screen panel.
 */
enum class HostTileId(val key: String) {
    MUTE("mute"),
    NIGHT_LIGHT("night_light"),
    PERF_OVERLAY("perf_overlay"),
    CLOSE_GAME("close_game"),
    FPS_TARGET("fps_target"),
    WIRELESS_DEBUGGING("wireless_debugging"),
    SLEEP("sleep"),
    MANAGE_SLEEP("manage_sleep"),
    TAILSCALE("tailscale"),
    ;

    companion object {
        fun fromKey(key: String): HostTileId? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Live state for a single host-managed tile.
 */
data class HostTileState(
    val active: Boolean,
    val label: String,
    val supported: Boolean = true,
    /** A tile with options opens a menu of them on tap instead of being pressed. */
    val options: List<HostTileOption> = emptyList(),
    /** The [HostTileOption.id] in effect, checked in the menu. */
    val selected: Int? = null,
    /** A muted line under the menu's title, such as when the choice takes effect. */
    val note: String? = null,
    /** A short status shown with the tile's reading, such as "FG 2x" on the FPS card. */
    val badge: String? = null,
)

/** One choice in a host tile's menu. */
data class HostTileOption(val id: Int, val label: String)

/**
 * In-process host delegate contract for Voimathor's built-in host tiles
 * (Mute, Night Light, Perf Overlay, Close Game, FPS Target, Wireless Debugging, Sleep, Manage sleep, Tailscale).
 */
interface HostTilesDelegate {
    val tiles: StateFlow<Map<HostTileId, HostTileState>>
    val messages: Flow<String>

    fun press(id: HostTileId)

    /** Picks [option] from the tile's [HostTileState.options]. */
    fun choose(id: HostTileId, option: Int) {}

    fun refresh()

    /** A VPN came or went. Heard only while the panel is open. */
    fun onVpnChanged() {}

    /** Called when the panel overlay hides so transient confirmations or lookups can cancel. */
    fun onPanelHidden() {}
}

/**
 * Reactive holder for the active [HostTilesDelegate].
 */
object HostTilesContract {
    private val _delegate = MutableStateFlow<HostTilesDelegate?>(null)
    val delegateFlow: StateFlow<HostTilesDelegate?> = _delegate.asStateFlow()

    var delegate: HostTilesDelegate?
        get() = _delegate.value
        set(value) {
            _delegate.value = value
        }

    fun install(delegate: HostTilesDelegate) {
        _delegate.value = delegate
    }

    fun uninstall(delegate: HostTilesDelegate) {
        if (_delegate.value === delegate) {
            _delegate.value = null
        }
    }
}
