package fi.voima.thor.power.overlay

import android.content.Context
import android.view.WindowManager
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import fi.voima.thor.power.facade.PowerCore
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.power.facade.PowerState
import fi.voima.thor.power.games.Banner
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.store.OverlayPosition
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Drives section 10's in-game overlay and quick menu and section 9's banner from the facade's state, sample, banner
 * texts and the helper's shortcut pushes. Each window is added once and then shown and hidden. Run it on the main
 * thread: [start] with a main-thread scope, [stop] to remove the windows.
 */
class PowerOverlays(
    private val state: StateFlow<PowerState>,
    private val sample: StateFlow<PowerSample>,
    private val banners: Flow<String>,
    private val combos: Flow<Unit>,
    private val watchShortcut: (Set<Int>) -> Unit,
    private val writes: PowerWrites,
    private val windows: WindowFactory,
    private val screen: () -> IntSize?,
    /** 24 dp in px: the overlay's default inset and the banner's distance from the top. */
    private val insetPx: Int,
    private val gameName: (String) -> String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val tracker = OverlayTracker()
    private val gate = ComboGate()
    private val preview = MutableStateFlow(false)
    private val _cells = MutableStateFlow<List<OverlayCell>>(emptyList())
    private val _style = MutableStateFlow(OverlayStyle())
    private val _banner = MutableStateFlow("")
    private val _menuOpen = MutableStateFlow(false)

    val cells: StateFlow<List<OverlayCell>> = _cells.asStateFlow()
    val style: StateFlow<OverlayStyle> = _style.asStateFlow()
    val banner: StateFlow<String> = _banner.asStateFlow()
    val menuOpen: StateFlow<Boolean> = _menuOpen.asStateFlow()

    private var overlay: WindowHost? = null
    private var bannerWindow: WindowHost? = null
    private var menu: WindowHost? = null
    private var overlayShown = false
    private var bannerJob: Job? = null
    private var jobs: List<Job> = emptyList()
    private var lastSample = PowerSample()
    private var viewSize = IntSize.Zero
    private var dragged: Offset? = null
    /** Where the last drag ended, until the store's position catches up. */
    private var placed: OverlayPosition? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    fun start(scope: CoroutineScope) {
        if (jobs.isNotEmpty()) return
        val visible = combine(state, preview) { s, p -> OverlayRules.overlayVisible(s, p) }.distinctUntilChanged()
        jobs = listOf(
            scope.launch { visible.collect(::setOverlayVisible) },
            scope.launch {
                visible.flatMapLatest { if (it) sample else emptyFlow() }.collect { s ->
                    lastSample = s
                    tracker.onSample(s, clock())
                    render()
                }
            },
            scope.launch {
                state.collect { s ->
                    if (s.settings.overlayPosition == placed) placed = null
                    tracker.onGame(s.game, clock())
                    if (_menuOpen.value && !OverlayRules.quickMenuAllowed(s)) closeMenu()
                    if (overlayShown) render()
                }
            },
            scope.launch {
                // A restarted helper watches nothing until told again.
                state.map { OverlayRules.shortcutToWatch(it) to (it.helper as? HelperStatus.Up)?.connection }
                    .distinctUntilChanged()
                    .collect { watchShortcut(it.first) }
            },
            scope.launch { combos.collect { onCombo() } },
            scope.launch { banners.collect { showBanner(scope, it) } },
        )
    }

    fun stop() {
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        bannerJob?.cancel()
        watchShortcut(emptySet())
        listOfNotNull(overlay, bannerWindow, menu).forEach { it.remove() }
        overlay = null; bannerWindow = null; menu = null
        overlayShown = false
        _menuOpen.value = false
    }

    /** The Overlay tab's Position preview: the overlay shows over Voimathor and can be dragged. */
    /** Whether the Overlay tab's position preview is showing. */
    val previewing: kotlinx.coroutines.flow.StateFlow<Boolean> get() = preview

    fun setPreview(on: Boolean) {
        preview.value = on
        if (overlayShown) overlay?.update(overlaySpec())
    }

    // ---- Overlay --------------------------------------------------------------------------------------------------

    private fun setOverlayVisible(on: Boolean) {
        if (on == overlayShown) return
        overlayShown = on
        if (on) {
            render()
            val w = overlay ?: windows.create { OverlayContentView() }.also { it.add(overlaySpec()); overlay = it }
            w.update(overlaySpec())
            w.show()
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
        viewSize = size
    }

    private fun position(): OverlayPosition {
        val saved = dragged?.let { OverlayPosition(it.x.roundToInt(), it.y.roundToInt()) }
            ?: placed
            ?: state.value.settings.overlayPosition
            ?: OverlayPosition(insetPx, insetPx)
        val box = screen() ?: return saved
        return OverlayRules.keepOnScreen(saved, viewSize.width, viewSize.height, box.width, box.height)
    }

    private fun overlaySpec(): WindowSpec = position().let { WindowSpec.overlay(it.x, it.y, preview.value) }

    internal fun drag(amount: Offset) {
        val start = dragged ?: position().let { Offset(it.x.toFloat(), it.y.toFloat()) }
        val moved = start + amount
        val box = screen()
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
        placed = p
        writes.apply(PowerWrite.Position(p))
        overlay?.update(overlaySpec())
    }

    private fun render() {
        val s = state.value
        _style.value = OverlayStyle(s.settings.overlayLayout, s.settings.overlaySize, s.settings.overlayOpacity)
        _cells.value = OverlayContent.cells(s.settings.overlayElements, tracker.input(lastSample, s.auto, s.tables, clock()))
        if (overlayShown && dragged == null) overlay?.update(overlaySpec())
    }

    // ---- Banner ---------------------------------------------------------------------------------------------------

    private fun showBanner(scope: CoroutineScope, text: String) {
        if (!state.value.grants.overlay) return
        _banner.value = text
        val w = bannerWindow ?: windows.create { BannerContentView() }.also { it.add(WindowSpec.banner(insetPx)); bannerWindow = it }
        w.show()
        bannerJob?.cancel()
        bannerJob = scope.launch {
            delay(Banner.SHOW_MS)
            w.hide()
        }
    }

    @androidx.compose.runtime.Composable
    private fun BannerContentView() {
        val text by banner.collectAsState()
        BannerView(text)
    }

    // ---- Quick menu -----------------------------------------------------------------------------------------------

    private fun onCombo() {
        if (!gate.accept(clock())) return
        if (_menuOpen.value) closeMenu() else if (OverlayRules.quickMenuAllowed(state.value)) openMenu()
    }

    private fun openMenu() {
        val w = menu ?: windows.create { MenuContentView() }.also { it.add(WindowSpec.quickMenu); menu = it }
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
        val s by state.collectAsState()
        val game = s.game
        if (open && game != null) {
            QuickMenuPanel(gameName(game), QuickMenu.rows(s.settings, game, s.screenHz), ::pick, ::closeMenu)
        }
    }

    companion object {
        /** The facade's writes. */
        fun writesTo(core: PowerCore) = PowerWrites { w ->
            when (w) {
                is PowerWrite.Scope -> core.setQuickMenuScope(w.scope)
                is PowerWrite.Mode -> core.setMode(w.mode)
                is PowerWrite.Share -> core.setFrameShare(w.share)
                is PowerWrite.SetPriority -> core.setPriority(w.priority)
                is PowerWrite.Park -> core.setPark(w.on)
                is PowerWrite.Fan -> core.setFanMode(w.mode)
                is PowerWrite.Overlay -> core.setOverlay(w.on)
                is PowerWrite.Game -> core.saveGame(w.settings)
                PowerWrite.PerGameOn -> core.setPerGame(true)
                is PowerWrite.Position -> core.setOverlayPosition(w.position)
            }
        }

        /** Display 0's size in px, or null when it isn't there. */
        fun topScreen(context: Context): IntSize? {
            val ctx = ComposeWindowHost.windowContext(context) ?: return null
            val b = ctx.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            return IntSize(b.width(), b.height())
        }

        fun create(
            context: Context,
            core: PowerCore,
            sample: StateFlow<PowerSample>,
            banners: Flow<String>,
            combos: Flow<Unit>,
            watchShortcut: (Set<Int>) -> Unit,
            gameName: (String) -> String,
        ): PowerOverlays {
            val app = context.applicationContext
            val density = ComposeWindowHost.windowContext(app)?.resources?.displayMetrics?.density ?: app.resources.displayMetrics.density
            return PowerOverlays(
                core.state, sample, banners, combos, watchShortcut, writesTo(core),
                windows = { content -> ComposeWindowHost(app, content) },
                screen = { topScreen(app) },
                insetPx = (24 * density).roundToInt(),
                gameName = gameName,
            )
        }
    }
}
