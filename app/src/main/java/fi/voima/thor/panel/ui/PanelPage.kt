package fi.voima.thor.panel.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.zIndex
import fi.voima.thor.panel.edit.PanelEditState
import fi.voima.thor.panel.model.PanelGrid
import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.panel.model.PlacedPart
import fi.voima.thor.ui.Motion
import kotlin.math.roundToInt

/** Where the cells of [PanelGrid] are on a page of [size] px with [gap] px between parts. */
internal data class PanelGeometry(val size: Size, val gap: Float) {
    val cell = Size((size.width + gap) / PanelGrid.COLUMNS, (size.height + gap) / PanelGrid.ROWS)

    fun rect(p: PlacedPart) = Rect(p.x * cell.width, p.y * cell.height, p.right * cell.width - gap, p.bottom * cell.height - gap)
}

/** Where the finger has what it holds. Read while placing, so following it draws nothing again. */
@Stable
internal class PanelDrag {
    var part by mutableStateOf(Offset.Zero)
    var tile by mutableStateOf(Offset.Zero)
    /** The part as it was picked up, for while the layout has no place for it. */
    var picked by mutableStateOf<PlacedPart?>(null)
}

/** The parts of one page. While the player edits, they move to their new places and the held one follows the finger. */
@Composable
internal fun PanelPage(
    parts: List<PlacedPart>,
    edit: PanelEditState,
    drag: PanelDrag?,
    modifier: Modifier = Modifier,
    entrance: PageEntrance? = null,
    card: @Composable (PanelPart, DpSize) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val geometry = remember(constraints, density) {
            PanelGeometry(Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat()), with(density) { PART_GAP.tdp.toPx() })
        }
        parts.firstOrNull { it.part == edit.moving }?.let { DropPlace(geometry.rect(it)) }
        val far = with(density) { 46.tdp.toPx() }
        val held = edit.moving?.takeIf { m -> parts.none { it.part == m } }?.let { drag?.picked }
        // In the parts' own order, so a move never rebuilds a card.
        for (placed in (if (held != null) parts + held else parts).sortedBy { it.part }) key(placed.part) {
            val rect = geometry.rect(placed)
            val size = with(density) { DpSize(rect.width.toDp(), rect.height.toDp()) }
            val place = if (edit.active && drag != null) {
                Modifier.edited(rect, edit.moving == placed.part, edit.removing, drag).outlined(edit.selected != placed.part)
            } else {
                Modifier.layout { m, _ ->
                    val p = m.measure(rect.constraints())
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        p.placeWithLayer(rect.topLeft.rounded()) {
                            val left = entrance?.left(rect, geometry.size, far) ?: return@placeWithLayer
                            translationX = left.x
                            translationY = left.y
                        }
                    }
                }
            }
            Box(place.testTag("part_" + placed.part.key)) { card(placed.part, size) }
        }
    }
}

/** Marks a part as one that can be moved. It travels with the card. */
@Composable
private fun Modifier.outlined(on: Boolean): Modifier {
    if (!on) return this
    val accent = LocalPanelPalette.current.accent.copy(alpha = 0.35f)
    return drawWithContent {
        drawContent()
        drawRoundRect(accent, cornerRadius = CornerRadius(20.tdp.toPx()), style = Stroke(1.5f * 1.tdp.toPx()))
    }
}

/** Where the held part lands, under the cards. */
@Composable
private fun DropPlace(rect: Rect) {
    val accent = LocalPanelPalette.current.accent
    Canvas(Modifier.fillMaxSize()) {
        val tdp = 1.tdp.toPx()
        val corner = CornerRadius(20 * tdp)
        drawRoundRect(accent.copy(alpha = 0.16f), rect.topLeft, rect.size, corner)
        drawRoundRect(
            accent.copy(alpha = 0.7f), rect.topLeft, rect.size, corner,
            style = Stroke(2 * tdp, pathEffect = PathEffect.dashPathEffect(floatArrayOf(7 * tdp, 6 * tdp))),
        )
    }
}

@Composable
private fun Modifier.edited(rect: Rect, held: Boolean, removing: Boolean, drag: PanelDrag): Modifier {
    val shown = remember { Animatable(rect, Rect.VectorConverter) }
    var wasHeld by remember { mutableStateOf(false) }
    LaunchedEffect(rect, held) {
        // Let go: the card travels from the finger to its place.
        if (!held && wasHeld) shown.snapTo(Rect(drag.part, shown.value.size))
        wasHeld = held
        shown.animateTo(rect, Motion.travel())
    }
    // Up into the hand with a small bounce, and down with one.
    val lift = animateFloatAsState(if (held) 1f else 0f, Motion.lift(), label = "lift")
    val shrunk = animateFloatAsState(if (held && removing) 1f else 0f, Motion.slide(), label = "shrunk")
    val lean = rememberLean(held) { drag.part }
    val above by remember(held) { derivedStateOf { held || lift.value > 0.02f } }
    val size by remember { derivedStateOf { shown.value.constraints() } }
    return zIndex(if (above) 1f else 0f).layout { m, c ->
        val p = m.measure(size)
        layout(c.maxWidth, c.maxHeight) {
            placeFreely(p, if (held) drag.part else shown.value.topLeft, moving = held || shown.isRunning) {
                val scale = 1f + 0.05f * lift.value - 0.60f * shrunk.value
                scaleX = scale
                scaleY = scale
                rotationZ = lean()
                alpha = (1f - 0.2f * shrunk.value).coerceIn(0f, 1f)
            }
        }
    }
}

/** Between two pixels while it moves, and on whole ones at rest, where text has to be sharp. */
internal fun Placeable.PlacementScope.placeFreely(p: Placeable, at: Offset, moving: Boolean, layer: GraphicsLayerScope.() -> Unit = {}) {
    val whole = at.rounded()
    p.placeWithLayer(whole) {
        if (moving) {
            translationX = at.x - whole.x
            translationY = at.y - whole.y
        }
        layer()
    }
}

private fun Rect.constraints() = Constraints.fixed(width.roundToInt().coerceAtLeast(0), height.roundToInt().coerceAtLeast(0))

internal fun Offset.rounded() = IntOffset(x.roundToInt(), y.roundToInt())

internal const val PART_GAP = 10
