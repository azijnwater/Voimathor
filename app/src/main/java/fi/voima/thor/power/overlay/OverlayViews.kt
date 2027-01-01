package fi.voima.thor.power.overlay

import fi.voima.thor.R
import fi.voima.thor.core.str
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fi.voima.thor.power.store.OverlayLayout
import fi.voima.thor.ui.components.ChipShape
import fi.voima.thor.ui.components.RowIcon
import fi.voima.thor.ui.components.Card
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.theme.LeftToRight
import fi.voima.thor.ui.theme.Mono
import fi.voima.thor.ui.theme.Nunito
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType

/** How the overlay looks: the layout, size and background opacity. */
data class OverlayStyle(val layout: OverlayLayout = OverlayLayout.ONE_LINE, val sizePercent: Int = 100, val opacityPercent: Int = 85)

/**
 * The overlay sits on a dark scrim over any game, light or dark, so it has its own colours: light text, and warn and
 * hot tones bright enough to read on near-black (amber 11.7:1, red 6.8:1 on #101216).
 */
private object Scrim {
    val Background = Color(0xFF101216)
    val Text = Color(0xFFF2F3F5)
    val Muted = Color(0xFFA9AEB8)
    val Warn = Color(0xFFFFC24D)
    val Hot = Color(0xFFFF6B6B)
}

private fun Tone.color(): Color = when (this) {
    Tone.NORMAL -> Scrim.Text
    Tone.WARN -> Scrim.Warn
    Tone.HOT -> Scrim.Hot
}

/**
 * The in-game overlay. [onDrag] is set only while it can be dragged (the Overlay tab's preview) and gets how far the
 * pointer is from where it grabbed the overlay, in px; [onSize] reports the drawn size in px so a drag keeps it on
 * screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OverlayPanel(
    cells: List<OverlayCell>,
    style: OverlayStyle,
    modifier: Modifier = Modifier,
    onSize: (IntSize) -> Unit = {},
    onDrag: ((Offset) -> Unit)? = null,
    onDragEnd: () -> Unit = {},
) {
    val k = style.sizePercent / 100f
    val label = LeftToRight.copy(fontFamily = Nunito, fontWeight = FontWeight(800), fontSize = (11 * k).sp, lineHeight = (14 * k).sp, color = Scrim.Muted)
    val value = LeftToRight.copy(fontFamily = Mono, fontWeight = FontWeight(500), fontSize = (14 * k).sp, lineHeight = (18 * k).sp, color = Scrim.Text)
    // The window follows the finger, so moves are measured from the grab point, not from the last event.
    val drag = if (onDrag == null) Modifier else Modifier.pointerInput(Unit) {
        var grab = Offset.Zero
        detectDragGestures(onDragStart = { grab = it }, onDragEnd = onDragEnd, onDragCancel = onDragEnd) { change, _ ->
            change.consume()
            onDrag(change.position - grab)
        }
    }
    val shape = RoundedCornerShape((10 * k).dp)
    val window = remember(style, cells.map { it.element }) { keepWidest() }
    val box = modifier
        .then(window)
        .onSizeChanged(onSize)
        .then(drag)
        .background(Scrim.Background.copy(alpha = style.opacityPercent / 100f), shape)
        .padding(horizontal = (10 * k).dp, vertical = (5 * k).dp)
    if (style.layout == OverlayLayout.ONE_LINE) {
        FlowRow(box, horizontalArrangement = Arrangement.spacedBy((12 * k).dp), verticalArrangement = Arrangement.spacedBy((2 * k).dp)) {
            cells.forEach { c ->
                Row(Modifier.height((20 * k).dp), verticalAlignment = Alignment.CenterVertically) {
                    Txt(c.label, style = label, maxLines = 1)
                    Spacer(Modifier.width((5 * k).dp))
                    Value(c, label, value, k)
                }
            }
        }
    } else {
        val line = Modifier.height((20 * k).dp)
        Row(box) {
            Column(horizontalAlignment = Alignment.End) {
                cells.forEach { Box(line, contentAlignment = Alignment.CenterEnd) { Txt(it.label, style = label, maxLines = 1) } }
            }
            Spacer(Modifier.width((7 * k).dp))
            Column {
                cells.forEach { Box(line, contentAlignment = Alignment.CenterStart) { Value(it, label, value, k) } }
            }
        }
    }
}

/**
 * Asks for the largest size so far, with the content as it is in the top left corner. For every other size the system
 * gives the window a new surface and measures all texts again, and a digit comes or goes every few seconds.
 */
private fun keepWidest(): Modifier {
    var widest = IntSize.Zero
    return Modifier.layout { content, limits ->
        val c = content.measure(limits.copy(minWidth = 0, minHeight = 0))
        widest = IntSize(maxOf(widest.width, c.width), maxOf(widest.height, c.height))
        layout(limits.constrainWidth(widest.width), limits.constrainHeight(widest.height)) { c.place(0, 0) }
    }
}

@Composable
private fun Value(c: OverlayCell, label: TextStyle, value: TextStyle, k: Float) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Txt(c.value, style = value.copy(color = c.tone.color()), maxLines = 1)
        c.trend?.let { t ->
            Spacer(Modifier.width((8 * k).dp))
            Txt(str(R.string.t_1_low), style = label, maxLines = 1)
            Spacer(Modifier.width((5 * k).dp))
            Txt(t.low, style = value, maxLines = 1)
            Spacer(Modifier.width((8 * k).dp))
            TrendLine(t.line, Modifier.size(width = (48 * k).dp, height = (14 * k).dp))
        }
    }
}

@Composable
private fun TrendLine(points: List<Double>, modifier: Modifier) {
    val accent = Voima.Accent
    Canvas(modifier) {
        if (points.size < 2) return@Canvas
        val lo = points.min()
        val span = (points.max() - lo).takeIf { it > 0 } ?: 1.0
        val step = size.width / (OverlayMath.LINE_POINTS - 1)
        val x0 = size.width - step * (points.size - 1)
        val path = Path()
        points.forEachIndexed { i, v ->
            val x = x0 + step * i
            val y = size.height - ((v - lo) / span * size.height).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, accent, style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/**
 * Voimathor's notice chip: the per-game banner and every other short message. One line by default; [maxLines] and
 * [maxWidth] let a long message wrap, centred, in the same chip.
 */
@Composable
fun BannerView(text: String, maxLines: Int = 1, maxWidth: Dp = Dp.Unspecified) {
    Box(
        Modifier.padding(8.dp).widthIn(max = maxWidth).shadow(4.dp, ChipShape).background(Voima.Raised, ChipShape)
            .padding(horizontal = 22.dp, vertical = 10.dp),
    ) { Txt(text, style = VoimaType.BodyStrong.copy(textAlign = TextAlign.Center), maxLines = maxLines) }
}

/** A notice in its window: up to [NOTICE_LINES] lines, at most [NOTICE_WIDTH] of the screen it is on wide. */
@Composable
fun NoticeView(text: String) {
    val screen = LocalConfiguration.current.screenWidthDp
    BannerView(text, maxLines = NOTICE_LINES, maxWidth = (screen * NOTICE_WIDTH).dp)
}

const val NOTICE_LINES = 3
const val NOTICE_WIDTH = 0.6f

/**
 * The quick menu: a dimmed screen with one card on the right third. Up/Down move between rows, Left/Right change the
 * value, A cycles it; B, Back or a tap outside the card closes it. Focus starts on the first row.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun QuickMenuPanel(title: String, rows: List<QuickRow>, onPick: (QuickRow, Int) -> Unit, onClose: () -> Unit) {
    val first = remember { FocusRequester() }
    Box(
        Modifier.fillMaxSize()
            .onPreviewKeyEvent { e ->
                val back = e.key == Key.Back || e.key == Key.ButtonB || e.key == Key.Escape
                if (back && e.type == KeyEventType.KeyUp) onClose()
                back
            }
            .pointerInput(Unit) { detectTapGestures { onClose() } },
        contentAlignment = Alignment.CenterEnd,
    ) {
        Box(
            Modifier.width(PANEL_WIDTH)
                .padding(8.dp)
                .pointerInput(Unit) { detectTapGestures { } }
                .verticalScroll(rememberScrollState()),
        ) {
            Card {
                Txt(title, Modifier.padding(top = 4.dp), style = VoimaType.Heading, maxLines = 1)
                rows.forEachIndexed { i, row ->
                    QuickRowView(row, if (i == 0) Modifier.focusRequester(first) else Modifier) { onPick(row, it) }
                }
            }
        }
    }
    // Android gives no row the focus while the window is in touch mode, and the keys would go nowhere.
    val input = LocalInputModeManager.current
    LaunchedEffect(Unit) {
        input.requestInputMode(InputMode.Keyboard)
        runCatching { first.requestFocus() }
    }
}

/** Wider than a third of the top screen (277 dp): at a third the row titles and values don't fit side by side. */
private val PANEL_WIDTH = 380.dp

@Composable
private fun QuickRowView(row: QuickRow, modifier: Modifier, onPick: (Int) -> Unit) {
    val keys = modifier.onKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
        when (e.key) {
            Key.DirectionLeft -> { row.step(-1)?.let(onPick); true }
            Key.DirectionRight -> { row.step(1)?.let(onPick); true }
            else -> false
        }
    }
    SettingRow(row.label, modifier = keys, onClick = { row.cycle()?.let(onPick) }) {
        Row(Modifier.background(Voima.Sunken, ChipShape).padding(3.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.pointerInput(row) { detectTapGestures { row.step(-1)?.let(onPick) } }) { RowIcon(Icons.Rounded.ChevronLeft, size = 22.dp) }
            Txt(
                row.value,
                Modifier.shadow(1.dp, ChipShape).background(Voima.Lift, ChipShape).widthIn(min = 120.dp).padding(horizontal = 10.dp, vertical = 5.dp),
                style = VoimaType.BodyStrong.copy(textAlign = TextAlign.Center),
                maxLines = 1,
            )
            Box(Modifier.pointerInput(row) { detectTapGestures { row.step(1)?.let(onPick) } }) { RowIcon(Icons.Rounded.ChevronRight, size = 22.dp) }
        }
    }
}
