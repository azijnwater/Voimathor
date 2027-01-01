@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package fi.voima.thor.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.IntSize
import fi.voima.thor.R
import fi.voima.thor.core.str
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.pointerInput
import fi.voima.thor.ui.Motion
import fi.voima.thor.ui.search.soughtAs
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaColors
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Cards and rail items. */
val RowShape = RoundedCornerShape(18.dp)
/** Pills: segmented controls, buttons, switches. */
val ChipShape = RoundedCornerShape(50)
val CardShape = RoundedCornerShape(20.dp)

/** Below this screen width (the 468 dp bottom screen) the app uses its compact layouts. */
val CompactWidth = 600.dp

/** Whether the app runs on a compact screen (see [CompactWidth]): stack side-by-side layouts, wrap chip groups. */
@Composable
fun compactWidth(): Boolean = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp < CompactWidth

/**
 * The focus mark: a light accent tint filling the element's shape (behind its content, so rows with no background of
 * their own become a visible block) and a solid accent ring hugging that shape. Elements with their own fill (chips,
 * buttons) cover the tint and show the ring.
 *
 * [outset] grows the mark past the element's bounds. Rows set it: their text runs to their edges, so a mark on the
 * bounds would sit on the text. Chips keep 0: chip rows scroll sideways and clip anything outside.
 */
@Composable
fun Modifier.focusMark(focused: Boolean, shape: Shape, outset: DpSize = DpSize.Zero, accent: Color = Voima.Accent): Modifier = drawWithContent {
    if (!focused) { drawContent(); return@drawWithContent }
    val ox = outset.width.toPx()
    val oy = outset.height.toPx()
    val area = Size(size.width + 2 * ox, size.height + 2 * oy)
    translate(-ox, -oy) { drawOutline(shape.createOutline(area, layoutDirection, this), accent.copy(alpha = FOCUS_TINT)) }
    drawContent()
    val w = 2.5.dp.toPx()
    val ring = shape.createOutline(Size(area.width - w, area.height - w), layoutDirection, this)
    translate(w / 2 - ox, w / 2 - oy) { drawOutline(ring, accent, style = Stroke(w)) }
}

/** How far a row's focus mark reaches past the row: into the card's side padding, and a little above and below. */
val RowFocusOutset = DpSize(12.dp, 3.dp)

/** Accent-filled buttons: an accent ring on the fill would vanish, so the ring sits outside it with a tinted gap. */
val FilledFocusOutset = DpSize(4.dp, 4.dp)

/** The focus mark's fill: the accent at this alpha. */
private const val FOCUS_TINT = 0.16f

/**
 * Test-only switch: draw every focus mark at once. Robolectric's native graphics can't hold focus, so without this no
 * screenshot ever shows a mark; ScreenTourFocusTest turns it on to render each page with all marks visible.
 */
@androidx.annotation.VisibleForTesting
object FocusMarkPreview { @Volatile var showAll = false }

/** The sounds of a press and of a switch that turned on or off. */
class PressSounds(val press: () -> Unit, val turned: (Boolean) -> Unit)

/** The sounds of every control below it, as in setup. */
val LocalPressSound = androidx.compose.runtime.staticCompositionLocalOf<PressSounds?> { null }

/**
 * Clickable + focusable with the focus mark. A/Enter/D-pad centre activate it; the Thor's A button reaches it as
 * the DPAD_CENTER fallback key.
 */
@Composable
fun Modifier.focusClick(
    shape: Shape = RowShape,
    enabled: Boolean = true,
    role: Role = Role.Button,
    outset: DpSize = DpSize.Zero,
    pressSound: Boolean = true,
    selected: Boolean = false,
    onClick: () -> Unit,
): Modifier {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val sound = LocalPressSound.current
    return this
        .focusMember(enabled = enabled, selected = selected)
        .focusMark(focused || FocusMarkPreview.showAll, shape, outset)
        .then(if (enabled) PressMark(source, shape, outset, Voima.Text) else Modifier)
        .clickable(interactionSource = source, indication = null, enabled = enabled, role = role) { if (pressSound) sound?.press?.invoke(); onClick() }
}

/**
 * Takes the focus itself while no control inside has it, as after a touch. Android would otherwise hand the next press of
 * Y or A, as a click, to the first control it finds, such as Close. Until a control has the focus again, A and the D-pad
 * give it to one through [land], Y does nothing, and B still goes back.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun Modifier.holdsFocus(land: () -> Unit): Modifier {
    val input = androidx.compose.ui.platform.LocalInputModeManager.current
    val self = remember { androidx.compose.ui.focus.FocusRequester() }
    var alone by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    // A key answered here on its way down. The control that got the focus would take its release for a press.
    var taken by remember { mutableStateOf<Key?>(null) }
    LaunchedEffect(focused) { if (!focused) runCatching { self.requestFocus() } }
    return onPreviewKeyEvent { e ->
        val pressed = e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0
        if (!pressed && e.key == taken) {
            if (e.type == KeyEventType.KeyUp) taken = null
            return@onPreviewKeyEvent true
        }
        if (pressed) taken = null
        if (!alone || e.key !in PressKeys && e.key !in MoveKeys && e.key != Key.ButtonY) return@onPreviewKeyEvent false
        if (pressed) {
            // Held on, a direction moves on from there.
            taken = e.key.takeIf { it !in MoveKeys }
            if (e.key != Key.ButtonY) {
                // Android leaves touch mode for the D-pad but not for A, and in touch mode no control takes the focus.
                runCatching { input.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard) }
                runCatching(land)
            }
        }
        true
    }
        .focusRequester(self)
        .onFocusChanged { alone = it.isFocused; focused = it.hasFocus }
        .focusTarget()
}

/** What Android's key map turns into a press on a control that has the focus, Y aside. */
private val PressKeys = setOf(
    Key.ButtonA, Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.ButtonStart, Key.ButtonThumbLeft, Key.ButtonThumbRight,
)
internal val MoveKeys = setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)

/**
 * A titled card. Children stack with a hairline between each, like Cocoon's settings list. Rows ([SettingRow] and
 * friends) are the usual children; plain [Txt] notes and button rows sit in the same card.
 */
@Composable
fun Section(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier.soughtAs(title, section = true).fillMaxWidth().padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (title.isNotEmpty()) BasicText(title, Modifier.padding(start = 8.dp), style = VoimaType.Caption)
        Card(content = content)
    }
}

/** The card body of a [Section]: raised surface, children separated by hairlines. */
@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val bounds = remember { IntArrayHolder() }
    val divider = Voima.Surface
    val gap = 5.dp
    Layout(
        content,
        modifier.fillMaxWidth()
            .shadow(1.dp, CardShape, clip = false)
            .background(Voima.Raised, CardShape)
            .padding(horizontal = 16.dp, vertical = 2.dp)
            .drawBehind {
                val line = 1.dp.toPx()
                bounds.values.forEach { y -> drawRect(divider, Offset(0f, y - line / 2), Size(size.width, line)) }
            },
    ) { measurables, constraints ->
        val pad = gap.roundToPx()
        val child = constraints.copy(minHeight = 0, minWidth = 0)
        // Spacers and other slivers get no row of their own (and no divider).
        val placeables = measurables.map { it.measure(child) }.filter { it.height > 12.dp.roundToPx() }
        val height = placeables.sumOf { it.height + 2 * pad }
        val dividers = IntArray((placeables.size - 1).coerceAtLeast(0))
        layout(constraints.maxWidth, height.coerceAtLeast(constraints.minHeight)) {
            var y = 0
            placeables.forEachIndexed { i, p ->
                p.placeRelative(0, y + pad)
                y += p.height + 2 * pad
                if (i < dividers.size) dividers[i] = y
            }
            bounds.values = dividers
        }
    }
}

private class IntArrayHolder { var values: IntArray = IntArray(0) }

@Composable
fun Txt(text: String, modifier: Modifier = Modifier, style: TextStyle = VoimaType.Body, maxLines: Int = Int.MAX_VALUE) {
    if (text.any { it in BUTTON_SHAPES }) BasicText(shapedText(text), modifier, style, maxLines = maxLines, overflow = TextOverflow.Ellipsis, inlineContent = buttonShapes(style.color))
    else BasicText(text, modifier, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

@Composable
fun RowIcon(icon: ImageVector, tint: Color = Voima.Text, size: Dp = 24.dp) =
    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(size))

/**
 * A settings row: optional icon, title and short description on the left, [trailing] control on the right. The whole
 * row is one focus target when [onClick] is set. [app] shows that package's own icon. A control that [stretches] takes the
 * whole line when it stands under the title.
 */
@Composable
fun SettingRow(
    label: String,
    detail: String? = null,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    icon: ImageVector? = null,
    app: String? = null,
    stretches: Boolean = false,
    pressSound: Boolean = true,
    trailing: @Composable () -> Unit = {},
) {
    FocusStrip {
        val base = modifier.fillMaxWidth().heightIn(min = 46.dp).soughtAs(label)
        Layout(
            content = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (icon != null) {
                        RowIcon(icon)
                        Spacer(Modifier.width(RowIconGap))
                    }
                    if (app != null) {
                        AppIcon(app)
                        Spacer(Modifier.width(RowIconGap))
                    }
                    Column {
                        Txt(label, style = VoimaType.RowTitle)
                        if (detail != null) Txt(detail, style = VoimaType.Muted, maxLines = 2)
                    }
                }
                Box { trailing() }
            },
            modifier = (if (onClick != null) base.focusClick(outset = RowFocusOutset, pressSound = pressSound, onClick = onClick) else base).padding(vertical = 2.dp),
        ) { (title, control), c ->
            val gap = RowControlGap.roundToPx()
            val titleWant = title.maxIntrinsicWidth(c.maxHeight)
            val controlWant = control.maxIntrinsicWidth(c.maxHeight)
            // A description has two lines, so beside the control it needs a bit over half its width.
            // Never narrower than its longest word, or that breaks in the middle.
            val titleMin = maxOf(minOf(titleWant, RowTitleMin.roundToPx()), title.minIntrinsicWidth(c.maxHeight), if (detail != null) (titleWant * 0.55f).roundToInt() else 0)
            val loose = c.copy(minWidth = 0, minHeight = 0)
            if (c.maxWidth - gap - controlWant >= titleMin) {
                // Side by side: the control at its own width on the right, the title in what is left.
                val cp = control.measure(loose.copy(maxWidth = if (stretches) controlWant else c.maxWidth - gap - titleMin))
                val tp = title.measure(loose.copy(maxWidth = c.maxWidth - gap - cp.width))
                val h = maxOf(tp.height, cp.height, c.minHeight)
                layout(c.maxWidth, h) {
                    tp.place(0, (h - tp.height) / 2)
                    cp.place(c.maxWidth - cp.width, (h - cp.height) / 2)
                }
            } else {
                // Too narrow (the bottom screen): the control goes under the title, lined up with its text.
                val indent = if (icon != null) (24.dp + RowIconGap).roundToPx() else if (app != null) (AppIconSize + RowIconGap).roundToPx() else 0
                val tp = title.measure(loose)
                val cp = control.measure(loose.copy(maxWidth = c.maxWidth - indent))
                val between = 6.dp.roundToPx()
                val h = maxOf(tp.height + between + cp.height + between, c.minHeight)
                layout(c.maxWidth, h) {
                    tp.place(0, 0)
                    cp.place(indent, tp.height + between)
                }
            }
        }
    }
}

private val RowIconGap = 14.dp
private val RowControlGap = 16.dp
/** The narrowest a row title gets beside its control before the control moves under it. */
private val RowTitleMin = 120.dp

/** A row that opens a sub-page: current [value] (if any) and a chevron on the right. */
@Composable
fun NavRow(
    label: String,
    detail: String? = null,
    icon: ImageVector? = null,
    value: String? = null,
    modifier: Modifier = Modifier,
    app: String? = null,
    onClick: () -> Unit,
) {
    SettingRow(label, detail, modifier, onClick = onClick, icon = icon, app = app) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (value != null) Txt(value, style = VoimaType.BodyStrong.copy(color = Voima.Muted), maxLines = 1)
            Spacer(Modifier.width(6.dp))
            RowIcon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, tint = Voima.Text, size = 22.dp)
        }
    }
}

@Composable
fun Switch(on: Boolean) {
    val lit = animateFloatAsState(if (on) 1f else 0f, Motion.slide(), label = "switch")
    val off = Voima.Sunken
    val accent = Voima.Accent
    Box(
        Modifier.size(width = 48.dp, height = 28.dp)
            .drawBehind { drawRoundRect(lerp(off, accent, lit.value.coerceIn(0f, 1f)), cornerRadius = CornerRadius(size.height / 2)) }.padding(3.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.graphicsLayer { translationX = 20.dp.toPx() * lit.value.coerceIn(-0.05f, 1.05f) }
                .size(22.dp).shadow(2.dp, CircleShape).background(Color.White, CircleShape),
        )
    }
}

@Composable
fun ToggleRow(
    label: String,
    checked: Boolean,
    detail: String? = null,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    app: String? = null,
    modifier: Modifier = Modifier,
    onChange: (Boolean) -> Unit,
) {
    // A disabled row stays focusable (so D-pad focus never jumps away) but ignores A and shows a dimmed switch.
    val pressed = switchPress(checked)
    SettingRow(label, detail, modifier, onClick = { pressed(); if (enabled) onChange(!checked) }, icon = icon, app = app, pressSound = false) {
        Box(if (enabled) Modifier else Modifier.alpha(0.4f)) { Switch(checked) }
    }
}

/**
 * What a press on a switch calls. The switch answers with On or Off once it has turned, and as any other control when it doesn't,
 * as on the way to a permission. A change without a press is silent.
 */
@Composable
private fun switchPress(checked: Boolean): () -> Unit {
    val sounds by rememberUpdatedState(LocalPressSound.current)
    val now by rememberUpdatedState(checked)
    val scope = rememberCoroutineScope()
    return {
        val before = now
        scope.launch {
            val turned = withTimeoutOrNull(SWITCH_TURNS_MS) { snapshotFlow { now }.first { it != before } }
            if (turned == null) sounds?.press?.invoke() else sounds?.turned?.invoke(turned)
        }
    }
}

private const val SWITCH_TURNS_MS = 150L

/**
 * Single choice as a segmented pill (Cocoon's Solid | Glass). Each segment is a focus target; D-pad moves between
 * them, A selects.
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
fun <T> ChoiceChips(options: List<T>, selected: T?, label: (T) -> String, modifier: Modifier = Modifier, onSelect: (T) -> Unit) {
    FocusStrip {
        if (compactWidth()) {
            // On the narrow bottom screen the set wraps, so no chip sits off screen.
            FlowRow(
                modifier.background(Voima.Sunken, WrappedChipsShape).padding(5.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                options.forEach { o -> Chip(label(o), o == selected) { onSelect(o) } }
            }
        } else {
            // One line, as Cocoon's pills; a set wider than the row scrolls (D-pad focus scrolls it along).
            Row(
                modifier.background(Voima.Sunken, ChipShape)
                    .horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(5.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                options.forEach { o -> Chip(label(o), o == selected) { onSelect(o) } }
            }
        }
    }
}

private val WrappedChipsShape = RoundedCornerShape(23.dp)

/** One segment of a [ChoiceChips] pill. */
@Composable
fun Chip(text: String, selected: Boolean, minHeight: Dp = 36.dp, onClick: () -> Unit) {
    val lift = animateFloatAsState(if (selected) 1f else 0f, Motion.answer(), label = "chip")
    val ink by animateColorAsState(if (selected) Voima.Text else Voima.Muted, Motion.answer(), label = "chip text")
    val fill = Voima.Lift
    Box(
        Modifier.defaultMinSize(minHeight = minHeight).focusClick(ChipShape, role = Role.RadioButton, selected = selected, onClick = onClick)
            .graphicsLayer {
                shadowElevation = 2.dp.toPx() * lift.value
                shape = ChipShape
            }
            .drawBehind { if (lift.value > 0f) drawRoundRect(fill, cornerRadius = CornerRadius(size.height / 2), alpha = lift.value) }
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(text, style = VoimaType.BodyStrong.copy(color = ink), maxLines = 1) }
}

/**
 * An on/off chip for picking several items at once (not one of a set, which is [ChoiceChips]): on is accent-filled
 * with a check mark, off is a plain sunken pill. A/Enter toggles it.
 */
@Composable
fun CheckChip(text: String, checked: Boolean, icon: ImageVector? = null, onClick: () -> Unit) {
    val fg by animateColorAsState(if (checked) Voima.OnAccent else Voima.Text, Motion.answer(), label = "check chip text")
    val fill by animateColorAsState(if (checked) Voima.AccentFill else Voima.Sunken, Motion.answer(), label = "check chip")
    Row(
        Modifier.defaultMinSize(minHeight = 40.dp)
            .focusClick(ChipShape, role = Role.Checkbox, outset = if (checked) FilledFocusOutset else DpSize.Zero, onClick = onClick)
            .semantics { toggleableState = androidx.compose.ui.state.ToggleableState(checked) }
            .background(fill, ChipShape)
            .animateContentSize(Motion.slide(IntSize.VisibilityThreshold))
            .padding(start = if (checked || icon != null) 10.dp else 16.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val mark = icon ?: Icons.Rounded.Check.takeIf { checked }
        if (mark != null) {
            RowIcon(mark, tint = fg, size = 20.dp)
            Spacer(Modifier.width(6.dp))
        }
        Txt(text, style = VoimaType.BodyStrong.copy(color = fg), maxLines = 1)
    }
}

/**
 * A choice row. A few short options show as a segmented pill on the right; longer lists show the current value in a
 * dropdown pill that opens the options inline under the row (pad-friendly: no popup to trap focus), in [columns] when
 * there is room for more than one.
 */
@Composable
fun <T> ChoiceRow(
    label: String,
    detail: String? = null,
    options: List<T>,
    selected: T?,
    optionLabel: (T) -> String,
    icon: ImageVector? = null,
    inline: Boolean = options.size <= 4 && options.sumOf { optionLabel(it).length } <= 26,
    columns: Int = 1,
    onSelect: (T) -> Unit,
) {
    if (inline) {
        SettingRow(label, detail, icon = icon) { ChoiceChips(options, selected, optionLabel, onSelect = onSelect) }
        return
    }
    var open by rememberSaveable(label) { mutableStateOf(false) }
    val whole = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    // B closes the list before it leaves the page.
    androidx.activity.compose.BackHandler(enabled = open) { open = false }
    Column(Modifier.bringIntoViewRequester(whole)) {
        val toggle = {
            open = !open
            // Near the bottom of a page the options would open below the edge.
            if (open) scope.launch { whole.showAll() }
        }
        SettingRow(label, detail, onClick = toggle, icon = icon) {
            @Suppress("UNCHECKED_CAST")
            DropPill(if (selected in options) optionLabel(selected as T) else str(R.string.choose), open)
        }
        if (open) {
            Column(Modifier.fillMaxWidth().dropsIn().padding(start = if (icon != null) 38.dp else 0.dp, top = 2.dp)) {
                options.chunked(columns).forEach { line ->
                    FocusStrip {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            line.forEach { o ->
                                val isSel = o == selected
                                Row(
                                    Modifier.weight(1f).heightIn(min = 40.dp)
                                        .focusClick(selected = isSel) { onSelect(o); open = false }
                                        .background(if (isSel) Voima.Accent.copy(alpha = 0.12f) else Color.Transparent, RowShape)
                                        .padding(horizontal = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Txt(optionLabel(o), Modifier.weight(1f), style = if (isSel) VoimaType.BodyStrong.copy(color = Voima.Accent) else VoimaType.Body)
                                    if (isSel) RowIcon(Icons.Rounded.Check, tint = Voima.Accent, size = 22.dp)
                                }
                            }
                            // The last line keeps its columns' width.
                            repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}

/** A list that opens under its row: there at once, and settling the last few pixels. */
@Composable
internal fun Modifier.dropsIn(): Modifier {
    val open = remember { Animatable(0.25f) }
    LaunchedEffect(open) { open.animateTo(1f, Motion.enter()) }
    return graphicsLayer {
        alpha = open.value
        translationY = -10.dp.toPx() * (1f - open.value)
    }
}

/** The value at the end of a row that opens a list under itself. */
@Composable
internal fun DropPill(text: String, open: Boolean) {
    Row(
        Modifier.widthIn(max = 320.dp).background(Voima.Sunken.copy(alpha = 0.6f), ChipShape).padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Txt(text, Modifier.weight(1f, fill = false), style = VoimaType.BodyStrong, maxLines = 1)
        val turn = animateFloatAsState(if (open) 180f else 0f, Motion.slide(), label = "arrow")
        Box(Modifier.graphicsLayer { rotationZ = turn.value }) { RowIcon(Icons.Rounded.ArrowDropDown, size = 24.dp) }
    }
}

/** Scrolls until everything in it is in view, or its top when it is taller than the page. Waits for a change just made. */
internal suspend fun BringIntoViewRequester.showAll() {
    repeat(2) { withFrameNanos { } }
    bringIntoView()
}

/** Like [showAll], with [room] pixels from its top on in view. */
internal suspend fun BringIntoViewRequester.showWithBelow(room: Float) {
    repeat(2) { withFrameNanos { } }
    bringIntoView(Rect(0f, 0f, 1f, room))
}

/**
 * `-  value  +` stepper. Focus the row and press D-pad Left/Right to step (repeats while held); touch uses the
 * buttons. Replaces free sliders so values are exact and pad-friendly.
 */
@Composable
fun Stepper(
    label: String,
    value: String,
    detail: String? = null,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    onDec: () -> Unit,
    onInc: () -> Unit,
) {
    // A disabled stepper stays focusable (D-pad focus never jumps away) but ignores Left/Right and the buttons.
    val keys = Modifier.onKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
        when (e.key) {
            Key.DirectionLeft -> { if (enabled) onDec(); true }
            Key.DirectionRight -> { if (enabled) onInc(); true }
            else -> false
        }
    }
    SettingRow(label, detail, modifier = keys, onClick = {}, icon = icon) {
        Row(
            (if (enabled) Modifier else Modifier.alpha(0.4f)).background(Voima.Sunken, ChipShape).padding(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StepButton(Icons.Rounded.ChevronLeft) { if (enabled) onDec() }
            Txt(
                value,
                Modifier.shadow(1.dp, ChipShape).background(Voima.Lift, ChipShape).widthIn(min = 72.dp).padding(horizontal = 12.dp, vertical = 5.dp),
                style = VoimaType.BodyStrong.copy(textAlign = TextAlign.Center),
                maxLines = 1,
            )
            StepButton(Icons.Rounded.ChevronRight) { if (enabled) onInc() }
        }
    }
}

/**
 * A slider row: the track and the value on the right. Focus the row and press D-pad Left/Right to move to the next
 * multiple of [step] (repeats while held); touch taps or drags the track. [onChange] gets each new whole value, at
 * once, so the device can follow live. A on the row runs [onClick]. [track] paints the track instead of the accent fill.
 */
@Composable
fun SliderRow(
    label: String,
    value: Int,
    range: IntRange,
    step: Int,
    valueText: (Int) -> String,
    detail: String? = null,
    track: Brush? = null,
    icon: ImageVector? = null,
    onClick: () -> Unit = {},
    onChange: (Int) -> Unit,
) {
    // What the row shows follows the D-pad or the finger at once; [value] takes over again once they rest, so a
    // write that lands late never pulls the thumb back mid-move.
    var shown by remember { mutableIntStateOf(value) }
    var movedAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(value, movedAt) {
        delay((movedAt + SliderSettleMs - SystemClock.uptimeMillis()).coerceAtLeast(0))
        shown = value
    }
    // A touch keeps the callback it started with.
    val change by rememberUpdatedState(onChange)
    fun set(v: Int) {
        movedAt = SystemClock.uptimeMillis()
        val next = v.coerceIn(range)
        if (next == shown) return
        shown = next
        change(next)
    }
    val keys = Modifier.onKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
        when (e.key) {
            Key.DirectionLeft -> { set(((shown + step - 1) / step - 1) * step); true }
            Key.DirectionRight -> { set((shown / step + 1) * step); true }
            else -> false
        }
    }
    val fraction = (shown - range.first).toFloat() / (range.last - range.first).coerceAtLeast(1)
    val sunken = Voima.Sunken
    val accent = Voima.Accent
    val border = Voima.Border
    SettingRow(label, detail, modifier = keys, onClick = onClick, icon = icon, stretches = true) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Measured after the value, which stands at the right edge; the track takes the rest.
            Canvas(
                Modifier.weight(1f).width(SliderWidth).height(32.dp)
                    .pointerInput(range) {
                        fun at(x: Float) = range.first + ((x / size.width).coerceIn(0f, 1f) * (range.last - range.first)).roundToInt()
                        awaitEachGesture {
                            // Consumed, so the row's own click (A's action) doesn't also fire on a touch.
                            val down = awaitFirstDown().also { it.consume() }
                            set(at(down.position.x))
                            horizontalDrag(down.id) { set(at(it.position.x)); it.consume() }
                        }
                    },
            ) {
                val bar = 8.dp.toPx()
                val thumb = 11.dp.toPx()
                val y = size.height / 2
                val left = Offset(thumb, y - bar / 2)
                val width = size.width - 2 * thumb
                val x = thumb + width * fraction
                val corner = CornerRadius(bar / 2)
                if (track != null) {
                    drawRoundRect(track, left, Size(width, bar), corner)
                } else {
                    drawRoundRect(sunken, left, Size(width, bar), corner)
                    drawRoundRect(accent, left, Size(x - thumb, bar), corner)
                }
                drawCircle(border, thumb + 1.dp.toPx(), Offset(x, y))
                drawCircle(Color.White, thumb, Offset(x, y))
            }
            Txt(
                valueText(shown),
                Modifier.widthIn(min = 58.dp).padding(start = 8.dp),
                style = VoimaType.BodyStrong.copy(textAlign = TextAlign.End),
                maxLines = 1,
            )
        }
    }
}

private val SliderWidth = 160.dp
private const val SliderSettleMs = 1_000L

@Composable
private fun StepButton(icon: ImageVector, onClick: () -> Unit) {
    Box(Modifier.size(32.dp).focusProperties { canFocus = false }.clickable(onClick = onClick), contentAlignment = Alignment.Center) { RowIcon(icon, size = 24.dp) }
}

/**
 * A single-line text input row: label on the left, the field on the right. The field is the focus target; D-pad
 * Up/Down leave it, Left/Right move the cursor.
 */
@Composable
fun TextInputRow(label: String, value: String, placeholder: String = "", modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    FocusStrip {
        Row(modifier.fillMaxWidth().heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(label, Modifier.weight(0.4f), style = VoimaType.RowTitle)
            Spacer(Modifier.width(16.dp))
            Box(
                Modifier.weight(0.6f).heightIn(min = 38.dp)
                    .focusMark(focused || FocusMarkPreview.showAll, ChipShape)
                    .background(Voima.Sunken, ChipShape).padding(horizontal = 14.dp, vertical = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty() && placeholder.isNotEmpty()) Txt(placeholder, style = VoimaType.Muted, maxLines = 1)
                androidx.compose.foundation.text.BasicTextField(
                    value = value,
                    onValueChange = onChange,
                    singleLine = true,
                    textStyle = VoimaType.Body,
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(Voima.Accent),
                    interactionSource = source,
                    modifier = Modifier.fillMaxWidth().focusMember(),
                )
            }
        }
    }
}

/** A live reading: small caption over a mono number. Non-focusable. */
@Composable
fun Metric(label: String, value: String, icon: ImageVector, modifier: Modifier = Modifier) {
    Column(modifier.background(Voima.Surface, RowShape).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RowIcon(icon, tint = Voima.Muted, size = 16.dp)
            Spacer(Modifier.width(6.dp))
            Txt(label, style = VoimaType.Muted, maxLines = 1)
        }
        Txt(value, style = VoimaType.Metric, maxLines = 1)
    }
}

enum class Status { OK, WARN, ERROR }

@Composable
fun StatusDot(status: Status, modifier: Modifier = Modifier) {
    Box(modifier.size(12.dp).background(when (status) { Status.OK -> Voima.Ok; Status.WARN -> Voima.Warn; Status.ERROR -> Voima.Error }, CircleShape))
}

@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier.defaultMinSize(minHeight = 40.dp).focusClick(ChipShape, enabled = enabled, outset = FilledFocusOutset, onClick = onClick)
            .background(if (enabled) Voima.AccentFill else Voima.Sunken, ChipShape).padding(horizontal = 20.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(text, style = VoimaType.BodyStrong.copy(color = if (enabled) Voima.OnAccent else Voima.Muted)) }
}

@Composable
fun DangerButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier.defaultMinSize(minHeight = 40.dp).focusClick(ChipShape, enabled = enabled, outset = FilledFocusOutset, onClick = onClick)
            .background(if (enabled) Voima.ErrorFill else Voima.Sunken, ChipShape).padding(horizontal = 20.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(text, style = VoimaType.BodyStrong.copy(color = if (enabled) Voima.OnAccent else Voima.Muted)) }
}

@Composable
fun SecondaryButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.defaultMinSize(minHeight = 40.dp).focusClick(ChipShape, onClick = onClick)
            .background(Voima.Sunken, ChipShape).padding(horizontal = 20.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(text, style = VoimaType.BodyStrong) }
}

/**
 * Compact pill for inline row actions (copy, configure). When [enabled] is false it stays focusable, so D-pad focus
 * is not lost when an action becomes unavailable, but shows muted text and ignores A.
 */
@Composable
fun SmallButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier.defaultMinSize(minWidth = 48.dp, minHeight = 34.dp).focusClick(ChipShape) { if (enabled) onClick() }
            .background(Voima.Sunken, ChipShape).padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(text, style = VoimaType.BodyStrong.copy(color = if (enabled) Voima.Text else Voima.Muted)) }
}

/**
 * The look of a [SmallButton] for a row whose whole surface is the focus target (the row's onClick does the action):
 * shows that pressing the row does something, without a second focus stop inside it.
 */
@Composable
fun ActionPill(text: String, accent: Boolean = false) {
    Box(
        Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 34.dp).background(if (accent) Voima.AccentFill else Voima.Sunken, ChipShape)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(text, style = VoimaType.BodyStrong.copy(color = if (accent) Voima.OnAccent else Voima.Text), maxLines = 1) }
}

/** A colour sample. With [onClick] it is a focusable choice; [selected] shows a check, as Cocoon's accent picker. */
@Composable
fun ColorSwatch(color: Color, selected: Boolean, modifier: Modifier = Modifier, size: Dp = 44.dp, onClick: (() -> Unit)? = null) {
    val base = modifier.size(size)
    val clickable = if (onClick != null) {
        base.semantics { this.selected = selected }.focusClick(ChipShape, role = Role.RadioButton, onClick = onClick)
    } else base
    Box(
        clickable.background(color, CircleShape).border(1.dp, Voima.Border, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) RowIcon(Icons.Rounded.Check, tint = if (color.luminance() > 0.6f) VoimaColors.Light.text else Color.White, size = size * 0.55f)
    }
}

private fun Color.luminance(): Float = 0.2126f * red + 0.7152f * green + 0.0722f * blue

/**
 * The top of a sub-page: a back pill naming the page it returns to (B does the same), then the sub-page title. Inside
 * the app shell the shell pins it above the scrolling content, so the title never scrolls away.
 */
@Composable
fun SubPageHeader(parent: String, title: String, onBack: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    val nav = fi.voima.thor.ui.LocalNav.current
    if (nav == null) {
        SubPageTitle(parent, title, onBack)
        return
    }
    val back by rememberUpdatedState(onBack)
    androidx.compose.runtime.DisposableEffect(nav, parent, title) {
        val header = fi.voima.thor.ui.PinnedHeader(parent, title) { back() }
        nav.header = header
        onDispose { if (nav.header === header) nav.header = null }
    }
}

/** The drawn row of a [SubPageHeader]. */
@Composable
fun SubPageTitle(parent: String, title: String, onBack: () -> Unit) {
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.focusClick(ChipShape, onClick = onBack).background(Voima.Sunken, ChipShape).padding(start = 6.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RowIcon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, size = 22.dp)
            Txt(parent, style = VoimaType.BodyStrong)
        }
        Spacer(Modifier.width(14.dp))
        Txt(title, style = VoimaType.Heading)
    }
}

/**
 * Keep editing, Discard or Save, while [gate] holds a way out of a page with an unsaved draft. Save asks for focus
 * first, so A keeps the work; B (dismiss) is Keep editing.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DraftPrompt(gate: fi.voima.thor.ui.DraftGate) {
    if (gate.pending == null) return
    val draft = gate.draft ?: return
    val first = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.ui.window.Dialog(onDismissRequest = gate::keep) {
        WithFocusNavigation {
            FocusArea {
                Column(
                    Modifier.holdsFocus { first.requestFocus() }.background(Voima.Raised, RowShape).padding(24.dp).widthIn(max = 460.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Txt(str(R.string.save_changes_to_x, draft.name), style = VoimaType.Heading)
                    Txt(str(R.string.leaving_now_loses_them), style = VoimaType.Muted)
                    FocusFlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp, Alignment.End), Arrangement.spacedBy(8.dp)) {
                        SecondaryButton(str(R.string.keep_editing)) { gate.keep() }
                        SecondaryButton(str(R.string.discard)) { gate.discard() }
                        PrimaryButton(str(R.string.save), Modifier.focusRequester(first)) { gate.save() }
                    }
                }
            }
        }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    }
}

/**
 * Whether System > Advanced settings is on. Pages show their tuning and diagnostic rows only then; hiding a row never
 * changes its setting.
 */
@Composable
fun advanced(): Boolean {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val settings = remember(ctx) { fi.voima.thor.core.settings.VoimaSettings.get(ctx) }
    val s by settings.state.collectAsState()
    return s.advancedSettings
}
