package fi.voima.thor.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.em
import fi.voima.thor.core.settings.ButtonLook
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.replay.CaptureShortcuts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What the player sees on each button. A code says what games get; the same code sits in another place in Xbox mode, and
 * the player's Thor has the print or the stickers of [look] there.
 */
data class FaceButtons(val look: ButtonLook = ButtonLook.NINTENDO, val style: ControllerStyle = ControllerStyle.ODIN) {
    fun name(code: Int): String = printed(look, code)?.toString() ?: CaptureShortcuts.LABELS[code] ?: "$code"

    /** The letter on it, or null when it has none. PlayStation's signs count as Xbox's letters in the same places: ✕ is A. */
    fun letter(code: Int): Char? = printed(if (look == ButtonLook.PLAYSTATION) ButtonLook.XBOX else look, code)

    private fun printed(look: ButtonLook, code: Int): Char? =
        look.print.getOrNull((if (style == ControllerStyle.XBOX) XBOX_PLACES else NINTENDO_PLACES).indexOf(code))

    /** "Select + Start", in chip order. */
    fun label(codes: Set<Int>): String = CaptureShortcuts.label(codes, ::name)

    companion object {
        const val A = 304
        const val B = 305
        const val X = 307
        const val Y = 308

        /** The codes at the bottom, right, left and top, as [ButtonLook.print] has them. */
        private val NINTENDO_PLACES = listOf(B, A, Y, X)
        private val XBOX_PLACES = listOf(A, B, X, Y)
    }
}

/**
 * The names to show now. AYN's settings and the panel can change the layout too, so it is read again with each page. An app's
 * own layout doesn't count: it is gone once the player leaves that app, and shortcuts keep to the same buttons in it.
 */
@Composable
fun faceButtons(): FaceButtons {
    val ctx = LocalContext.current
    val settings = remember(ctx) { VoimaSettings.get(ctx) }
    val controls = remember(ctx) { PanelRuntime.get(ctx).controls }
    LaunchedEffect(controls) { withContext(Dispatchers.IO) { controls.refreshControllerStyle() } }
    val look = settings.state.collectAsState().value.buttonLook
    val state by controls.state.collectAsState()
    val own by remember(ctx) { VoimaPower.of(ctx) }.ownButtons.collectAsState()
    return FaceButtons(look, own ?: state.controllerStyle)
}

/** PlayStation's shapes, drawn as heavy as the letters around them: the system font has them small and thin. */
internal val BUTTON_SHAPES = ButtonLook.PLAYSTATION.print

internal fun shapedText(text: String) = buildAnnotatedString {
    text.forEach { if (it in BUTTON_SHAPES) appendInlineContent(it.toString(), it.toString()) else append(it) }
}

internal fun buttonShapes(color: Color): Map<String, InlineTextContent> = BUTTON_SHAPES.associate { shape ->
    shape.toString() to InlineTextContent(Placeholder(0.86.em, 0.86.em, PlaceholderVerticalAlign.TextCenter)) {
        Canvas(Modifier.fillMaxSize()) {
            val line = Stroke(size.width * 0.16f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val near = size.width * 0.1f
            val far = size.width - near
            when (shape) {
                '○' -> drawCircle(color, size.width / 2 - near, style = line)
                '□' -> drawPath(polygon(listOf(Offset(near, near), Offset(far, near), Offset(far, far), Offset(near, far))), color, style = line)
                '△' -> drawPath(polygon(listOf(Offset(size.width / 2, near), Offset(far, far * 0.94f), Offset(near, far * 0.94f))), color, style = line)
                else -> {
                    drawLine(color, Offset(near, near), Offset(far, far), line.width, StrokeCap.Round)
                    drawLine(color, Offset(far, near), Offset(near, far), line.width, StrokeCap.Round)
                }
            }
        }
    }
}

private fun polygon(points: List<Offset>) = Path().apply {
    moveTo(points[0].x, points[0].y)
    points.drop(1).forEach { lineTo(it.x, it.y) }
    close()
}
