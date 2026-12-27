package fi.voima.thor.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.positionChangedIgnoreConsumed
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import fi.voima.thor.ui.Motion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * A light tint over the element from the first moment a finger or the A button is on it. On a page that scrolls Android tells
 * about a touch only after a moment, so this follows the finger itself. It lives outside composition: a row at rest costs nothing.
 */
internal data class PressMark(val presses: InteractionSource, val shape: Shape, val outset: DpSize, val ink: Color) :
    ModifierNodeElement<PressMarkNode>() {
    override fun create() = PressMarkNode(this)
    override fun update(node: PressMarkNode) = node.take(this)
}

internal class PressMarkNode(private var mark: PressMark) : Modifier.Node(), DrawModifierNode, PointerInputModifierNode {
    private var shown = Animatable(0f)
    private var pressed = false
    private var finger = false
    private var button = false
    private var listening: Job? = null

    /** How much of the tint shows, 0 to 1. */
    internal val level: Float get() = shown.value

    /** A list can use the same node for another row, and leaving the page stops the fade halfway. */
    override fun onAttach() {
        shown = Animatable(0f)
        pressed = false
        finger = false
        button = false
        listen()
    }

    fun take(next: PressMark) {
        val other = next.presses !== mark.presses
        mark = next
        if (other && isAttached) listen()
    }

    private fun listen() {
        listening?.cancel()
        listening = coroutineScope.launch {
            mark.presses.interactions.collect {
                when (it) {
                    is PressInteraction.Press -> { button = true; change() }
                    // Without the focus the row never hears that the button came up: the release goes to the row that has it.
                    is PressInteraction.Release, is PressInteraction.Cancel, is FocusInteraction.Unfocus -> { button = false; change() }
                }
            }
        }
    }

    private fun change() {
        val now = finger || button
        if (pressed == now) return
        // Kept here and not read from the animation, which starts later: a quick tap is over by then, and its tint would stay.
        pressed = now
        coroutineScope.launch { if (now) shown.snapTo(1f) else shown.animateTo(0f, Motion.answer()) }
    }

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        val first = pointerEvent.changes.firstOrNull() ?: return
        when {
            pass == PointerEventPass.Main && first.changedToDown() -> { finger = true; change() }
            // Last in line, so a scroll that started has taken the event by now.
            pass == PointerEventPass.Final && finger &&
                (!first.pressed || first.isConsumed && first.positionChangedIgnoreConsumed() || first.isOutOfBounds(bounds, Size.Zero)) -> {
                finger = false
                change()
            }
        }
    }

    override fun onCancelPointerInput() { finger = false; change() }

    override fun ContentDrawScope.draw() {
        drawContent()
        val much = shown.value
        if (much == 0f) return
        val ox = mark.outset.width.toPx()
        val oy = mark.outset.height.toPx()
        val area = Size(size.width + 2 * ox, size.height + 2 * oy)
        translate(-ox, -oy) { drawOutline(mark.shape.createOutline(area, layoutDirection, this), mark.ink, alpha = 0.09f * much) }
    }
}
