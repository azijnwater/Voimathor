package fi.voima.thor.power.overlay

import android.content.Context
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.SystemClock
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import fi.voima.thor.power.facade.PowerCore
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.power.facade.PowerState
import fi.voima.thor.power.store.OverlayPosition
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Drives the in-game overlay and quick menu from the facade's state and sample,
 * and hands the game banner's texts to [notice] (the shared [Notices] banner). Each window is added once and then shown
 * and hidden. Run it on the main thread: [start] with a main-thread scope, [stop] to remove the windows.
 */
class PowerOverlays(
    private val state: StateFlow<PowerState>,
    private val sample: StateFlow<PowerSample>,
    private val banners: Flow<String>,
    private val writes: PowerWrites,
    private val windows: WindowFactory,
    /** Shows a banner text; [Notices] outside tests. */
    private val notice: (String) -> Unit,
    private val screen: (display: Int) -> IntSize?,
    /** 24 dp in px: the overlay's default inset. */
    private val insetPx: Int,
    private val gameName: (String) -> String,
    /** The display the game is on: a monitor or TV when the player's emulator puts it there. */
    private val display: StateFlow<Int> = MutableStateFlow(WindowSpec.DISPLAY),
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val onOverlayVisibleChanged: (Boolean) -> Unit = {},
) {
    private val tracker = OverlayTracker()
    private val preview = MutableStateFlow(false)
    private val _cells = MutableStateFlow<List<OverlayCell>>(emptyList())
    private val _style = MutableStateFlow(OverlayStyle())
    private val _menuOpen = MutableStateFlow(false)

    val cells: StateFlow<List<OverlayCell>> = _cells.asStateFlow()
    val style: StateFlow<OverlayStyle> = _style.asStateFlow()
    val menuOpen: StateFlow<Boolean> = _menuOpen.asStateFlow()

    private var overlay: WindowHost? = null
    private var menu: WindowHost? = null
    private var overlayShown = false
    private var shownOn = display.value
    private var jobs: List<Job> = emptyList()
    private var lastSample = PowerSample()
    /** Sample already shown before the overlay last hid; skipped if replayed unchanged on next open. */
    private var staleSample: PowerSample? = null
    private var shownGame: String? = null
    private var viewSize = IntSize.Zero
    private var dragged: Offset? = null
    /** Where the last drag ended, until the store's position catches up. Null when that is where it already was: no new state comes then. */
    private var placed: OverlayPosition? = null
    private var lastSavedPos: OverlayPosition? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    fun start(scope: CoroutineScope) {
        if (jobs.isNotEmpty()) return
        lastSavedPos = state.value.settings.overlayPosition
        val visible = combine(state, preview) { s, p -> OverlayRules.overlayVisible(s, p) }.distinctUntilChanged()
        jobs = listOf(
            // Placing it is done by touch, so that stays on the Thor.
            scope.launch { combine(display, preview) { d, p -> if (p) WindowSpec.DISPLAY else d }.collect(::moveTo) },
            scope.launch { visible.collect(::setOverlayVisible) },
            scope.launch {
                visible.flatMapLatest { if (it) sample else emptyFlow() }.collect { s ->
                    if (s === staleSample) return@collect
                    staleSample = null
                    lastSample = s
                    tracker.onSample(s, clock())
                    render()
                }
            },
            scope.launch {
                state.collect { s ->
                    val savedPos = s.settings.overlayPosition
                    val posChanged = savedPos != lastSavedPos
                    lastSavedPos = savedPos
                    if (savedPos == placed) placed = null
                    if (s.game != shownGame) {
                        shownGame = s.game
                        lastSample = lastSample.copy(fps = null)
                    }
                    tracker.onGame(s.game, clock())
                    if (_menuOpen.value && !OverlayRules.quickMenuAllowed(s)) closeMenu()
                    if (overlayShown) {
                        render()
                        if (posChanged && dragged == null) overlay?.update(overlaySpec())
                    }
                }
            },
            scope.launch { banners.collect(::showBanner) },
        )
    }

    fun stop() {
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        listOfNotNull(overlay, menu).forEach { it.remove() }
        overlay = null; menu = null
        if (overlayShown) {
            overlayShown = false
            onOverlayVisibleChanged(false)
        }
        lastSample = PowerSample()
        staleSample = null
        dragged = null
        placed = null
        _menuOpen.value = false
    }

    /** Whether the Overlay tab's position preview is showing. */
    val previewing: kotlinx.coroutines.flow.StateFlow<Boolean> get() = preview

    /** The Overlay tab's Position preview: the overlay shows over Voimathor and can be dragged. */
    fun setPreview(on: Boolean) {
        // Closing takes the gesture away without an end, and a drag left open would keep the overlay from moving again.
        if (!on) dragEnd()
        preview.value = on
        if (overlayShown) overlay?.update(overlaySpec())
    }

    /** Re-clamps the overlay position when the top screen rotates or changes size. */
    fun onDisplayChanged() {
        if (overlayShown && dragged == null) overlay?.update(overlaySpec())
    }

    // ---- Overlay --------------------------------------------------------------------------------------------------

    /** A window can't change displays, so both are made again on the new one. */
    private fun moveTo(display: Int) {
        if (display == shownOn) return
        shownOn = display
        closeMenu()
        listOfNotNull(overlay, menu).forEach { it.remove() }
        overlay = null
        menu = null
        if (overlayShown) showOverlay()
    }

    private fun showOverlay() {
        val existing = overlay
        val w = if (existing == null) {
            windows.create(shownOn) { OverlayContentView() }.also { it.add(overlaySpec()); overlay = it }
        } else {
            existing.update(overlaySpec())
            existing
        }
        w.show()
    }

    private fun setOverlayVisible(on: Boolean) {
        if (on == overlayShown) return
        if (!on) {
            dragEnd()
            staleSample = lastSample.takeIf { it != PowerSample() }
            lastSample = PowerSample()
        }
        overlayShown = on
        onOverlayVisibleChanged(on)
        if (on) {
            render()
            showOverlay()
        } else {
            overlay?.hide()
        }
    }

    @androidx.compose.runtime.Composable
    private fun OverlayContentView() {
        val cells by cells.collectAsState()
        val style by style.collectAsState()
        val draggable by preview.collectAsState()
        OverlayPanel(
            cells, style,
            onSize = ::measured,
            onDrag = if (draggable) ::drag else null,
            onDragEnd = ::dragEnd,
        )
    }

    internal fun measured(size: IntSize) {
        if (size == viewSize) return
        viewSize = size
        if (overlayShown && dragged == null) overlay?.update(overlaySpec())
    }

    private fun position(): OverlayPosition {
        val saved = dragged?.let { OverlayPosition(it.x.roundToInt(), it.y.roundToInt()) }
            ?: placed
            ?: state.value.settings.overlayPosition
            ?: OverlayPosition(insetPx, insetPx)
        val box = screen(shownOn) ?: return saved
        return OverlayRules.keepOnScreen(saved, viewSize.width, viewSize.height, box.width, box.height)
    }

    private fun overlaySpec(): WindowSpec = position().let { WindowSpec.overlay(it.x, it.y, preview.value) }

    internal fun drag(amount: Offset) {
        val start = dragged ?: position().let { Offset(it.x.toFloat(), it.y.toFloat()) }
        val moved = start + amount
        val box = screen(shownOn)
        dragged = if (box == null) moved else {
            val p = OverlayRules.keepOnScreen(
                OverlayPosition(moved.x.roundToInt(), moved.y.roundToInt()), viewSize.width, viewSize.height, box.width, box.height,
            )
            Offset(p.x.toFloat(), p.y.toFloat())
        }
        overlay?.update(overlaySpec())
    }

    internal fun dragEnd() {
        if (dragged == null) return
        val p = position()
        dragged = null
        placed = p.takeIf { it != state.value.settings.overlayPosition }
        writes.apply(PowerWrite.Position(p))
        overlay?.update(overlaySpec())
    }

    private fun render() {
        val s = state.value
        _style.value = OverlayStyle(s.settings.overlayLayout, s.settings.overlaySize, s.settings.overlayOpacity)
        _cells.value = OverlayContent.cells(s.settings.overlayElements, tracker.input(lastSample, s.auto, s.tables, clock()))
    }

    // ---- Banner ---------------------------------------------------------------------------------------------------

    private fun showBanner(text: String) {
        if (state.value.grants.overlay) notice(text)
    }

    // ---- Quick menu -----------------------------------------------------------------------------------------------

    /** Opens the menu, or closes it. False when it can't open now: [OverlayRules.quickMenuAllowed]. */
    fun toggleMenu(): Boolean {
        if (!_menuOpen.value && !OverlayRules.quickMenuAllowed(state.value)) return false
        if (_menuOpen.value) closeMenu() else openMenu()
        return true
    }

    private fun openMenu() {
        val w = menu ?: windows.create(shownOn) { MenuContentView() }.also { it.add(WindowSpec.quickMenu); menu = it }
        _menuOpen.value = true
        w.show()
    }

    fun closeMenu() {
        if (!_menuOpen.value) return
        _menuOpen.value = false
        menu?.hide()
    }

    /** Applies [row]'s choice [index]. */
    fun pick(row: QuickRow, index: Int) {
        row.choices.getOrNull(index)?.writes?.forEach(writes::apply)
    }

    @androidx.compose.runtime.Composable
    private fun MenuContentView() {
        val open by menuOpen.collectAsState()
        // The window stays after its first use, and the state changes about once a second.
        if (!open) return
        val s by state.collectAsState()
        val game = s.game ?: return
        QuickMenuPanel(gameName(game), QuickMenu.rows(s.settings, game, s.screenHz), ::pick, ::closeMenu)
    }

    companion object {
        /** The facade's writes. */
        fun writesTo(core: PowerCore) = PowerWrites { w ->
            when (w) {
                is PowerWrite.Mode -> core.setMode(w.mode)
                is PowerWrite.Share -> core.setFrameShare(w.share)
                is PowerWrite.SetPriority -> core.setPriority(w.priority)
                is PowerWrite.Park -> core.setPark(w.on)
                is PowerWrite.Fan -> core.setFanMode(w.mode)
                is PowerWrite.FanSpeed -> core.setFanSlider(w.percent, w.save)
                is PowerWrite.Overlay -> core.setOverlay(w.on)
                is PowerWrite.Game -> core.saveGame(w.settings, w.save)
                is PowerWrite.Position -> core.setOverlayPosition(w.position)
            }
        }

        /**
         * The size of [display] in px as it is turned now, or null when it isn't there. Read with every sample, so from the
         * display: a window context would register with the system each time and stay until it is garbage collected.
         */
        fun screenSize(context: Context, display: Int): IntSize? {
            val found = context.getSystemService(DisplayManager::class.java)?.getDisplay(display) ?: return null
            val size = Point()
            @Suppress("DEPRECATION")
            found.getRealSize(size)
            return IntSize(size.x, size.y).takeIf { it.width > 0 && it.height > 0 }
        }

        fun create(
            context: Context,
            core: PowerCore,
            sample: StateFlow<PowerSample>,
            banners: Flow<String>,
            gameName: (String) -> String,
            display: StateFlow<Int>,
            onOverlayVisibleChanged: (Boolean) -> Unit = {},
        ): PowerOverlays {
            val app = context.applicationContext
            val density = ComposeWindowHost.windowContext(app)?.resources?.displayMetrics?.density ?: app.resources.displayMetrics.density
            return PowerOverlays(
                core.state, sample, banners, writesTo(core),
                windows = { on, content -> ComposeWindowHost(app, content, on) },
                notice = { Notices.show(app, it) },
                screen = { screenSize(app, it) },
                insetPx = (24 * density).roundToInt(),
                gameName = gameName,
                display = display,
                onOverlayVisibleChanged = onOverlayVisibleChanged,
            )
        }
    }
}
