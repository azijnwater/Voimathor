package fi.voima.thor.panel.host

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Split-dot colour preview for the Lights dialog and preset chips.
 * RGB values are 24-bit `0xRRGGBB` integers unless [rainbow] is true.
 */
data class LightDot(
    val leftRgb: Int,
    val rightRgb: Int,
    val rainbow: Boolean = false,
)

/**
 * A selectable preset chip in the Lights dialog.
 */
data class LightChip(
    val id: String,
    val label: String,
    val dot: LightDot,
)

/**
 * Full UI state exposed by the Lights host delegate to the panel tile, Mode-page slider,
 * and Lights picker dialog.
 */
data class LightsPanelState(
    val title: String,
    val sticksOn: Boolean,
    val brightness: Int,
    val preview: LightDot,
    val chips: List<LightChip>,
    val selectedId: String?,
)

/**
 * In-process host delegate contract for Voimathor's stick/ambient lights controller.
 */
interface LightsPanelDelegate {
    val state: StateFlow<LightsPanelState>
    val messages: Flow<String>

    fun setSticks(on: Boolean)
    fun setBrightness(percent: Int)
    fun pick(chipId: String)
    /** Optional host override for opening Lights in the app; returns false to use PanelRuntime's top-screen launcher. */
    fun openApp(): Boolean = false
    fun refresh()
}

/**
 * Reactive holder and constants for the active [LightsPanelDelegate].
 */
object LightsPanelContract {
    const val MAX_CHIPS = 8
    const val CUSTOM_ID = "custom"
    const val MIN_BRIGHTNESS = 1
    const val MAX_BRIGHTNESS = 100

    private val _delegate = MutableStateFlow<LightsPanelDelegate?>(null)
    val delegateFlow: StateFlow<LightsPanelDelegate?> = _delegate.asStateFlow()

    var delegate: LightsPanelDelegate?
        get() = _delegate.value
        set(value) {
            _delegate.value = value
        }

    fun install(delegate: LightsPanelDelegate) {
        _delegate.value = delegate
    }

    fun uninstall(delegate: LightsPanelDelegate) {
        if (_delegate.value === delegate) {
            _delegate.value = null
        }
    }
}
