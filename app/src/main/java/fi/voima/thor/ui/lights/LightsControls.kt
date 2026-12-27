package fi.voima.thor.ui.lights

import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.ui.percent
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import fi.voima.thor.lights.Effect
import fi.voima.thor.lights.Effects
import fi.voima.thor.lights.Heat
import fi.voima.thor.lights.InEffect
import fi.voima.thor.lights.Inputs
import fi.voima.thor.lights.Look
import fi.voima.thor.lights.Preset
import fi.voima.thor.lights.Rgb
import fi.voima.thor.lights.Scales
import fi.voima.thor.lights.StickPair
import fi.voima.thor.ui.components.ChipShape
import fi.voima.thor.ui.components.FilledFocusOutset
import fi.voima.thor.ui.components.FocusMarkPreview
import fi.voima.thor.ui.components.RowIcon
import fi.voima.thor.ui.components.SliderRow
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.focusClick
import fi.voima.thor.ui.components.focusMark
import fi.voima.thor.ui.theme.LocalVoimaColors
import fi.voima.thor.ui.theme.VoimaColors
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

fun Rgb.color(alpha: Float = 1f) = Color(r, g, b, (alpha * 255).roundToInt())

/**
 * The two stick rings drawing the look in effect, with the function the helper plays: animated while it moves (only while
 * composed, so only while the page shows), dimmed by [brightness], sunken outlines while nothing lights them.
 * [startMs] is the playing look's start on `SystemClock.elapsedRealtime()`, so the rings run in phase with the
 * sticks; without one (nothing plays yet) they keep their own clock.
 */
@Composable
fun StickRings(inEffect: InEffect, ownColours: StickPair?, brightness: Int, inputs: Inputs, startMs: Long?, modifier: Modifier = Modifier) {
    var elapsed by remember(inEffect, startMs) { mutableLongStateOf(startMs?.let { SystemClock.elapsedRealtime() - it } ?: 0L) }
    val playing = inEffect as? InEffect.Playing
    val animated = playing != null && Effects.animated(playing.look, inputs, 0, playing.beat)
    LaunchedEffect(inEffect, animated, startMs) {
        if (!animated) return@LaunchedEffect
        val first = withFrameNanos { it }
        while (true) {
            withFrameNanos { elapsed = if (startMs != null) SystemClock.elapsedRealtime() - startMs else (it - first) / 1_000_000 }
        }
    }
    // While the look moves, called from drawing only: the clock changes on every frame.
    val pair: () -> StickPair? = {
        when (inEffect) {
            is InEffect.Playing -> Effects.frame(inEffect.look, inputs, elapsed, inEffect.beat)
            InEffect.ThorsOwn -> ownColours
            InEffect.SticksOff -> null
        }
    }
    val moving = playing?.takeIf { animated }?.let { if (it.beat) Effect.BATTERY.label else it.look.effect.label }
    // A ring at 10 % must still read as its colour on the page.
    val alpha = 0.35f + 0.65f * brightness.coerceIn(1, 100) / 100f
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        Ring("L", moving ?: pair()?.left?.hex ?: str(R.string.ring_off), alpha) { pair()?.left }
        Ring("R", moving ?: pair()?.right?.hex ?: str(R.string.ring_off), alpha) { pair()?.right }
    }
}

@Composable
private fun Ring(label: String, state: String, alpha: Float, colour: () -> Rgb?) {
    val colors = LocalVoimaColors.current
    Box(Modifier.size(56.dp).semantics { contentDescription = str(R.string.x_stick_x, label, state) }, contentAlignment = Alignment.Center) {
        // Its own layer, so a moving ring doesn't redraw the page around it.
        Canvas(Modifier.size(56.dp).graphicsLayer()) {
            val track = 12.dp.toPx()
            val r = size.minDimension / 2 - track / 2
            val now = colour()?.takeIf { it != Rgb.OFF }
            if (now != null) {
                // The light falls on the card around the stick, as it does on the Thor's own shell.
                val reach = size.minDimension * 0.98f
                val strength = alpha * if (colors.dark) 0.46f else 0.34f
                drawCircle(
                    Brush.radialGradient(0.42f to now.color(strength), 0.68f to now.color(strength * 0.32f), 1f to now.color(0f), center = center, radius = reach),
                    reach,
                )
            }
            drawCircle(colors.sunken, r, style = Stroke(track))
            if (now != null) {
                drawCircle(now.color(alpha), r, style = Stroke(track - 4.dp.toPx()))
                drawCircle(Color.White.copy(alpha = 0.30f * alpha), r, style = Stroke(1.5.dp.toPx()))
            }
            // The stick itself: a cap that is hollow in the middle and catches the light along its edge.
            val cap = r - track / 2 - 1.dp.toPx()
            drawCircle(Brush.verticalGradient(listOf(colors.lift, colors.sunken), center.y - cap, center.y + cap), cap)
            drawCircle(Brush.verticalGradient(listOf(colors.sunken, colors.raised), center.y - cap * 0.72f, center.y + cap * 0.72f), cap * 0.72f)
            if (now != null) drawCircle(now.color(alpha * 0.55f), cap - 0.5.dp.toPx(), style = Stroke(1.dp.toPx()))
        }
        Txt(label, style = VoimaType.BodyStrong.copy(color = Voima.Muted))
    }
}

/** A preset's or a look's two colours as one dot, left half and right half; the moving effects get their own marks. */
@Composable
fun SplitDot(look: Look, modifier: Modifier = Modifier, size: androidx.compose.ui.unit.Dp = 22.dp) {
    val colors = LocalVoimaColors.current
    Canvas(modifier.size(size)) {
        val d = this.size.minDimension
        when (look.effect) {
            Effect.CYCLE -> drawCircle(Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)))
            Effect.BATTERY -> half(Scales.RED.color(), Scales.GREEN.color(), d)
            Effect.TEMPERATURE -> half(Scales.BLUE.color(), Scales.DARK_RED.color(), d)
            Effect.STATIC, Effect.BREATHE -> half(look.colours.left.color(), look.colours.right.color(), d)
        }
        drawCircle(colors.border, d / 2 - 0.5.dp.toPx(), style = Stroke(1.dp.toPx()))
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.half(left: Color, right: Color, d: Float) {
    drawArc(left, 90f, 180f, useCenter = true, size = Size(d, d))
    drawArc(right, 270f, 180f, useCenter = true, size = Size(d, d))
}

/** One preset chip: split dot and name; the selected one accent-filled with a check. */
@Composable
fun PresetChip(name: String, look: Look, selected: Boolean, onClick: () -> Unit) {
    val fg = if (selected) Voima.OnAccent else Voima.Text
    Row(
        Modifier.defaultMinSize(minHeight = 40.dp)
            .focusClick(ChipShape, role = Role.RadioButton, outset = if (selected) FilledFocusOutset else DpSize.Zero, onClick = onClick)
            .semantics { this.selected = selected }
            .background(if (selected) Voima.AccentFill else Voima.Sunken, ChipShape)
            .padding(start = 8.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SplitDot(look)
        Spacer(Modifier.width(8.dp))
        Txt(name, style = VoimaType.BodyStrong.copy(color = fg), maxLines = 1)
        if (selected) {
            Spacer(Modifier.width(6.dp))
            RowIcon(Icons.Rounded.Check, tint = fg, size = 20.dp)
        }
    }
}

/** Chips that wrap onto more lines, so none is cut off; the padding keeps a chip's outer focus ring in view. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ChipFlow(content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

/** The basic colours, after the owner's own in the quick picks; also the names the colour rows show. */
val BasicColours: List<Pair<String, Rgb>> get() = listOf(
    str(R.string.red) to "#FF0000", str(R.string.orange) to "#FF5A00", str(R.string.yellow) to "#FFE600", str(R.string.green) to "#00FF3C", str(R.string.cyan) to "#00E6FF",
    str(R.string.blue) to "#3F6BFF", str(R.string.violet_2) to "#A000FF", str(R.string.magenta) to "#FF00C8", str(R.string.white) to "#FFFFFF", str(R.string.off) to "#000000",
).map { (name, hex) -> name to Rgb.parse(hex)!! }

/** The picker's quick picks: each colour of the owner's own presets once, in their order, then the basic colours. */
fun quickPicks(own: List<Preset>): List<Pair<String, Rgb>> {
    val mine = own.filter { it.look.effect.usesColours }.flatMap { p ->
        if (p.look.same) listOf(p.name to p.look.left) else listOf(str(R.string.x_left_2, p.name) to p.look.left, str(R.string.x_right, p.name) to p.look.right)
    }
    return (mine + BasicColours).distinctBy { it.second }
}

/**
 * The colour picker, inline under its colour row: the quick picks, a Shade bar, and a field of hue (across)
 * and whiteness (down) with a cursor. Each move shows on the stick at once through [onPick]. A keeps the colour; B, or
 * Cancel, puts back the colour from before the picker opened; either closes it through [onClose]. A quick pick is
 * chosen and kept with one press. Focus starts on the field.
 *
 * With [forScreen] the bar turns the hue and the field has saturation across and brightness down: a dark or grey screen
 * colour then still shows every colour around it, where a light's field would be all but black.
 */
@Composable
fun ColourPicker(
    colour: Rgb,
    quick: List<Pair<String, Rgb>>,
    onPick: (Rgb) -> Unit,
    forScreen: Boolean = false,
    onClose: () -> Unit,
) {
    val before = remember { colour }
    // The exact colour; the cursor's [hsv] rounds, so a quick pick or the colour opened with is kept as it is.
    var now by remember { mutableStateOf(colour) }
    var hsv by remember { mutableStateOf(Hsv.of(colour)) }
    val field = remember { FocusRequester() }
    fun show(next: Hsv) {
        hsv = next
        if (next.rgb == now) return
        now = next.rgb
        onPick(now)
    }
    fun cancel() {
        if (now != before) onPick(before)
        onClose()
    }
    Column(
        Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp).onKeyEvent { e ->
            // B cancels; both halves are taken so neither reaches the page's own back.
            if (e.key != Key.Back && e.key != Key.ButtonB && e.key != Key.Escape) return@onKeyEvent false
            if (e.type == KeyEventType.KeyUp) cancel()
            true
        },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Sample(before, str(R.string.before))
            RowIcon(Icons.Rounded.ChevronRight, tint = Voima.Muted, size = 20.dp)
            Sample(now, str(R.string.now))
            Spacer(Modifier.width(10.dp))
            Txt(now.hex, Modifier.weight(1f), style = VoimaType.Metric, maxLines = 1)
            SmallButton(str(R.string.cancel)) { cancel() }
            Spacer(Modifier.width(8.dp))
            SmallButton(str(R.string.keep), onClick = onClose)
        }
        if (quick.isNotEmpty()) Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            quick.forEach { (name, c) ->
                QuickPick(name, c, selected = c == now) {
                    if (c != now) onPick(c)
                    onClose()
                }
            }
        }
        if (forScreen) SliderRow(
            str(R.string.hue),
            hsv.hue,
            0..359,
            step = 5,
            valueText = { "$it°" },
            track = Rainbow,
            onClick = onClose,
        ) { show(hsv.copy(hue = it)) }
        else SliderRow(
            str(R.string.shade),
            hsv.value,
            0..100,
            step = 5,
            valueText = { percent(it) },
            track = Brush.horizontalGradient(listOf(Color.Black, hsv.copy(value = 100).rgb.color())),
            onClick = onClose,
        ) { show(hsv.shade(it)) }
        // Last, so Up from its top edge (where full colours sit) reaches the rest without changing the colour.
        ColourField(hsv, now, forScreen, Modifier.focusRequester(field), onMove = ::show, onKeep = onClose)
    }
    LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
}

@Composable
private fun Sample(c: Rgb, name: String) {
    Box(
        Modifier.size(28.dp).semantics { contentDescription = "$name ${c.hex}" }
            .background(c.color(), CircleShape).border(1.dp, Voima.Border, CircleShape),
    )
}

/**
 * The hue and whiteness field. D-pad Left/Right turn the hue (wrapping round), Up/Down change the whiteness and leave
 * the field at its top and bottom edges; held, they repeat and speed up. A keeps. Touch taps or drags the cursor.
 * With [forScreen] it is saturation across and brightness down for one hue.
 */
@Composable
private fun ColourField(hsv: Hsv, colour: Rgb, forScreen: Boolean, modifier: Modifier, onMove: (Hsv) -> Unit, onKeep: () -> Unit) {
    val colors = LocalVoimaColors.current
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val current by rememberUpdatedState(hsv)
    val shape = remember { RoundedCornerShape(14.dp) }
    val v = hsv.value.coerceAtLeast(MIN_FIELD_VALUE) / 100f
    val hues = remember(v) { (0..6).map { Rgb.hsv(it * 60.0, 1.0, v.toDouble()).color() } }
    val across = if (!forScreen) hues else remember(hsv.hue) { listOf(Color.White, Hsv(hsv.hue, 0, 100).rgb.color()) }
    val down = remember(v, forScreen) { listOf(Color.Transparent, if (forScreen) Color.Black else Color(v, v, v)) }
    val cursorX = if (forScreen) 1 - hsv.whiteness / 100f else hsv.hue / 359f
    val cursorY = if (forScreen) 1 - hsv.value / 100f else hsv.whiteness / 100f
    Box(
        modifier.fillMaxWidth().height(FieldHeight)
            .semantics { contentDescription = str(R.string.colour_field); stateDescription = colour.hex }
            .focusMark(focused || FocusMarkPreview.showAll, shape, FilledFocusOutset)
            .onKeyEvent { e ->
                val keep = e.key == Key.DirectionCenter || e.key == Key.ButtonA || e.key == Key.Enter || e.key == Key.NumPadEnter
                if (keep) {
                    // Act on release, so the release doesn't land on the row that takes focus back.
                    if (e.type == KeyEventType.KeyUp) onKeep()
                    return@onKeyEvent true
                }
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                val held = e.nativeKeyEvent.repeatCount >= HELD_REPEATS
                val h = current
                val by = if (held) 10 else 5
                val moved = if (forScreen) when (e.key) {
                    Key.DirectionLeft -> h.tint(by, 0)
                    Key.DirectionRight -> h.tint(-by, 0)
                    Key.DirectionUp -> if (h.value == 100) null else h.tint(0, by)
                    Key.DirectionDown -> if (h.value == 0) null else h.tint(0, -by)
                    else -> null
                } else when (e.key) {
                    Key.DirectionLeft -> h.turn(-(if (held) 15 else 5))
                    Key.DirectionRight -> h.turn(if (held) 15 else 5)
                    Key.DirectionUp -> if (h.whiteness == 0) null else h.whiten(-by)
                    Key.DirectionDown -> if (h.whiteness == 100) null else h.whiten(by)
                    else -> null
                }
                onMove(moved ?: return@onKeyEvent false)
                true
            }
            .focusable(interactionSource = source)
            .pointerInput(forScreen) {
                val inset = CursorInset.toPx()
                fun at(p: Offset): Hsv {
                    val x = ((p.x - inset) / (size.width - 2 * inset)).coerceIn(0f, 1f)
                    val y = ((p.y - inset) / (size.height - 2 * inset)).coerceIn(0f, 1f)
                    return if (forScreen) current.copy(whiteness = ((1 - x) * 100).roundToInt(), value = ((1 - y) * 100).roundToInt())
                    else current.at(hue = x * 359f, whiteness = y * 100f)
                }
                awaitEachGesture {
                    val down = awaitFirstDown().also { it.consume() }
                    onMove(at(down.position))
                    drag(down.id) { onMove(at(it.position)); it.consume() }
                }
            }
            .drawWithCache {
                val inset = CursorInset.toPx()
                val outline = shape.createOutline(size, layoutDirection, this)
                val hueBrush = Brush.horizontalGradient(across, startX = inset, endX = size.width - inset)
                val shadeBrush = Brush.verticalGradient(down, startY = inset, endY = size.height - inset)
                val rOuter = 12.dp.toPx()
                val rMid = 10.dp.toPx()
                val rInner = 8.dp.toPx()
                onDrawBehind {
                    drawOutline(outline, hueBrush)
                    drawOutline(outline, shadeBrush)
                    val c = Offset(inset + (size.width - 2 * inset) * cursorX, inset + (size.height - 2 * inset) * cursorY)
                    drawCircle(Color.White, rOuter, c)
                    drawCircle(colors.text, rMid, c)
                    drawCircle(colour.color(), rInner, c)
                }
            },
    )
}

@Composable
private fun QuickPick(name: String, colour: Rgb, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalVoimaColors.current
    val off = colour == Rgb.OFF
    Box(
        Modifier.size(QuickSize)
            .focusClick(CircleShape, role = Role.RadioButton, outset = FilledFocusOutset, onClick = onClick)
            .semantics { contentDescription = name; this.selected = selected },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(QuickSize)) {
            val r = size.minDimension / 2
            if (off) {
                // Off: a sunken ring with a slash.
                drawCircle(colors.sunken, r)
                drawCircle(colors.raised, r - 4.dp.toPx())
                val k = (r - 8.dp.toPx()) * 0.7071f
                drawLine(colors.muted, Offset(center.x - k, center.y + k), Offset(center.x + k, center.y - k), 3.dp.toPx(), StrokeCap.Round)
            } else {
                drawCircle(colour.color(), r)
                drawCircle(colors.border, r - 0.5.dp.toPx(), style = Stroke(1.dp.toPx()))
            }
        }
        val light = 0.2126f * colour.r + 0.7152f * colour.g + 0.0722f * colour.b > 150
        if (selected) {
            val tint = when {
                off -> Voima.Text
                light -> VoimaColors.Light.text
                else -> Color.White
            }
            RowIcon(Icons.Rounded.Check, tint = tint, size = 22.dp)
        }
    }
}

private val FieldHeight = 112.dp
private val CursorInset = 12.dp
private val Rainbow = Brush.horizontalGradient((0..6).map { Hsv(it * 60 % 360, 0, 100).rgb.color() })
private val QuickSize = 40.dp
private const val HELD_REPEATS = 6

/** The field stays readable at a low shade: it is drawn at no less than this value. */
private const val MIN_FIELD_VALUE = 35

/**
 * The picker's colour: hue 0 to 359°, whiteness 0 to 100 % (the HSV saturation inverted) and value 0 to 100 %. Off
 * has value 0; moving the cursor from it lights the colour fully, so a move is never invisible.
 */
internal data class Hsv(val hue: Int, val whiteness: Int, val value: Int) {
    val rgb: Rgb get() = Rgb.hsv(hue.toDouble(), 1 - whiteness / 100.0, value / 100.0)

    fun turn(degrees: Int) = lit().copy(hue = (hue + degrees).mod(360))
    fun whiten(percent: Int) = lit().copy(whiteness = (whiteness + percent).coerceIn(0, 100))
    fun at(hue: Float, whiteness: Float) = lit().copy(hue = hue.roundToInt().coerceIn(0, 359), whiteness = whiteness.roundToInt().coerceIn(0, 100))
    fun tint(white: Int, light: Int) = copy(whiteness = (whiteness + white).coerceIn(0, 100), value = (value + light).coerceIn(0, 100))
    fun shade(percent: Int) = copy(value = percent.coerceIn(0, 100))
    private fun lit() = if (value == 0) copy(value = 100) else this

    companion object {
        fun of(c: Rgb): Hsv {
            val mx = max(c.r, max(c.g, c.b))
            val mn = min(c.r, min(c.g, c.b))
            val delta = (mx - mn).toDouble()
            val hue = when {
                delta == 0.0 -> 0.0
                mx == c.r -> 60 * (((c.g - c.b) / delta).mod(6.0))
                mx == c.g -> 60 * ((c.b - c.r) / delta + 2)
                else -> 60 * ((c.r - c.g) / delta + 4)
            }
            val saturation = if (mx == 0) 1.0 else delta / mx
            return Hsv(hue.roundToInt().mod(360), ((1 - saturation) * 100).roundToInt(), (mx / 2.55).roundToInt())
        }
    }
}

/**
 * Battery and charging for the preview, from the sticky broadcast. Temperature shows its coolest colour: the zones are
 * read in the helper, and the page asks it for nothing.
 */
fun previewInputs(batteryPercent: Int, charging: Boolean) = Inputs(batteryPercent, charging, Heat.steady(35.0))
