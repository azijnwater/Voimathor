package fi.voima.thor.ui.lights

import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.ui.percent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Window
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import fi.voima.thor.ui.components.ChoiceChips
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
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
import androidx.compose.ui.platform.LocalFocusManager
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
import fi.voima.thor.lights.ScreenColours
import fi.voima.thor.lights.ScreenSpot
import fi.voima.thor.lights.StickPair
import fi.voima.thor.lights.Sticks
import fi.voima.thor.ui.components.ChipShape
import fi.voima.thor.ui.components.FilledFocusOutset
import fi.voima.thor.ui.components.FocusArea
import fi.voima.thor.ui.components.FocusFlowRow
import fi.voima.thor.ui.components.FocusMarkPreview
import fi.voima.thor.ui.components.FocusStrip
import fi.voima.thor.ui.components.PrimaryButton
import fi.voima.thor.ui.components.RowIcon
import fi.voima.thor.ui.components.RowShape
import fi.voima.thor.ui.components.SliderRow
import fi.voima.thor.ui.components.SmallButton
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.WithFocusNavigation
import fi.voima.thor.ui.components.focusClick
import fi.voima.thor.ui.components.focusMark
import fi.voima.thor.ui.components.focusMember
import fi.voima.thor.ui.components.holdsFocus
import fi.voima.thor.ui.theme.LocalVoimaColors
import fi.voima.thor.ui.theme.VoimaColors
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

fun Rgb.color(alpha: Float = 1f) = Color(r, g, b, (alpha * 255).roundToInt())

/**
 * The two stick rings drawing the look in effect, with the function the helper plays: animated while it moves (only while
 * composed, so only while the page shows), dimmed by [brightness], sunken outlines while nothing lights them.
 * [startMs] is the playing look's start on `SystemClock.elapsedRealtime()`, so the rings run in phase with the
 * sticks; without one (nothing plays yet) they keep their own clock. The ring of a stick that isn't among [sticks] stays dark.
 */
@Composable
fun StickRings(
    inEffect: InEffect, ownColours: StickPair?, brightness: Int, inputs: Inputs, startMs: Long?, modifier: Modifier = Modifier, sticks: Sticks = Sticks.BOTH,
) {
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
        val off = str(R.string.ring_off)
        Ring("L", if (sticks.left) moving ?: pair()?.left?.hex ?: off else off, alpha) { if (sticks.left) pair()?.left else null }
        Ring("R", if (sticks.right) moving ?: pair()?.right?.hex ?: off else off, alpha) { if (sticks.right) pair()?.right else null }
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
            Effect.SCREEN -> Effects.frame(look, Inputs(100, false, Heat.steady(0.0)), 0).let { half(it.left.color(), it.right.color(), d) }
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
            .focusClick(ChipShape, role = Role.RadioButton, outset = if (selected) FilledFocusOutset else DpSize.Zero, selected = selected, onClick = onClick)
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
    FocusFlowRow(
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
 * The colour picker, inline under its colour row: the hex value to type in, the quick picks, a Shade bar, and a field of hue (across)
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
        FocusStrip {
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Sample(before, str(R.string.before))
                RowIcon(Icons.Rounded.ChevronRight, tint = Voima.Muted, size = 20.dp)
                Sample(now, str(R.string.now))
                Spacer(Modifier.width(10.dp))
                HexField(now) { typed ->
                    hsv = Hsv.of(typed)
                    now = typed
                    onPick(typed)
                }
                Spacer(Modifier.weight(1f))
                SmallButton(str(R.string.cancel)) { cancel() }
                Spacer(Modifier.width(8.dp))
                SmallButton(str(R.string.keep), onClick = onClose)
            }
        }
        if (quick.isNotEmpty()) FocusStrip {
            Row(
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

/**
 * The colour's hex value. A press opens it for typing, so the D-pad can pass it without a keyboard coming up. Six digits
 * show on the stick at once. Three wait for Done or for leaving the field, because they are also the start of six. Anything
 * that isn't a colour is dropped. B puts back the colour from before the typing.
 */
@Composable
private fun HexField(colour: Rgb, onTyped: (Rgb) -> Unit) {
    var typing by remember { mutableStateOf<TextFieldValue?>(null) }
    val chip = remember { FocusRequester() }
    var closed by remember { mutableStateOf(false) }
    var start by remember { mutableStateOf(colour) }
    val text = typing
    fun apply(value: String) { Rgb.typed(value)?.takeIf { it != colour }?.let(onTyped) }
    fun close(keep: Boolean) {
        val open = typing ?: return
        typing = null
        if (keep) apply(open.text) else if (colour != start) onTyped(start)
    }
    val width = Modifier.width(HexWidth).heightIn(min = 34.dp)
    if (text == null) {
        Box(
            width.focusRequester(chip)
                .focusClick(ChipShape) {
                    start = colour
                    typing = TextFieldValue(colour.hex, TextRange(0, colour.hex.length))
                }
                .semantics { contentDescription = str(R.string.hex_colour); stateDescription = colour.hex }
                .background(Voima.Sunken, ChipShape),
            contentAlignment = Alignment.Center,
        ) { Txt(colour.hex, style = VoimaType.Metric, maxLines = 1) }
        LaunchedEffect(Unit) { if (closed) runCatching { chip.requestFocus() } }
        return
    }
    val field = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    Box(
        width.focusMark(focused || FocusMarkPreview.showAll, ChipShape).background(Voima.Sunken, ChipShape),
        contentAlignment = Alignment.Center,
    ) {
        BasicTextField(
            value = text,
            onValueChange = { next ->
                if (!couldBecomeHex(next.text)) return@BasicTextField
                typing = next
                if (next.text.removePrefix("#").length == 6) apply(next.text)
            },
            singleLine = true,
            textStyle = VoimaType.Metric.copy(textAlign = TextAlign.Center),
            cursorBrush = SolidColor(Voima.Accent),
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.Characters, false, KeyboardType.Ascii, ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { closed = true; close(keep = true) }),
            modifier = Modifier.fillMaxWidth().focusRequester(field)
                .semantics { contentDescription = str(R.string.hex_colour) }
                .onFocusChanged {
                    if (focused && !it.isFocused && typing != null) { closed = false; close(keep = true) }
                    focused = it.isFocused
                }
                .onPreviewKeyEvent { e ->
                    val done = e.key == Key.ButtonA || e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                    val cancel = e.key == Key.ButtonB || e.key == Key.Back || e.key == Key.Escape
                    val way = when (e.key) {
                        Key.DirectionUp -> FocusDirection.Up
                        Key.DirectionDown -> FocusDirection.Down
                        else -> null
                    }
                    if (way != null) {
                        if (e.type == KeyEventType.KeyDown) focus.moveFocus(way)
                        return@onPreviewKeyEvent true
                    }
                    if (!done && !cancel) return@onPreviewKeyEvent false
                    // On release, so that it doesn't land on what gets the focus next.
                    if (e.type == KeyEventType.KeyUp) { closed = true; close(keep = done) }
                    true
                },
        )
    }
    LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
}

/** So far only what a hex colour holds, and not too long: a longer paste would lose its end and become another colour. */
private fun couldBecomeHex(text: String): Boolean {
    val digits = text.removePrefix("#")
    return digits.length <= 6 && digits.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
}

private val HexWidth = 104.dp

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
                if (moved == null) {
                    val edgeRepeat = e.nativeKeyEvent.repeatCount > 0 &&
                        (e.key == Key.DirectionUp || e.key == Key.DirectionDown)
                    return@onKeyEvent edgeRepeat
                }
                onMove(moved)
                true
            }
            .focusMember()
            .focusable(interactionSource = source)
            .colourField(hsv, colour, shape, ring = colors.text, forScreen = forScreen, onMove = onMove),
    )
}

/** The field without the controller: its picture, the cursor, and touch. The panel, which is touch only, has just this. */
@Composable
internal fun Modifier.colourField(hsv: Hsv, colour: Rgb, shape: Shape, ring: Color, forScreen: Boolean = false, onMove: (Hsv) -> Unit): Modifier {
    val current by rememberUpdatedState(hsv)
    val v = hsv.value.coerceAtLeast(MIN_FIELD_VALUE) / 100f
    val hues = remember(v) { (0..6).map { Rgb.hsv(it * 60.0, 1.0, v.toDouble()).color() } }
    val across = if (!forScreen) hues else remember(hsv.hue) { listOf(Color.White, Hsv(hsv.hue, 0, 100).rgb.color()) }
    val down = remember(v, forScreen) { listOf(Color.Transparent, if (forScreen) Color.Black else Color(v, v, v)) }
    val cursorX = if (forScreen) 1 - hsv.whiteness / 100f else hsv.hue / 359f
    val cursorY = if (forScreen) 1 - hsv.value / 100f else hsv.whiteness / 100f
    return pointerInput(forScreen) {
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
                drawCircle(ring, rMid, c)
                drawCircle(colour.color(), rInner, c)
            }
        }
}

@Composable
private fun QuickPick(name: String, colour: Rgb, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalVoimaColors.current
    val off = colour == Rgb.OFF
    Box(
        Modifier.size(QuickSize)
            .focusClick(CircleShape, role = Role.RadioButton, outset = FilledFocusOutset, selected = selected, onClick = onClick)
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

internal val FieldHeight = 112.dp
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

/** Holds the latest raw left & right thumbstick deflections (-1..1) without triggering recomposition. */
internal class StickAxesState {
    @Volatile var lx: Float = 0f
    @Volatile var ly: Float = 0f
    @Volatile var rx: Float = 0f
    @Volatile var ry: Float = 0f
}

/**
 * Applies a radial deadzone and smooth quadratic acceleration curve to a thumbstick vector.
 * Returns `(dx, dy)` scaled to `0..1` magnitude.
 */
internal fun curvedStick(x: Float, y: Float, deadzone: Float = 0.12f): Pair<Float, Float> {
    val mag = hypot(x.toDouble(), y.toDouble()).toFloat()
    if (!mag.isFinite() || mag <= deadzone) return 0f to 0f
    val norm = ((mag - deadzone) / (1f - deadzone)).coerceIn(0f, 1f)
    val curved = norm * (0.25f + 0.75f * norm)
    return (x / mag * curved) to (y / mag * curved)
}

/**
 * Intercepts gamepad thumbstick motion events on the current Dialog window so sticks drive the preview smoothly
 * without shifting focus behind or inside the dialog, while letting D-pad hat events pass through for button navigation.
 */
@Composable
internal fun InterceptDialogSticks(
    axes: StickAxesState,
    onMotion: ((MotionEvent) -> Unit)? = null,
) {
    val view = LocalView.current
    val curOnMotion by rememberUpdatedState(onMotion)
    DisposableEffect(view, axes) {
        val window = (view.parent as? DialogWindowProvider)?.window
        val prev = window?.callback
        var hadHat = false
        if (window != null && prev != null) {
            window.callback = object : Window.Callback by prev {
                override fun dispatchGenericMotionEvent(event: MotionEvent?): Boolean {
                    if (event != null &&
                        (event.source and InputDevice.SOURCE_CLASS_JOYSTICK) != 0 &&
                        event.action == MotionEvent.ACTION_MOVE
                    ) {
                        val lx = event.getAxisValue(MotionEvent.AXIS_X)
                        val ly = event.getAxisValue(MotionEvent.AXIS_Y)
                        val z = event.getAxisValue(MotionEvent.AXIS_Z)
                        val rz = event.getAxisValue(MotionEvent.AXIS_RZ)
                        val hasZ = abs(z) > 0.01f || abs(rz) > 0.01f
                        val rx = if (hasZ) z else event.getAxisValue(MotionEvent.AXIS_RX)
                        val ry = if (hasZ) rz else event.getAxisValue(MotionEvent.AXIS_RY)
                        axes.lx = lx
                        axes.ly = ly
                        axes.rx = rx
                        axes.ry = ry
                        curOnMotion?.invoke(event)
                        val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
                        val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
                        val hatActive = abs(hatX) > 0.5f || abs(hatY) > 0.5f
                        if (hatActive || hadHat) {
                            hadHat = hatActive
                            return prev.dispatchGenericMotionEvent(event)
                        }
                        return true
                    }
                    return prev.dispatchGenericMotionEvent(event)
                }
            }
        }
        onDispose {
            axes.lx = 0f
            axes.ly = 0f
            axes.rx = 0f
            axes.ry = 0f
            if (window != null && prev != null) {
                window.callback = prev
            }
        }
    }
}

/**
 * Popup for placing the two Custom Screen spots on a true 16:9 picture of the screen.
 * Moving the left or right thumbstick smoothly moves the corresponding L/R spot continuously (both at once), and
 * touch dragging moves either spot 1:1 under the finger. Plays a 12-second animated Voima scene labelled "Preview"
 * so the player sees the pills, spots, and Thor's real sticks react in real time. When [sampleBitmap] (the last game
 * from recent apps) is present, a compact Preview / Last game toggle lets them place spots on their own game instead.
 * Fits on 832x420 dp without scrolling; B or Done closes it and keeps the spots.
 */
@Composable
fun ScreenSpotDialog(
    left: ScreenSpot,
    right: ScreenSpot,
    sampleBitmap: Bitmap?,
    onChange: (ScreenSpot, ScreenSpot) -> Unit,
    onPreview: (StickPair?) -> Unit = {},
    onClose: () -> Unit,
    initialPhase: Float? = null,
    startOnLastGame: Boolean = false,
) {
    var activeLeft by remember { mutableStateOf(true) }
    var useLastGame by remember(sampleBitmap, startOnLastGame) { mutableStateOf(startOnLastGame && sampleBitmap != null) }
    var phase by remember { mutableFloatStateOf(initialPhase ?: 0f) }

    // Authoritative local float coordinates (0..100) while the dialog is open: never snapped back by async store
    // updates, and read inside draw lambdas so moving sticks or animating the preview never recomposes the dialog.
    var leftX by remember { mutableFloatStateOf(left.x.toFloat()) }
    var leftY by remember { mutableFloatStateOf(left.y.toFloat()) }
    var rightX by remember { mutableFloatStateOf(right.x.toFloat()) }
    var rightY by remember { mutableFloatStateOf(right.y.toFloat()) }
    var movingLeft by remember { mutableStateOf(false) }
    var movingRight by remember { mutableStateOf(false) }

    val curOnChange by rememberUpdatedState(onChange)
    val curOnPreview by rememberUpdatedState(onPreview)
    val canvasFocus = remember { FocusRequester() }
    val stickAxes = remember { StickAxesState() }
    var lastReportedLeft by remember { mutableStateOf(left) }
    var lastReportedRight by remember { mutableStateOf(right) }
    var lastMoveNanos by remember { mutableLongStateOf(0L) }
    var pendingCommit by remember { mutableStateOf(false) }

    fun flushChanges() {
        val nextL = ScreenSpot(leftX.roundToInt().coerceIn(0, 100), leftY.roundToInt().coerceIn(0, 100))
        val nextR = ScreenSpot(rightX.roundToInt().coerceIn(0, 100), rightY.roundToInt().coerceIn(0, 100))
        pendingCommit = false
        if (nextL != lastReportedLeft || nextR != lastReportedRight) {
            lastReportedLeft = nextL
            lastReportedRight = nextR
            curOnChange(nextL, nextR)
        }
    }

    fun markMoved() {
        lastMoveNanos = System.nanoTime()
        pendingCommit = true
    }

    val samplePicture = remember(sampleBitmap) { sampleBitmap?.let(ScreenColours::pictureFrom) }
    val imageBitmap = remember(sampleBitmap) { sampleBitmap?.asImageBitmap() }

    fun currentUiPair(): StickPair = if (useLastGame && samplePicture != null) {
        val spotL = ScreenSpot(leftX.roundToInt().coerceIn(0, 100), leftY.roundToInt().coerceIn(0, 100))
        val spotR = ScreenSpot(rightX.roundToInt().coerceIn(0, 100), rightY.roundToInt().coerceIn(0, 100))
        ScreenColours.sampleOf(samplePicture, custom = true, left = spotL, right = spotR)
    } else {
        ScreenPreviewScene.pair(leftX / 100f, leftY / 100f, rightX / 100f, rightY / 100f, phase)
    }

    fun currentLedPair(): StickPair = ScreenColours.forLed(currentUiPair())

    // Single 60 fps frame loop: advances the 12 s Voima preview loop AND integrates left/right thumbsticks smoothly.
    // Persisting to the store is debounced until motion settles so moving sticks never stalls on SharedPrefs/IPC.
    LaunchedEffect(useLastGame, initialPhase) {
        if (initialPhase != null) return@LaunchedEffect
        val startNanos = withFrameNanos { it }
        var prevNanos = startNanos
        while (true) {
            withFrameNanos { now ->
                val dt = ((now - prevNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                prevNanos = now
                if (!useLastGame) {
                    phase = ScreenPreviewScene.phaseOf((now - startNanos) / 1_000_000L)
                }
                val (ldx, ldy) = curvedStick(stickAxes.lx, stickAxes.ly)
                val (rdx, rdy) = curvedStick(stickAxes.rx, stickAxes.ry)
                val lActive = ldx != 0f || ldy != 0f
                val rActive = rdx != 0f || rdy != 0f
                if (movingLeft != lActive) movingLeft = lActive
                if (movingRight != rActive) movingRight = rActive
                if (lActive) {
                    leftX = (leftX + ldx * STICK_SPEED_PCT_PER_SEC * dt).coerceIn(0f, 100f)
                    leftY = (leftY + ldy * STICK_SPEED_PCT_PER_SEC * dt).coerceIn(0f, 100f)
                    if (!rActive && !activeLeft) activeLeft = true
                }
                if (rActive) {
                    rightX = (rightX + rdx * STICK_SPEED_PCT_PER_SEC * dt).coerceIn(0f, 100f)
                    rightY = (rightY + rdy * STICK_SPEED_PCT_PER_SEC * dt).coerceIn(0f, 100f)
                    if (!lActive && activeLeft) activeLeft = false
                }
                if (lActive || rActive) {
                    markMoved()
                } else if (pendingCommit && now - lastMoveNanos >= SPOT_COMMIT_DEBOUNCE_NS) {
                    flushChanges()
                }
            }
        }
    }

    // Drive the Thor's real sticks at 8 Hz (same cadence as real Screen lights) without recomposing the dialog.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(useLastGame, samplePicture, initialPhase, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var lastSent = currentLedPair()
            curOnPreview(lastSent)
            while (initialPhase == null) {
                kotlinx.coroutines.delay(125L)
                val nowPair = currentLedPair()
                if (nowPair != lastSent) {
                    curOnPreview(nowPair)
                    lastSent = nowPair
                }
            }
        }
    }

    // Flush any uncommitted spot changes and clear the live stick preview cleanly when closing or pausing.
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        flushChanges()
        curOnPreview(null)
    }
    DisposableEffect(Unit) {
        onDispose {
            flushChanges()
            curOnPreview(null)
        }
    }

    fun closeAndCommit() {
        flushChanges()
        onClose()
    }

    Dialog(
        onDismissRequest = ::closeAndCommit,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        InterceptDialogSticks(stickAxes)
        WithFocusNavigation {
            FocusArea {
                Column(
                    Modifier
                        .padding(12.dp)
                        .widthIn(max = 620.dp)
                        .holdsFocus { runCatching { canvasFocus.requestFocus() } }
                        .background(Voima.Raised, RowShape)
                        .padding(16.dp)
                        .onKeyEvent { e ->
                            if (e.key != Key.Back && e.key != Key.ButtonB && e.key != Key.Escape) return@onKeyEvent false
                            if (e.type == KeyEventType.KeyUp) closeAndCommit()
                            true
                        },
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    FocusStrip {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SpotPill("L", { currentUiPair().left }, selected = activeLeft || movingLeft) { activeLeft = true }
                            SpotPill("R", { currentUiPair().right }, selected = !activeLeft || movingRight) { activeLeft = false }
                            Spacer(Modifier.weight(1f))
                            if (imageBitmap != null) {
                                ChoiceChips(
                                    options = listOf(false, true),
                                    selected = useLastGame,
                                    label = { if (it) str(R.string.last_game) else str(R.string.preview) },
                                    onSelect = { useLastGame = it },
                                )
                            }
                            SmallButton(str(R.string.reset)) {
                                leftX = ScreenSpot.LEFT.x.toFloat()
                                leftY = ScreenSpot.LEFT.y.toFloat()
                                rightX = ScreenSpot.RIGHT.x.toFloat()
                                rightY = ScreenSpot.RIGHT.y.toFloat()
                                flushChanges()
                            }
                            PrimaryButton(str(R.string.done)) { closeAndCommit() }
                        }
                    }
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        ScreenSpotCanvas(
                            getLeftX = { leftX },
                            getLeftY = { leftY },
                            getRightX = { rightX },
                            getRightY = { rightY },
                            activeLeft = activeLeft,
                            highlightBoth = movingLeft && movingRight,
                            image = if (useLastGame) imageBitmap else null,
                            getPhase = { phase },
                            previewLabel = if (imageBitmap == null) str(R.string.preview) else null,
                            getSampledPair = { currentUiPair() },
                            modifier = Modifier
                                .heightIn(max = 304.dp)
                                .aspectRatio(16f / 9f, matchHeightConstraintsFirst = true)
                                .focusRequester(canvasFocus),
                            onSelect = { activeLeft = it },
                            onMoveFloat = { isLeft, nx, ny ->
                                if (isLeft) {
                                    leftX = nx.coerceIn(0f, 100f)
                                    leftY = ny.coerceIn(0f, 100f)
                                } else {
                                    rightX = nx.coerceIn(0f, 100f)
                                    rightY = ny.coerceIn(0f, 100f)
                                }
                                markMoved()
                            },
                            onMoveDone = { flushChanges() },
                            onToggleActive = { activeLeft = !activeLeft },
                        )
                    }
                }
            }
        }
        LaunchedEffect(Unit) { runCatching { canvasFocus.requestFocus() } }
    }
}

private const val STICK_SPEED_PCT_PER_SEC = 72f
private const val SPOT_COMMIT_DEBOUNCE_NS = 180_000_000L

private fun spotDotColor(colour: Rgb, colors: VoimaColors): Color = colour.color()

@Composable
private fun SpotPill(label: String, colour: () -> Rgb, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalVoimaColors.current
    val fg = if (selected) Voima.OnAccent else Voima.Text
    val borderCol = if (selected) Color.White.copy(alpha = 0.75f) else Voima.Border
    Row(
        Modifier.defaultMinSize(minHeight = 36.dp)
            .focusClick(ChipShape, role = Role.RadioButton, outset = if (selected) FilledFocusOutset else DpSize.Zero, selected = selected, onClick = onClick)
            .semantics { this.selected = selected; contentDescription = label }
            .background(if (selected) Voima.AccentFill else Voima.Sunken, ChipShape)
            .padding(start = 8.dp, end = 14.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(18.dp)) {
            val r = size.minDimension / 2f
            drawCircle(spotDotColor(colour(), colors), r)
            drawCircle(borderCol, r - 0.5.dp.toPx(), style = Stroke(1.dp.toPx()))
        }
        Spacer(Modifier.width(8.dp))
        Txt(label, style = VoimaType.BodyStrong.copy(color = fg), maxLines = 1)
    }
}

@Composable
private fun ScreenSpotCanvas(
    getLeftX: () -> Float,
    getLeftY: () -> Float,
    getRightX: () -> Float,
    getRightY: () -> Float,
    activeLeft: Boolean,
    highlightBoth: Boolean,
    image: androidx.compose.ui.graphics.ImageBitmap?,
    getPhase: () -> Float,
    previewLabel: String?,
    getSampledPair: () -> StickPair,
    modifier: Modifier = Modifier,
    onSelect: (Boolean) -> Unit,
    onMoveFloat: (isLeft: Boolean, x: Float, y: Float) -> Unit,
    onMoveDone: () -> Unit,
    onToggleActive: () -> Unit,
) {
    val colors = LocalVoimaColors.current
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val curActiveLeft by rememberUpdatedState(activeLeft)
    val curOnSelect by rememberUpdatedState(onSelect)
    val curOnMoveFloat by rememberUpdatedState(onMoveFloat)
    val curOnMoveDone by rememberUpdatedState(onMoveDone)
    val shape = remember { RoundedCornerShape(14.dp) }
    val measurer = rememberTextMeasurer()
    val labelStyle = VoimaType.Label

    Box(
        modifier
            .semantics {
                contentDescription = str(R.string.screen_spots)
            }
            .focusMark(focused || FocusMarkPreview.showAll, shape, FilledFocusOutset)
            .onKeyEvent { e ->
                val toggle = e.key == Key.DirectionCenter || e.key == Key.ButtonA || e.key == Key.Enter || e.key == Key.NumPadEnter
                if (toggle) {
                    if (e.type == KeyEventType.KeyUp) onToggleActive()
                    return@onKeyEvent true
                }
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                val step = if (e.nativeKeyEvent.repeatCount >= HELD_REPEATS) 8f else 4f
                val cx = if (curActiveLeft) getLeftX() else getRightX()
                val cy = if (curActiveLeft) getLeftY() else getRightY()
                val next = when (e.key) {
                    Key.DirectionLeft -> if (cx <= 0f) null else (cx - step).coerceAtLeast(0f) to cy
                    Key.DirectionRight -> if (cx >= 100f) null else (cx + step).coerceAtMost(100f) to cy
                    Key.DirectionUp -> if (cy <= 0f) null else cx to (cy - step).coerceAtLeast(0f)
                    Key.DirectionDown -> if (cy >= 100f) null else cx to (cy + step).coerceAtMost(100f)
                    else -> null
                }
                if (next == null) {
                    val edgeRepeat = e.nativeKeyEvent.repeatCount > 0 &&
                        (e.key == Key.DirectionUp || e.key == Key.DirectionDown || e.key == Key.DirectionLeft || e.key == Key.DirectionRight)
                    return@onKeyEvent edgeRepeat
                }
                curOnMoveFloat(curActiveLeft, next.first, next.second)
                curOnMoveDone()
                true
            }
            .focusMember()
            .focusable(interactionSource = source)
            .pointerInput(Unit) {
                val inset = SpotInset.toPx()
                val grabRadiusPx = 48.dp.toPx()
                val grabRadiusSq = grabRadiusPx * grabRadiusPx
                fun toPercent(p: Offset): Pair<Float, Float> {
                    val w = (size.width - 2 * inset).coerceAtLeast(1f)
                    val h = (size.height - 2 * inset).coerceAtLeast(1f)
                    val x = ((p.x - inset) / w).coerceIn(0f, 1f) * 100f
                    val y = ((p.y - inset) / h).coerceIn(0f, 1f) * 100f
                    return x to y
                }
                fun toPx(xPct: Float, yPct: Float): Offset {
                    val w = size.width - 2 * inset
                    val h = size.height - 2 * inset
                    return Offset(inset + w * xPct / 100f, inset + h * yPct / 100f)
                }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    val posL = toPx(getLeftX(), getLeftY())
                    val posR = toPx(getRightX(), getRightY())
                    val dLeft = (down.position - posL).getDistanceSquared()
                    val dRight = (down.position - posR).getDistanceSquared()
                    val nearLeft = dLeft <= grabRadiusSq
                    val nearRight = dRight <= grabRadiusSq
                    val grabLeft = when {
                        nearLeft && nearRight -> if (dLeft == dRight) curActiveLeft else dLeft < dRight
                        nearLeft -> true
                        nearRight -> false
                        else -> dLeft <= dRight
                    }
                    curOnSelect(grabLeft)
                    val grabbedPos = if (grabLeft) posL else posR
                    val grabbedDirectly = if (grabLeft) nearLeft else nearRight
                    // Preserve finger-to-pin offset when grabbing a pin directly so it never jumps on touch-down.
                    val grabOffset = if (grabbedDirectly) grabbedPos - down.position else Offset.Zero
                    if (!grabbedDirectly) {
                        val (nx, ny) = toPercent(down.position)
                        curOnMoveFloat(grabLeft, nx, ny)
                    }
                    drag(down.id) { change ->
                        val (nx, ny) = toPercent(change.position + grabOffset)
                        curOnMoveFloat(grabLeft, nx, ny)
                        change.consume()
                    }
                    curOnMoveDone()
                }
            }
            .clip(shape)
            .drawWithCache {
                val inset = SpotInset.toPx()
                val outline = shape.createOutline(size, layoutDirection, this)
                val rHalo = 22.dp.toPx()
                val rOuter = 15.dp.toPx()
                val rMid = 13.dp.toPx()
                val rInner = 11.dp.toPx()
                val textL = measurer.measure("L", labelStyle)
                val textR = measurer.measure("R", labelStyle)
                val textPreview = previewLabel?.let { measurer.measure(it, labelStyle) }
                val gridColor = Color.White.copy(alpha = 0.20f)
                val scene = if (image == null) ScreenPreviewPicture(this) else null
                onDrawBehind {
                    val lx = getLeftX()
                    val ly = getLeftY()
                    val rx = getRightX()
                    val ry = getRightY()
                    val sampled = getSampledPair()
                    if (image != null) {
                        drawImage(
                            image = image,
                            dstOffset = IntOffset.Zero,
                            dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                        )
                    } else {
                        scene?.run { draw(getPhase()) }
                    }
                    // Center crosshair so spots can be placed symmetrically.
                    drawLine(gridColor, Offset(size.width / 2f, inset), Offset(size.width / 2f, size.height - inset), 1.dp.toPx())
                    drawLine(gridColor, Offset(inset, size.height / 2f), Offset(size.width - inset, size.height / 2f), 1.dp.toPx())
                    if (textPreview != null) {
                        val padX = 12.dp.toPx()
                        val padY = 8.dp.toPx()
                        drawText(
                            textPreview,
                            color = Color.White.copy(alpha = 0.85f),
                            topLeft = Offset(size.width - textPreview.size.width - padX, padY),
                        )
                    }
                    drawOutline(outline, colors.border, style = Stroke(1.5.dp.toPx()))

                    fun drawPin(xPct: Float, yPct: Float, rgb: Rgb, label: androidx.compose.ui.text.TextLayoutResult, active: Boolean) {
                        val c = Offset(
                            inset + (size.width - 2 * inset) * xPct / 100f,
                            inset + (size.height - 2 * inset) * yPct / 100f,
                        )
                        val fill = spotDotColor(rgb, colors)
                        if (active) {
                            drawCircle(colors.accent.copy(alpha = 0.35f), rHalo, c)
                            drawCircle(colors.accent, rOuter + 3.dp.toPx(), c, style = Stroke(2.dp.toPx()))
                        }
                        drawCircle(Color.White, rOuter, c)
                        drawCircle(Color.Black.copy(alpha = 0.72f), rMid, c)
                        drawCircle(fill, rInner, c)
                        val light = 0.2126f * rgb.r + 0.7152f * rgb.g + 0.0722f * rgb.b > 155
                        val textTint = if (light) VoimaColors.Light.text else Color.White
                        drawText(
                            label,
                            color = textTint,
                            topLeft = Offset(c.x - label.size.width / 2f, c.y - label.size.height / 2f),
                        )
                    }
                    if (activeLeft) {
                        drawPin(rx, ry, sampled.right, textR, active = highlightBoth)
                        drawPin(lx, ly, sampled.left, textL, active = true)
                    } else {
                        drawPin(lx, ly, sampled.left, textL, active = highlightBoth)
                        drawPin(rx, ry, sampled.right, textR, active = true)
                    }
                }
            },
    )
}

private val SpotInset = 18.dp
