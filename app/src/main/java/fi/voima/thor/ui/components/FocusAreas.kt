@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package fi.voima.thor.ui.components

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import kotlin.math.abs

/**
 * Shared directional navigation for the app:
 * - The screen is divided into areas ([FocusArea]): header, side menu, tabs, sub-page header, content, dialogs, footer.
 * - Inside a horizontal row or multi-row grid ([FocusGrid] / [FocusStrip] / [FocusFlowRow]), Left and Right stay on
 *   that visual row and stop at both ends while the stick or D-pad is held.
 * - Leaving an area takes a new push (repeatCount == 0) at its edge and always goes to the configured neighbour.
 * - Coming back to an area or choice row returns to the item that was focused there.
 */

private val DirectionKeys = setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)
private val DirectionalMoves = setOf(FocusDirection.Left, FocusDirection.Right, FocusDirection.Up, FocusDirection.Down)

/** Tracks whether the current directional key event is a held repeat, so edges stop repeats and only exit on a fresh push. */
internal class DirectionHoldState {
    var held: Boolean = false
        private set

    fun observe(e: KeyEvent): Boolean {
        if (e.key !in DirectionKeys) return false
        when (e.type) {
            KeyEventType.KeyDown -> held = e.nativeKeyEvent.repeatCount > 0
            KeyEventType.KeyUp -> held = false
        }
        return false
    }
}

internal val LocalDirectionHold = compositionLocalOf<DirectionHoldState?> { null }

/** Installs directional hold tracking for a window (the main shell, a dialog, or setup). */
@Composable
internal fun WithFocusNavigation(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val hold = remember { DirectionHoldState() }
    CompositionLocalProvider(LocalDirectionHold provides hold) {
        Box(modifier.onPreviewKeyEvent(hold::observe), propagateMinConstraints = true) { content() }
    }
}

/** Stable handle for a [FocusArea], so neighbours can enter it deterministically without hijacking explicit child focus. */
internal class FocusAreaHandle {
    val requester = FocusRequester()
    internal var controller: FocusAreaController? = null

    /** Focuses the area's remembered, default, or visual first control. */
    fun focus(): Boolean {
        val target = resolve()
        return if (target === FocusRequester.Cancel || target === FocusRequester.Default) false
        else runCatching { target.requestFocus(); true }.getOrDefault(false)
    }

    internal fun resolve(direction: FocusDirection = FocusDirection.Enter): FocusRequester =
        controller?.resolveEnter(direction) ?: FocusRequester.Cancel
}

@Composable
internal fun rememberFocusArea(): FocusAreaHandle = remember { FocusAreaHandle() }

/** Where a fresh push at an area's edge leads. */
@Immutable
internal sealed interface FocusAreaTarget {
    /** Edge stops focus; nothing is reachable beyond it. */
    data object Wall : FocusAreaTarget
    /** Enters another [FocusArea], restoring where the player was there (or its first/default item). */
    data class Area(val handle: FocusAreaHandle) : FocusAreaTarget
    /** Focuses one specific control directly (such as the currently selected rail destination). */
    data class Node(val requester: FocusRequester) : FocusAreaTarget
    /** Tries each area in order and enters the first one that currently has a focusable control. */
    data class FirstReady(val areas: List<FocusAreaHandle>) : FocusAreaTarget

    fun resolve(direction: FocusDirection): FocusRequester = when (this) {
        Wall -> FocusRequester.Cancel
        is Area -> handle.resolve(direction)
        is Node -> requester
        is FirstReady -> areas.firstOrNull { it.controller?.hasFocusable() == true }?.resolve(direction) ?: FocusRequester.Cancel
    }
}

/** Deterministic neighbour areas reached by a new push at each edge. Default is [FocusAreaTarget.Wall] on all four sides. */
@Immutable
internal data class AreaEdges(
    val left: FocusAreaTarget = FocusAreaTarget.Wall,
    val right: FocusAreaTarget = FocusAreaTarget.Wall,
    val up: FocusAreaTarget = FocusAreaTarget.Wall,
    val down: FocusAreaTarget = FocusAreaTarget.Wall,
) {
    fun target(direction: FocusDirection): FocusAreaTarget = when (direction) {
        FocusDirection.Left -> left
        FocusDirection.Right -> right
        FocusDirection.Up -> up
        FocusDirection.Down -> down
        else -> FocusAreaTarget.Wall
    }
}

internal val LocalAreaEdges = compositionLocalOf { AreaEdges() }

/**
 * Tracks the focusable members (or nested sub-areas / grids) of a [FocusArea] so entering returns to the last focused
 * item (or the area's default / visual top-left focusable target on first entry), and exiting obeys walls and held stops.
 */
internal class FocusAreaController(
    val requester: FocusRequester,
    val parent: FocusAreaController?,
) {
    private class Slot(
        val requester: FocusRequester,
        val ready: () -> Boolean,
        val topLeft: () -> Rect,
        val resolve: (FocusDirection) -> FocusRequester,
    )

    var edges: AreaEdges = AreaEdges()
    var defaultTarget: (() -> FocusRequester?)? = null

    private val members = LinkedHashMap<Any, Slot>()
    private val byRequester = HashMap<FocusRequester, Slot>()
    private val memberBounds = HashMap<Any, Rect>()
    private val memberPlaces = HashMap<Any, LayoutCoordinates>()
    var lastFocused: FocusRequester? = null
        private set

    fun hasFocusable(): Boolean = members.values.any { it.ready() }

    fun topLeftBounds(): Rect =
        members.values.asSequence()
            .filter { it.ready() }
            .map { it.topLeft() }
            .filter { !it.isEmpty }
            .minWithOrNull(TopLeftOrder) ?: Rect.Zero

    fun registerMember(key: Any, target: FocusRequester) {
        val slot = Slot(target, { memberPlaces[key].onScreen() }, { memberBounds[key] ?: Rect.Zero }, { target })
        members[key] = slot
        byRequester[target] = slot
    }

    fun updateMemberBounds(key: Any, bounds: Rect, place: LayoutCoordinates? = null) {
        memberBounds[key] = bounds
        if (place != null) memberPlaces[key] = place
    }

    fun registerGrid(grid: FocusGrid) {
        val slot = Slot(grid.requester, { grid.hasItems }, { grid.topLeftBounds() }, { grid.enterTarget() })
        members[grid] = slot
        byRequester[grid.requester] = slot
    }

    fun registerSubArea(child: FocusAreaController) {
        val slot = Slot(child.requester, { child.hasFocusable() }, { child.topLeftBounds() }, { dir -> child.resolveEnter(dir) })
        members[child] = slot
        byRequester[child.requester] = slot
    }

    fun unregister(key: Any) {
        memberBounds.remove(key)
        memberPlaces.remove(key)
        val removed = members.remove(key) ?: return
        byRequester.remove(removed.requester)
        if (lastFocused === removed.requester) lastFocused = null
    }

    fun onMemberFocused(target: FocusRequester) {
        lastFocused = target
        parent?.onMemberFocused(requester)
    }

    /** Resolves down to the concrete leaf requester to focus when entering this area. */
    fun resolveEnter(direction: FocusDirection = FocusDirection.Enter): FocusRequester {
        val remembered = lastFocused?.let { byRequester[it] }?.takeIf { it.ready() }
        if (remembered != null) return remembered.resolve(direction)
        defaultTarget?.invoke()?.let { return byRequester[it]?.resolve(direction) ?: it }
        val ready = members.values.filter { it.ready() }
        if (ready.isEmpty()) return FocusRequester.Cancel
        // Visual top-left order handles subcomposed sections (BoxWithConstraints) that compose after siblings below them.
        val first = ready.filter { !it.topLeft().isEmpty }.minWithOrNull(compareBy(TopLeftOrder) { it.topLeft() })
            ?: ready.first()
        return first.resolve(direction)
    }

    /** Target to move to when leaving this area in [direction]; cancels while held or when walled. */
    fun exitTarget(direction: FocusDirection, held: Boolean): FocusRequester {
        // Only directional moves obey area walls; programmatic requestFocus() (FocusDirection.Exit) must not be blocked.
        if (direction !in DirectionalMoves) return FocusRequester.Default
        if (held) return FocusRequester.Cancel
        return edges.target(direction).resolve(direction)
    }
}

/**
 * A control that leaves the composition is gone before it is unregistered, and Compose looks for a new place for the focus in
 * between. Asking for one that is gone throws.
 */
private fun LayoutCoordinates?.onScreen(): Boolean = this == null || isAttached

private val TopLeftOrder = Comparator<Rect> { a, b ->
    // Group items on the same horizontal line (within 12 px) so leftmost wins on a row.
    val dy = a.top - b.top
    if (abs(dy) > 12f) dy.compareTo(0f) else a.left.compareTo(b.left)
}

internal val LocalFocusArea = compositionLocalOf<FocusAreaController?> { null }

/**
 * A focus section of the screen: walls off unintended directions, stops held movement at its edges, exits to [edges]
 * on a new push at an edge, and restores focus to where the player last was when returning.
 */
@Composable
internal fun FocusArea(
    handle: FocusAreaHandle = rememberFocusArea(),
    edges: AreaEdges = AreaEdges(),
    defaultTarget: (() -> FocusRequester?)? = null,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val parent = LocalFocusArea.current
    val hold = LocalDirectionHold.current
    val controller = remember(handle, parent) { FocusAreaController(handle.requester, parent) }
    controller.edges = edges
    controller.defaultTarget = defaultTarget
    DisposableEffect(handle, parent, controller) {
        handle.controller = controller
        parent?.registerSubArea(controller)
        onDispose {
            if (handle.controller === controller) handle.controller = null
            parent?.unregister(controller)
        }
    }
    CompositionLocalProvider(LocalFocusArea provides controller, LocalAreaEdges provides edges) {
        Box(
            modifier
                .focusRequester(handle.requester)
                .focusProperties {
                    // Explicit child.requestFocus() enters with FocusDirection.Enter and must keep its own target.
                    enter = { dir ->
                        if (dir == FocusDirection.Enter) FocusRequester.Default
                        else controller.resolveEnter(dir)
                    }
                    exit = { dir -> controller.exitTarget(dir, hold?.held == true) }
                }
                .focusGroup(),
            propagateMinConstraints = true,
        ) {
            content()
        }
    }
}

/**
 * Registers a focusable node with its enclosing [FocusArea] and [FocusGrid] (when inside one).
 * [selected] marks the preferred entry item of a choice strip before the player has focused anything in it.
 */
@Composable
internal fun Modifier.focusMember(enabled: Boolean = true, selected: Boolean = false): Modifier {
    val area = LocalFocusArea.current
    val grid = LocalFocusGrid.current
    if (area == null && grid == null) return this
    val key = remember { Any() }
    val req = remember { FocusRequester() }
    DisposableEffect(area, grid, enabled) {
        if (enabled) {
            if (grid != null) grid.register(key, req, selected) else area?.registerMember(key, req)
        }
        onDispose {
            if (grid != null) grid.unregister(key) else area?.unregister(key)
        }
    }
    if (enabled && grid != null) grid.setSelected(key, selected)
    return this
        .focusRequester(req)
        .onPlaced { coords ->
            if (enabled) {
                val bounds = Rect(coords.positionInRoot(), Size(coords.size.width.toFloat(), coords.size.height.toFloat()))
                if (grid != null) grid.updateBounds(key, bounds, coords) else area?.updateMemberBounds(key, bounds, coords)
            }
        }
        .onFocusChanged { state ->
            if (state.isFocused) {
                if (grid != null) grid.onFocused(key)
                area?.onMemberFocused(grid?.requester ?: req)
            }
        }
}

/**
 * Constrained horizontal row or multi-row grid inside a [FocusArea]:
 * - Left and Right move strictly along the current visual row (matching Y overlap) and stop at both ends while held.
 * - A new push at the left or right edge asks the enclosing [FocusArea] to exit (e.g. Left to rail, Right cancels).
 * - Up and Down move row-by-row inside the grid without skipping a row, and exit vertically at the top/bottom row.
 * - Entering vertically restores the last focused item in the grid, or its selected/first item.
 */
internal class FocusGrid(val requester: FocusRequester) {
    internal class Entry(val requester: FocusRequester, var bounds: Rect = Rect.Zero, var selected: Boolean = false) {
        var place: LayoutCoordinates? = null
    }

    private val entries = LinkedHashMap<Any, Entry>()
    private var lastFocusedKey: Any? = null

    private val there get() = entries.values.filter { it.place.onScreen() }

    val hasItems: Boolean get() = entries.values.any { it.place.onScreen() }

    fun topLeftBounds(): Rect =
        entries.values.asSequence().map { it.bounds }.filter { !it.isEmpty }.minWithOrNull(TopLeftOrder) ?: Rect.Zero

    fun register(key: Any, req: FocusRequester, selected: Boolean) {
        entries.getOrPut(key) { Entry(req, selected = selected) }.selected = selected
    }

    fun setSelected(key: Any, selected: Boolean) {
        entries[key]?.selected = selected
    }

    fun unregister(key: Any) {
        entries.remove(key)
        if (lastFocusedKey == key) lastFocusedKey = null
    }

    fun updateBounds(key: Any, bounds: Rect, place: LayoutCoordinates? = null) {
        val entry = entries[key] ?: return
        entry.bounds = bounds
        if (place != null) entry.place = place
    }

    fun onFocused(key: Any) {
        lastFocusedKey = key
    }

    fun enterTarget(): FocusRequester {
        lastFocusedKey?.let { entries[it] }?.takeIf { it.place.onScreen() }?.let { return it.requester }
        val there = there
        there.firstOrNull { it.selected }?.let { return it.requester }
        val first = there.filter { !it.bounds.isEmpty }.minWithOrNull(compareBy(TopLeftOrder) { it.bounds })
            ?: there.firstOrNull()
        return first?.requester ?: FocusRequester.Default
    }

    fun handleKey(e: KeyEvent, area: FocusAreaController?, edges: AreaEdges): Boolean {
        if (e.type != KeyEventType.KeyDown) return false
        val key = e.key
        if (key !in DirectionKeys) return false
        val current = lastFocusedKey?.let { entries[it] } ?: return false
        val cur = current.bounds
        if (cur.isEmpty) return false
        val live = entries.values.filter { !it.bounds.isEmpty }
        if (live.isEmpty()) return false

        return when (key) {
            Key.DirectionLeft, Key.DirectionRight -> {
                val row = live.filter { sameRow(it.bounds, cur) }.sortedBy { it.bounds.left }
                val idx = row.indexOf(current)
                if (idx < 0) return false
                val nextIdx = if (key == Key.DirectionLeft) idx - 1 else idx + 1
                if (nextIdx in row.indices) {
                    runCatching { row[nextIdx].requester.requestFocus() }
                    true
                } else {
                    val held = e.nativeKeyEvent.repeatCount > 0
                    if (!held) {
                        val dir = if (key == Key.DirectionLeft) FocusDirection.Left else FocusDirection.Right
                        val target = area?.exitTarget(dir, held = false) ?: edges.target(dir).resolve(dir)
                        if (target !== FocusRequester.Cancel && target !== FocusRequester.Default) {
                            runCatching { target.requestFocus() }
                        }
                    }
                    // Always consume at the edge so Compose's 2D search cannot jump diagonally to another row or area.
                    true
                }
            }
            Key.DirectionUp, Key.DirectionDown -> {
                val up = key == Key.DirectionUp
                val candidates = live.filter {
                    if (up) it.bounds.bottom <= cur.top + 2f else it.bounds.top >= cur.bottom - 2f
                }
                if (candidates.isEmpty()) {
                    // At the top or bottom row of this grid: let normal vertical traversal move to the next row or area exit.
                    false
                } else {
                    val nearestY = if (up) candidates.maxOf { it.bounds.center.y } else candidates.minOf { it.bounds.center.y }
                    val adjRow = candidates.filter { abs(it.bounds.center.y - nearestY) <= maxOf(it.bounds.height, 1f) * 0.5f }
                    val target = adjRow.minByOrNull { abs(it.bounds.center.x - cur.center.x) } ?: return false
                    runCatching { target.requester.requestFocus() }
                    true
                }
            }
            else -> false
        }
    }

    private fun sameRow(a: Rect, b: Rect): Boolean {
        val overlap = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        val minH = minOf(a.height, b.height)
        return minH > 0f && overlap >= minH * 0.4f
    }
}

internal val LocalFocusGrid = compositionLocalOf<FocusGrid?> { null }

/**
 * Wraps a horizontal row or multi-row grid of focusable items so Left and Right stay on each visual row, stop at
 * edges while held, and exit cleanly to the enclosing [FocusArea]'s neighbour on a new push.
 */
@Composable
internal fun FocusStrip(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val area = LocalFocusArea.current
    val edges = LocalAreaEdges.current
    val req = remember { FocusRequester() }
    val grid = remember(req) { FocusGrid(req) }
    DisposableEffect(area, grid) {
        area?.registerGrid(grid)
        onDispose { area?.unregister(grid) }
    }
    CompositionLocalProvider(LocalFocusGrid provides grid) {
        Box(
            modifier
                .onKeyEvent { e -> grid.handleKey(e, area, edges) }
                .focusRequester(req)
                .focusProperties {
                    // Only redirect directional entries so explicit child.requestFocus() keeps its target.
                    enter = { dir ->
                        if (dir == FocusDirection.Enter || !grid.hasItems) FocusRequester.Default
                        else grid.enterTarget()
                    }
                }
                .focusGroup(),
            propagateMinConstraints = true,
        ) {
            content()
        }
    }
}

/** A [FlowRow] whose wrapped lines keep Left and Right inside each visual line and move cleanly row by row on Up/Down. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FocusFlowRow(
    modifier: Modifier = Modifier,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    maxItemsInEachRow: Int = Int.MAX_VALUE,
    content: @Composable FlowRowScope.() -> Unit,
) {
    FocusStrip(modifier) {
        FlowRow(
            horizontalArrangement = horizontalArrangement,
            verticalArrangement = verticalArrangement,
            maxItemsInEachRow = maxItemsInEachRow,
            content = content,
        )
    }
}
