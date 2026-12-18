package fi.voima.thor.panel.ui

import android.view.KeyEvent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role

/** Give controller presses the same centred ripple as a tap, including while holding a tile. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.panelClick(
    enabled: Boolean = true,
    canFocus: Boolean = true,
    role: Role = Role.Button,
    color: Color = LocalPanelPalette.current.primary,
    onClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier {
    val source = remember { MutableInteractionSource() }
    var press by remember { mutableStateOf<PressInteraction.Press?>(null) }
    var held by remember { mutableStateOf(false) }
    var center by remember { mutableStateOf(Offset.Zero) }
    return onSizeChanged { center = Offset(it.width / 2f, it.height / 2f) }.onFocusChanged {
        if (!it.hasFocus) {
            press?.let { source.tryEmit(PressInteraction.Cancel(it)) }
            press = null
        }
    }.onPreviewKeyEvent {
        val event = it.nativeKeyEvent
        if (!enabled || !isConfirmKey(event.keyCode)) return@onPreviewKeyEvent false
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    held = false
                    press = PressInteraction.Press(center).also { source.tryEmit(it) }
                } else if (press != null && !held && onLongClick != null) {
                    held = true
                    onLongClick()
                }
            }
            KeyEvent.ACTION_UP -> {
                val down = press ?: return@onPreviewKeyEvent true
                press = null
                source.tryEmit(PressInteraction.Release(down))
                if (!held && !event.isCanceled) onClick()
            }
        }
        true
    }.focusable(enabled && canFocus)
        .focusProperties { this.canFocus = false }
        .combinedClickable(
            interactionSource = source, indication = ripple(color = color), enabled = enabled,
            role = role, onClickLabel = onClickLabel, onLongClick = onLongClick, onClick = onClick,
        )
}
