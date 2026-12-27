package fi.voima.thor.panel.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import fi.voima.thor.ui.Motion

/** What brings a dialog's card in. */
internal val LocalDialogArrival = compositionLocalOf<Modifier> { Modifier }

/**
 * The dialogs come in and go out here. What leaves is only a picture of the last dialog: it is out of the way of the next touch
 * at once.
 */
@Composable
internal fun <T : Any> PanelDialogStage(dialog: T?, content: @Composable (T) -> Unit) {
    val shown = remember { Animatable(if (dialog != null) 1f else 0f) }
    LaunchedEffect(dialog != null) {
        if (dialog != null) shown.animateTo(1f, Motion.enter()) else shown.animateTo(0f, Motion.exit())
    }
    val fading by remember { derivedStateOf { shown.value > 0f } }
    if (dialog == null && !fading) return
    val picture = rememberGraphicsLayer()
    Box(
        Modifier.fillMaxSize().drawWithContent {
            // Only a hardware canvas can draw a recorded picture.
            if (!drawContext.canvas.nativeCanvas.isHardwareAccelerated) return@drawWithContent drawContent()
            if (dialog != null) picture.record { this@drawWithContent.drawContent() }
            // The first picture after the tap already shows some of it.
            picture.alpha = if (dialog != null) maxOf(shown.value, 0.2f) else shown.value
            drawLayer(picture)
        },
    ) {
        if (dialog == null) return@Box
        val card = remember { Modifier.graphicsLayer { (0.94f + 0.06f * shown.value).let { scaleX = it; scaleY = it } } }
        CompositionLocalProvider(LocalDialogArrival provides card) { content(dialog) }
    }
}
