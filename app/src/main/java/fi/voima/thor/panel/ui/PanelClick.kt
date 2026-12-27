package fi.voima.thor.panel.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangedIgnoreConsumed
import androidx.compose.ui.semantics.Role

/**
 * A tap or a hold with the panel's ripple, which shows at once: Android holds a touch back for a moment inside anything that
 * scrolls, so the ripple follows the finger itself. The panel is touch only, so nothing on it takes the focus: Android gives it
 * to a window that opens after the D-pad was used, and it would stay marked until the first touch.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.panelClick(
    enabled: Boolean = true,
    role: Role = Role.Button,
    color: Color = LocalPanelPalette.current.primary,
    onClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier {
    val source = remember { MutableInteractionSource() }
    return indication(source, ripple(color = color))
        .focusProperties { canFocus = false }
        .combinedClickable(
            interactionSource = null, indication = null, enabled = enabled,
            role = role, onClickLabel = onClickLabel, onLongClick = onLongClick, onClick = onClick,
        )
        .then(if (enabled) Modifier.pointerInput(source) { showPresses(source) } else Modifier)
}

/** Follows each finger from its first touch until it lifts, leaves or starts to scroll. It takes nothing away from the click. */
internal suspend fun PointerInputScope.showPresses(source: MutableInteractionSource) = awaitEachGesture {
    val down = awaitFirstDown()
    val press = PressInteraction.Press(down.position).also { source.tryEmit(it) }
    var lifted = false
    try {
        while (true) {
            // Last in line, so a scroll that started has taken the event by now.
            val finger = awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull { it.id == down.id } ?: break
            if (finger.changedToUpIgnoreConsumed()) { lifted = true; break }
            if (finger.positionChangedIgnoreConsumed() && finger.isConsumed || finger.isOutOfBounds(size, extendedTouchPadding)) break
        }
    } finally {
        source.tryEmit(if (lifted) PressInteraction.Release(press) else PressInteraction.Cancel(press))
    }
}
