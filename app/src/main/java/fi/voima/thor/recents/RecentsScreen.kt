package fi.voima.thor.recents

import android.graphics.BlurMaskFilter
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.zIndex
import fi.voima.thor.R
import fi.voima.thor.core.Thor
import fi.voima.thor.core.str
import fi.voima.thor.ui.components.BUTTON_SHAPES
import fi.voima.thor.ui.components.ChipShape
import fi.voima.thor.ui.components.FaceButtons
import fi.voima.thor.ui.components.buttonShapes
import fi.voima.thor.ui.components.shapedText
import fi.voima.thor.ui.theme.LeftToRight
import fi.voima.thor.ui.theme.Nunito
import fi.voima.thor.ui.theme.VoimaColors
import kotlin.math.abs
import kotlin.math.roundToInt

private val Accent = VoimaColors.Dark.accent
private val CardDark = Color(0xFF20272F)
private val PlainDark = Color(0xFF0A0C0E)
/** Top of the action button group on the 1920x1080 stage: right under the card's name (ends at 828.5) with no overlap. */
private const val HINTS_Y = 880f
/** Room around a card for its ring, shadow and name: a layer that fades cuts off what is outside it. */
private const val PAD = 130f

/** Turns the [Stage]'s measures into this screen's, for a font size of any setting too. */
private class Measure(val px: Float, private val density: Float, private val fontScale: Float) {
    fun dp(v: Float) = Dp(v * px / density)
    fun sp(v: Float) = TextUnit(v * px / density / fontScale, TextUnitType.Sp)
}

/** The recent apps screen. Only transforms and strengths change while it moves, and no frame is drawn while it stands still. */
@Composable
internal fun RecentsScreen(
    row: RecentsRow,
    buttons: FaceButtons,
    alternativeHints: Boolean = false,
    /** Nothing behind this screen may show through, not even while one backdrop fades into the next. */
    solid: Boolean = false,
    backdrop: () -> Backdrop,
) {
    LaunchedEffect(row) { row.show(); row.run() }
    val colors = if (isSystemInDarkTheme()) VoimaColors.Dark else VoimaColors.Light
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val m = remember(maxWidth, density) { Measure(constraints.maxWidth / Stage.W, density.density, density.fontScale) }
        val hints = remember { mutableStateMapOf<PadButton, Rect>() }
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = row.strength }.touches(row, m, hints)) {
            if (solid && backdrop() != Backdrop.Home) Box(Modifier.fillMaxSize().graphicsLayer { alpha = row.backdropAlpha }.background(PlainDark))
            Crossfade(backdrop(), Modifier.fillMaxSize().graphicsLayer { alpha = row.backdropAlpha }, tween(260), label = "backdrop") {
                when (it) {
                    Backdrop.Home -> Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .7f)))
                    Backdrop.Plain -> Box(Modifier.fillMaxSize().background(PlainDark))
                    is Backdrop.Blurred -> Image(it.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.Medium)
                }
            }
            val wideShadow = remember { shadow(Stage.CARD_W) }
            val squareShadow = remember(row.bottomCardW) { shadow(row.bottomCardW) }
            for (card in row.cards + row.going) key(card.id) {
                Card(
                    row, card, m,
                    if (!card.home && card.screen == Thor.BOTTOM_DISPLAY) squareShadow else wideShadow,
                    compactName = alternativeHints && row.current === card,
                )
            }
            if (alternativeHints) {
                AlternativeHints(row, buttons, colors, m)
            } else {
                Hints(row, buttons, colors, m, hints)
            }
        }
    }
}

@Composable
private fun Word(text: String, m: Measure, size: Float, weight: Int, color: Color, modifier: Modifier = Modifier, align: TextAlign = TextAlign.Start) =
    Word(AnnotatedString(text), m, size, weight, color, modifier, align)

/** [text] with what follows [start] less bright. In a language that puts it in another order it all stays as it is. */
private fun dimmedAfter(start: String, text: String): AnnotatedString =
    if (!text.startsWith(start)) AnnotatedString(text)
    else buildAnnotatedString { append(start); withStyle(SpanStyle(Color(0x9EFFFFFF))) { append(text.removePrefix(start)) } }

@Composable
private fun Word(text: AnnotatedString, m: Measure, size: Float, weight: Int, color: Color, modifier: Modifier = Modifier, align: TextAlign = TextAlign.Start) =
    BasicText(
        text, modifier, LeftToRight.merge(TextStyle(color, m.sp(size), FontWeight(weight), fontFamily = Nunito, textAlign = align)),
        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, inlineContent = if (text.any { it in BUTTON_SHAPES }) buttonShapes(color) else emptyMap(),
    )

@Composable
private fun Card(row: RecentsRow, card: AppCard, m: Measure, shadow: ImageBitmap, compactName: Boolean = false) {
    val cardW = row.widthOf(card)
    val width = cardW + 2 * PAD
    val height = Stage.CARD_H + 2 * PAD
    val maxNameWide = minOf(Stage.NAME_WIDE, (cardW - 182f).coerceAtLeast(200f))
    val maxNameSmall = minOf(Stage.NAME_SMALL, maxNameWide)
    Box(
        Modifier.zIndex(card.order).unbounded(m.dp(width), m.dp(height)).graphicsLayer {
            val at = row.place(card)
            translationX = (at.x - width / 2) * m.px
            translationY = (at.y - height / 2) * m.px
            scaleX = at.scale
            scaleY = at.scale
            transformOrigin = TransformOrigin.Center
        }.fade { row.place(card).alpha },
    ) {
        Canvas(Modifier.offset(m.dp(PAD - SHADOW_ROOM), m.dp(PAD - SHADOW_ROOM + 24)).size(m.dp(cardW + 2 * SHADOW_ROOM), m.dp(Stage.CARD_H + 2 * SHADOW_ROOM))) {
            drawImage(shadow, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), filterQuality = FilterQuality.Low)
        }
        val ring by animateFloatAsState(if (row.shown && row.current === card) 1f else 0f, tween(90), label = "ring")
        Canvas(Modifier.offset(m.dp(PAD), m.dp(PAD)).size(m.dp(cardW), m.dp(Stage.CARD_H)).graphicsLayer { clip = false }) {
            if (ring > 0) {
                val out = 15 * m.px
                val line = 6 * m.px
                val box = Size(size.width + 2 * out, size.height + 2 * out)
                drawRoundRect(Accent.copy(alpha = .16f * ring), Offset(-out, -out), box, CornerRadius(45 * m.px))
                drawRoundRect(
                    Accent.copy(alpha = ring), Offset(-out + line / 2, -out + line / 2), Size(box.width - line, box.height - line),
                    CornerRadius(42 * m.px), Stroke(line),
                )
            }
        }
        Box(
            Modifier.offset(m.dp(PAD), m.dp(PAD)).size(m.dp(cardW), m.dp(Stage.CARD_H)).graphicsLayer {
                // Full screen it has square corners, as the app itself.
                shape = RoundedCornerShape(30 * m.px * if (card.order == 3f) row.open else 1f)
                clip = true
            }.background(CardDark),
            contentAlignment = Alignment.Center,
        ) {
            // One that comes late fades in instead of popping up; the front app is already on screen so it shows solid immediately.
            val loaded = animateFloatAsState(if (card.picture == Picture.Loading) 0f else 1f, tween(160), label = "picture")
            val pictureAlpha: () -> Float = if (card === row.front) ({ 1f }) else ({ loaded.value })
            when (val picture = card.picture) {
                is Picture.Shot -> Canvas(Modifier.fillMaxSize().fade(pictureAlpha)) { cover(picture.image) }
                Picture.None -> if (card.home) {
                    Box(
                        Modifier.fade(pictureAlpha).size(m.dp(190f)).clip(RoundedCornerShape(m.dp(46f))).background(Color.White.copy(alpha = .12f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Home, null, Modifier.size(m.dp(110f)), tint = Color.White)
                    }
                } else {
                    card.icon?.let { Image(it, null, Modifier.fade(pictureAlpha).size(m.dp(190f)).clip(RoundedCornerShape(m.dp(46f)))) }
                }
                Picture.Loading -> Unit
            }
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = .24f * abs(row.place(card).side) * row.open }.background(Color.Black))
        }
        Row(
            Modifier.offset(m.dp(PAD + 4), m.dp(PAD + 627)).graphicsLayer {
                val side = row.place(card).side
                if (side < 0) translationX = (cardW - 8 - (if (card.home) 0 else 78) - 92 - card.nameWidth).coerceAtLeast(0f) * -side * m.px
            }.fade { (1 - .28f * abs(row.place(card).side)) * row.open },
            Arrangement.spacedBy(m.dp(22f)), Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(m.dp(70f)).clip(RoundedCornerShape(m.dp(18f))).then(
                    if (card.home) Modifier.background(Color.White.copy(alpha = .14f)) else Modifier,
                ),
                contentAlignment = Alignment.Center,
            ) {
                if (card.home) Icon(Icons.Rounded.Home, null, Modifier.size(m.dp(42f)), tint = Color.White)
                else card.icon?.let { Image(it, null, Modifier.fillMaxSize()) }
            }
            Word(
                card.name, m, 46f, 800, Color.White,
                Modifier.widthIn(max = m.dp(if (compactName) minOf(470f, maxNameWide) else if (card.wide) maxNameWide else maxNameSmall)).onSizeChanged { card.nameWidth = it.width / m.px },
            )
        }
        if (!compactName) Canvas(
            Modifier.offset(m.dp(PAD + cardW - 8 - 33.5f), m.dp(PAD + 643)).size(m.dp(33.5f), m.dp(38f)).graphicsLayer {
                val side = row.place(card).side
                // Pull the icon onto the visible part of a wide right neighbour; a square neighbour's right edge is already on screen.
                val pull = ((cardW - 680f) / (Stage.CARD_W - 680f)).coerceIn(0f, 1f) * 511f
                if (side > 0) translationX = -pull * side * m.px
                scaleX = mix(1f, 1 / Stage.SMALL, abs(side))
                scaleY = scaleX
                transformOrigin = TransformOrigin(1f, .5f)
            }.fade { .9f * (1 - .28f * abs(row.place(card).side)) * row.open },
        ) { if (!card.home) twoScreens(card.screen == Thor.TOP_DISPLAY) }
    }
}

/** Two screens, the filled one is the app's. */
private fun DrawScope.twoScreens(top: Boolean) {
    val u = size.height / 34
    fun screen(x: Float, y: Float, w: Float, h: Float, on: Boolean) {
        val radius = CornerRadius(3 * u)
        if (on) drawRoundRect(Color.White, Offset(x * u, y * u), Size(w * u, h * u), radius, Fill)
        drawRoundRect(Color.White, Offset(x * u, y * u), Size(w * u, h * u), radius, Stroke(2.4f * u))
    }
    screen(1.5f, 1.5f, 27f, 14f, top)
    screen(5f, 19f, 20f, 13.5f, !top)
}

private fun DrawScope.cover(image: ImageBitmap) {
    val part = Blur.crop(image.width, image.height, if (size.height > 0f) size.width / size.height else 16f / 9f)
    drawImage(
        image, IntOffset(part.left, part.top), IntSize(part.width(), part.height()),
        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), filterQuality = FilterQuality.Medium,
    )
}

@Composable
private fun Hints(row: RecentsRow, buttons: FaceButtons, colors: VoimaColors, m: Measure, places: MutableMap<PadButton, Rect>) {
    Row(
        Modifier.fillMaxWidth().offset(y = m.dp(HINTS_Y)).graphicsLayer { alpha = row.hintAlpha; translationY = row.lift * m.px },
        Arrangement.spacedBy(m.dp(18f), Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        val card = row.current
        if (card != null) {
            Hint(PadButton.A, buttons, colors, row, m, places, primary = true) { fg ->
                HintWord(str(R.string.recents_open), fg, m)
            }
        }
        if (row.canMinimize) {
            Hint(PadButton.L1, buttons, colors, row, m, places) { fg ->
                Row(horizontalArrangement = Arrangement.spacedBy(m.dp(8f)), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.CloseFullscreen, contentDescription = null, tint = fg, modifier = Modifier.size(m.dp(28f)))
                    HintWord(str(R.string.minimize), fg, m)
                }
            }
        }
        if (card != null && !card.home) {
            Hint(PadButton.X, buttons, colors, row, m, places) { fg ->
                Row(horizontalArrangement = Arrangement.spacedBy(m.dp(8f)), verticalAlignment = Alignment.CenterVertically) {
                    HintWord(str(R.string.recents_move), fg, m)
                    Icon(
                        if (card.screen == Thor.TOP_DISPLAY) Icons.Rounded.ArrowDownward else Icons.Rounded.ArrowUpward,
                        contentDescription = null,
                        tint = fg,
                        modifier = Modifier.size(m.dp(32f)),
                    )
                }
            }
        }
        Hint(PadButton.R1, buttons, colors, row, m, places, enabled = row.canSwap) { fg ->
            HintWord(str(R.string.swap), fg, m)
        }
        if (card != null && !card.home) {
            Hint(PadButton.Y, buttons, colors, row, m, places) { fg ->
                HintWord(str(R.string.recents_close), fg, m)
            }
        }
        if (card?.home == true && row.apps > 0) {
            Hint(PadButton.Y, buttons, colors, row, m, places) { fg ->
                HintWord(str(R.string.recents_close_all), fg, m)
            }
        }
    }
}

@Composable
private fun HintWord(text: String, color: Color, m: Measure, modifier: Modifier = Modifier) =
    Word(text, m, 32f, 700, color, modifier)

@Composable
private fun Hint(
    button: PadButton,
    buttons: FaceButtons,
    colors: VoimaColors,
    row: RecentsRow,
    m: Measure,
    places: MutableMap<PadButton, Rect>,
    primary: Boolean = false,
    enabled: Boolean = true,
    text: @Composable (Color) -> Unit,
) {
    // What isn't drawn or enabled can't be tapped.
    DisposableEffect(button, enabled) {
        if (!enabled) places.remove(button)
        onDispose { places.remove(button) }
    }
    val down = enabled && row.pressed == button
    val holding = button == PadButton.Y && row.holding
    val held by animateFloatAsState(
        if (holding) 1f else 0f, if (holding) tween(480, delayMillis = 120, easing = LinearEasing) else snap(), label = "hold",
    )
    val label = buttons.name(button.code!!)
    val fill = when {
        !enabled -> colors.sunken.copy(alpha = if (colors.dark) 0.55f else 0.72f)
        down -> if (primary) colors.accent else colors.accentFill
        primary -> colors.accentFill
        else -> colors.raised.copy(alpha = if (colors.dark) 0.90f else 0.95f)
    }
    val fg = when {
        !enabled -> colors.muted.copy(alpha = 0.65f)
        primary || down -> colors.onAccent
        else -> colors.text
    }
    val badgeFill = when {
        !enabled -> colors.text.copy(alpha = 0.08f)
        primary || down -> colors.onAccent.copy(alpha = 0.24f)
        else -> colors.sunken
    }
    val borderColor = if (!primary && !down && enabled) colors.border.copy(alpha = if (colors.dark) 0.55f else 0.70f) else Color.Transparent
    Row(
        Modifier
            .height(m.dp(102f))
            .graphicsLayer {
                val s = if (down) 0.95f else 1f
                scaleX = s
                scaleY = s
            }
            .onGloballyPositioned { if (enabled) places[button] = it.boundsInParent() else places.remove(button) }
            .background(fill, ChipShape)
            .then(if (borderColor != Color.Transparent) Modifier.border(m.dp(2f), borderColor, ChipShape) else Modifier)
            .padding(start = m.dp(22f), end = m.dp(32f)),
        Arrangement.spacedBy(m.dp(16f)), Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .height(m.dp(56f))
                .widthIn(min = m.dp(56f))
                .background(badgeFill, ChipShape)
                .padding(horizontal = if (label.length > 1) m.dp(14f) else m.dp(0f)),
            contentAlignment = Alignment.Center,
        ) {
            if (button == PadButton.Y) Canvas(Modifier.requiredSize(m.dp(68f))) {
                if (held > 0) drawArc(if (down) colors.onAccent else colors.accent, -90f, 360 * held, false, style = Stroke(6 * m.px, cap = StrokeCap.Butt))
            }
            Word(shapedText(label), m, if (label.length > 1) 23f else 28f, 800, fg)
        }
        text(fg)
    }
}

/** Alternative layout rendered for comparison only: round icon buttons with letter badges beside the selected app's name. */
@Composable
private fun AlternativeHints(row: RecentsRow, buttons: FaceButtons, colors: VoimaColors, m: Measure) {
    val card = row.current ?: return
    val top = Stage.CARD_Y - Stage.CARD_H / 2 + 622f
    val rightEdge = (Stage.W + row.widthOf(card)) / 2
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = row.hintAlpha }) {
        Row(
            Modifier
                .offset(x = m.dp(rightEdge - 380f), y = m.dp(top))
                .widthIn(min = m.dp(380f)),
            Arrangement.spacedBy(m.dp(18f), Alignment.End),
            Alignment.CenterVertically,
        ) {
            AltIconHint(PadButton.A, Icons.AutoMirrored.Rounded.OpenInNew, buttons, colors, m, primary = true)
            if (row.canMinimize) {
                AltIconHint(PadButton.L1, Icons.Rounded.CloseFullscreen, buttons, colors, m)
            }
            if (!card.home) {
                AltIconHint(
                    PadButton.X,
                    if (card.screen == Thor.TOP_DISPLAY) Icons.Rounded.ArrowDownward else Icons.Rounded.ArrowUpward,
                    buttons, colors, m,
                )
            }
            AltIconHint(PadButton.R1, Icons.Rounded.SwapVert, buttons, colors, m, enabled = row.canSwap)
            if (!card.home || row.apps > 0) {
                AltIconHint(PadButton.Y, Icons.Rounded.Close, buttons, colors, m)
            }
        }
    }
}

@Composable
private fun AltIconHint(
    button: PadButton,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    buttons: FaceButtons,
    colors: VoimaColors,
    m: Measure,
    primary: Boolean = false,
    enabled: Boolean = true,
) {
    val label = buttons.name(button.code!!)
    val fill = when {
        !enabled -> colors.sunken.copy(alpha = if (colors.dark) 0.55f else 0.72f)
        primary -> colors.accentFill
        else -> colors.raised.copy(alpha = if (colors.dark) 0.90f else 0.95f)
    }
    val fg = when {
        !enabled -> colors.muted.copy(alpha = 0.65f)
        primary -> colors.onAccent
        else -> colors.text
    }
    val borderColor = if (!primary && enabled) colors.border.copy(alpha = if (colors.dark) 0.55f else 0.70f) else Color.Transparent
    Box(Modifier.size(m.dp(82f))) {
        Box(
            Modifier
                .size(m.dp(74f))
                .background(fill, CircleShape)
                .then(if (borderColor != Color.Transparent) Modifier.border(m.dp(2f), borderColor, CircleShape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(m.dp(36f)))
        }
        Box(
            Modifier
                .align(Alignment.BottomEnd)
                .height(m.dp(32f))
                .widthIn(min = m.dp(32f))
                .background(if (primary) colors.raised else colors.accentFill, ChipShape)
                .padding(horizontal = if (label.length > 1) m.dp(7f) else m.dp(0f)),
            contentAlignment = Alignment.Center,
        ) {
            Word(shapedText(label), m, if (label.length > 1) 15f else 18f, 800, if (primary) colors.text else colors.onAccent)
        }
    }
}

private fun Modifier.touches(row: RecentsRow, m: Measure, hints: Map<PadButton, Rect>) = pointerInput(row, m) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        row.touched = true
        // Touch areas follow the buttons at HINTS_Y and never reach up onto the cards.
        val inRow = down.position - Offset(0f, HINTS_Y * m.px)
        val hint = hints.entries.firstOrNull { (_, box) -> box.contains(inRow) }?.key
        if (hint != null) row.press(hint) else row.touch(down.position.x / m.px, down.position.y / m.px, down.uptimeMillis)
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
            if (change == null || !change.pressed) {
                // A touch that Android takes away arrives as a release that is used already. It asked for nothing.
                val cancelled = change == null || change.isConsumed
                if (hint == null) row.lift(cancelled, change?.uptimeMillis ?: down.uptimeMillis) else if (cancelled) row.letGoOfAll() else row.release(hint)
                break
            }
            if (hint == null) row.drag(change.position.x / m.px, change.position.y / m.px, change.uptimeMillis)
        }
    }
}

/** Apart from the layer that moves: a fading layer can cut off what it holds at the place it moved from. */
private fun Modifier.fade(strength: () -> Float) = graphicsLayer { alpha = strength() }

/** Its own size from the top left corner, also where that is more than the screen has. */
private fun Modifier.unbounded(width: Dp, height: Dp) = layout { measurable, _ ->
    val placed = measurable.measure(Constraints.fixed(width.roundToPx(), height.roundToPx()))
    layout(0, 0) { placed.place(0, 0) }
}

private const val SHADOW_ROOM = 100f

/** The soft shadow of a card, drawn once and small: it has no detail to lose. */
private fun shadow(cardWidth: Float): ImageBitmap {
    val small = 8f
    val bitmap = android.graphics.Bitmap.createBitmap(
        ((cardWidth + 2 * SHADOW_ROOM) / small).toInt(), ((Stage.CARD_H + 2 * SHADOW_ROOM) / small).toInt(), android.graphics.Bitmap.Config.ARGB_8888,
    )
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99000000.toInt()
        maskFilter = BlurMaskFilter(6f, BlurMaskFilter.Blur.NORMAL)
    }
    val at = SHADOW_ROOM / small
    android.graphics.Canvas(bitmap).drawRoundRect(at, at, at + cardWidth / small, at + Stage.CARD_H / small, 30 / small, 30 / small, paint)
    return bitmap.asImageBitmap()
}
