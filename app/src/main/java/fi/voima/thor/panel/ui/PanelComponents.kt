package fi.voima.thor.panel.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import fi.voima.thor.panel.model.RingGaugePolicy
import fi.voima.thor.panel.model.RingGaugeUpdate
import fi.voima.thor.panel.theme.PanelPalette
import fi.voima.thor.panel.theme.RingGaugeColors
import fi.voima.thor.panel.theme.VerticalFillSpec
import fi.voima.thor.ui.Motion
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Small labels in gauges and cards. In a light theme the third colour is too faint to read. */
internal val PanelPalette.smallLabel: Color get() = if (isDark) tertiary else secondary

/** How long a slider keeps the player's value while Android has not reported it yet. */
private const val SETTLE_MS = 700L

/** Visual variant for [PanelTileButton]. */
enum class PanelTileVariant {
    MODE,
    QUICK_SETTING,
    NAV_BAR,
}

/** Draws a [VerticalFillSpec] (solid base + optional vertical gradient overlay) clipped to [shape]. */
fun Modifier.verticalFill(spec: VerticalFillSpec, shape: Shape): Modifier =
    this
        .clip(shape)
        .background(spec.baseColor, shape)
        .then(
            if (spec.isGradient) Modifier.drawWithCache {
                val stops = spec.stops.map { it.fraction to it.color }.toTypedArray()
                val gradient = Brush.verticalGradient(colorStops = stops)
                onDrawBehind { drawRect(gradient) }
            } else Modifier,
        )

/** A ring that breathes around what setup asks the player to tap. */
@Composable
internal fun Modifier.setupPointer(on: Boolean): Modifier {
    if (!on) return this
    val accent = LocalPanelPalette.current.accent
    val glow = rememberInfiniteTransition(label = "setup_pointer")
        .animateFloat(0.3f, 1f, infiniteRepeatable(tween(850), RepeatMode.Reverse), label = "setup_pointer")
    return drawWithContent {
        drawContent()
        val corner = CornerRadius(14.dp.toPx())
        drawRoundRect(accent, cornerRadius = corner, alpha = 0.14f * glow.value)
        drawRoundRect(accent, cornerRadius = corner, alpha = glow.value, style = Stroke(2.5.dp.toPx()))
    }
}

/**
 * Reusable Thor panel tile button used on the Mode page, Settings quick-toggle grid, and nav bar.
 *
 * Exact stock Thor geometry:
 * - Circle diameter: `50.5` raw dp (`× tileScale`)
 * - Icon size: `26` raw dp (`51.5%` of circle)
 * - Top gap: `8` raw dp, gap between circle & label: `0`, label box height: `29` raw dp
 * - Typography: `11` / `12.5` raw sp (`× textScale`), 2 lines, centered, ellipsis
 */
@Composable
fun PanelTileButton(
    icon: PanelIcon,
    label: String,
    selected: Boolean,
    variant: PanelTileVariant,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    showLabel: Boolean = true,
    tileScale: Float = 1f,
    textScale: Float = 1f,
    labelMaxWidth: Dp? = null,
) {
    val palette = LocalPanelPalette.current
    val effectiveTextScale = if (variant == PanelTileVariant.QUICK_SETTING) textScale else 1f

    val circleSize = 50.5f.tdp * tileScale
    val iconSize = 26f.tdp * tileScale
    val topGap = 8f.tdp * tileScale
    val labelHeight = 29f.tdp * tileScale
    val defaultWidth = when (variant) {
        PanelTileVariant.QUICK_SETTING -> 82f.tdp
        PanelTileVariant.MODE, PanelTileVariant.NAV_BAR -> 72.5f.tdp
    }
    val resolvedLabelWidth = labelMaxWidth ?: defaultWidth

    val motion = rememberTileMotion(selected)
    val scope = rememberCoroutineScope()

    val iconTint = if (selected) palette.activeTileIconTint else palette.inactiveTileIconTint
    val labelColor = if (selected) palette.primary else palette.secondary

    Column(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(10.tdp))
            .panelClick(
                enabled = enabled, onLongClick = onLongClick,
                onClick = { scope.launch { motion.nod() }; onClick() },
            )
            .semantics {
                if (!showLabel) {
                    contentDescription = label
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(modifier = Modifier.height(topGap))

        Box(
            modifier = Modifier
                .size(circleSize)
                .clip(CircleShape)
                .tileFill(palette.activeTileFill, palette.fifth, motion),
            contentAlignment = Alignment.Center,
        ) {
            PanelIconImage(
                icon = icon,
                contentDescription = if (showLabel) null else label,
                tint = iconTint,
                modifier = Modifier.size(iconSize).nods(motion, icon),
            )
        }

        if (showLabel) {
            Box(
                modifier = Modifier
                    .width(resolvedLabelWidth)
                    .height(labelHeight),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = panelLabel(label),
                        color = labelColor,
                        fontSize = 11f.tsp * effectiveTextScale,
                        lineHeight = 12.5f.tsp * effectiveTextScale,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/**
 * Horizontal slider bar for Brightness, Volume, and Stick Lights (Mode page & Lights dialog).
 *
 * - Left label box: `5` raw dp start padding, `42` raw dp width, `11.3` / `13` raw sp
 * - Track: `19%` vertical inset, `8` raw dp horizontal padding, `15` raw dp corner radius, `fifth` fill
 * - Leading icon inside track: `7.5` raw dp start padding, `55%` of track height
 * - With [onIconClick], the icon's end of the track is a button of its own; a drag that starts on it still moves the slider.
 *   An upright track too short to leave a third for setting the value has no button
 * - Tap commits immediately (`temporary = false`), horizontal drag streams `temporary = true` and commits on end/cancel
 */
@Composable
fun PanelSlider(
    value: Int,
    onValueChange: (percent: Int, temporary: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    labelWidth: Dp = 42.tdp,
    icon: PanelIcon? = null,
    isFillDimmed: Boolean = false,
    minValue: Int = 0,
    maxValue: Int = 100,
    snap: (Int) -> Int = { it },
    iconLabel: String? = null,
    onIconClick: (() -> Unit)? = null,
    /** Fills from the bottom up, without a label. */
    upright: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
) {
    val palette = LocalPanelPalette.current
    var isDragging by remember { mutableStateOf(false) }
    var dragPercent by remember { mutableIntStateOf(value) }
    var trackLengthPx by remember { mutableFloatStateOf(1f) }
    // From the first touch, before it is known whether the finger drags.
    var touched by remember { mutableStateOf(false) }
    // After the finger lifts, its value stays until the real one has followed.
    var settling by remember { mutableStateOf(false) }
    LaunchedEffect(settling, value) {
        if (settling && value != dragPercent) delay(SETTLE_MS)
        settling = false
    }

    // The panel can close under the finger, and a gesture taken away reports no end. What was only set temporarily would
    // then never be saved.
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    DisposableEffect(Unit) {
        onDispose { if (isDragging) latestOnValueChange(dragPercent, false) }
    }

    val displayedValue = if (isDragging || settling) dragPercent else value.coerceIn(minValue, maxValue)
    fun set(percent: Int) {
        dragPercent = percent
        settling = true
        latestOnValueChange(percent, false)
    }
    val fraction = (displayedValue.toFloat() / maxValue.coerceAtLeast(1)).coerceIn(0f, 1f)
    // The fill follows the finger, and glides to a value that comes from anywhere else.
    val shownFraction by animateFloatAsState(fraction, if (isDragging) Motion.follow() else Motion.slide(), label = "slider")
    val grip by animateFloatAsState(if (isDragging || touched) 1f else 0f, Motion.lift(), label = "grip")
    val minFraction = (minValue.toFloat() / maxValue.coerceAtLeast(1)).coerceIn(0f, 1f)
    val dimmed = isFillDimmed && !isDragging
    val fillColor = if (dimmed) palette.dimmedSliderFill else palette.sliderFill
    val iconTint = if (!palette.isStock && displayedValue >= 12 && !dimmed) {
        palette.onAccent
    } else {
        palette.primary
    }

    fun percentAt(at: Offset): Int {
        val along = if (upright) trackLengthPx - at.y else at.x
        val rawFraction = (along / trackLengthPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
        return snap((rawFraction * maxValue).roundToInt().coerceIn(minValue, maxValue))
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(15.tdp)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        if (label != null && labelWidth > 0.dp && !upright) {
            Box(
                modifier = Modifier
                    .padding(start = 5.tdp)
                    .width(labelWidth),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = panelLabel(label),
                    color = palette.primary,
                    fontSize = 11.3f.tsp,
                    lineHeight = 13f.tsp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .padding(horizontal = if (upright) 0.dp else 8.tdp),
            contentAlignment = Alignment.Center,
        ) {
            val verticalInset = if (upright) 0.dp else maxHeight * 0.19f
            val trackHeight = (maxHeight - verticalInset * 2).coerceAtLeast(12.dp)
            val iconSize = if (upright) min(maxWidth * 0.36f, 26.tdp) else trackHeight * 0.55f

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(trackHeight)
                    .semantics {
                        progressBarRangeInfo = ProgressBarRangeInfo(displayedValue.toFloat(), 0f..maxValue.toFloat())
                    }
                    .onSizeChanged { trackLengthPx = (if (upright) it.height else it.width).toFloat().coerceAtLeast(1f) }
                    // Under the finger the bar swells a little. An upright one has no room for that.
                    .graphicsLayer { if (!upright) scaleY = 1f + 0.09f * grip }
                    .clip(RoundedCornerShape(15.tdp))
                    .background(palette.fifth)
                    .drawBehind {
                        val filled = shownFraction.coerceIn(0f, 1f)
                        if (filled <= 0f) return@drawBehind
                        val length = (if (upright) size.height else size.width) * filled
                        val at = if (upright) Offset(0f, size.height - length) else Offset.Zero
                        drawRect(fillColor, at, if (upright) Size(size.width, length) else Size(length, size.height))
                        if (grip > 0.01f) {
                            // Light on the edge the finger holds.
                            val edge = 14.dp.toPx()
                            val light = Color.White.copy(alpha = 0.38f * grip.coerceAtMost(1f))
                            if (upright) drawRect(Brush.verticalGradient(listOf(light, Color.Transparent), at.y, at.y + edge), at, Size(size.width, minOf(edge, length)))
                            else drawRect(Brush.horizontalGradient(listOf(Color.Transparent, light), length - edge, length), Offset((length - edge).coerceAtLeast(0f), 0f), Size(minOf(edge, length), size.height))
                        }
                    }
                    .pointerInput(minValue, maxValue, upright) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            touched = true
                            try {
                                do { val finger = awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull { it.id == down.id } } while (finger?.pressed == true)
                            } finally {
                                touched = false
                            }
                        }
                    }
                    .pointerInput(minValue, maxValue, upright) {
                        detectTapGestures { set(percentAt(it)) }
                    }
                    .pointerInput(minValue, maxValue, upright) {
                        val start = { at: Offset ->
                            isDragging = true
                            dragPercent = percentAt(at)
                            latestOnValueChange(dragPercent, true)
                        }
                        val drag = { change: PointerInputChange, _: Float ->
                            change.consume()
                            val pct = percentAt(change.position)
                            if (pct != dragPercent) {
                                dragPercent = pct
                                latestOnValueChange(pct, true)
                            }
                        }
                        val end = {
                            isDragging = false
                            set(dragPercent)
                        }
                        if (upright) detectVerticalDragGestures(start, end, end, drag) else detectHorizontalDragGestures(start, end, end, drag)
                    },
                contentAlignment = Alignment.BottomStart,
            ) {
                if (minValue > 1 && minFraction > 0f && minFraction < 1f) {
                    Box(
                        modifier = (if (upright) Modifier.fillMaxWidth().fillMaxHeight(minFraction) else Modifier.fillMaxHeight().fillMaxWidth(minFraction))
                            .background(palette.primary.copy(alpha = 0.08f)),
                    )
                }
                if (icon != null) {
                    val hasRoom = !upright || iconSize + 20.tdp <= trackHeight * (2f / 3f)
                    val button = if (onIconClick == null || !hasRoom) Modifier else Modifier.panelClick(onClickLabel = iconLabel, onClick = onIconClick)
                    Box(
                        modifier = if (upright) {
                            Modifier.fillMaxWidth().then(button).padding(top = 10.tdp, bottom = 10.tdp)
                        } else {
                            Modifier.fillMaxHeight().then(button).padding(start = 7.5f.tdp, end = if (onIconClick == null) 0.dp else 7.5f.tdp)
                        },
                        contentAlignment = if (upright) Alignment.Center else Alignment.CenterStart,
                    ) {
                        PanelIconImage(
                            icon = icon,
                            contentDescription = null,
                            tint = iconTint,
                            // The sun turns with its slider, and every picture grows a little with the hold.
                            modifier = Modifier.size(iconSize).graphicsLayer {
                                val scale = 1f + 0.18f * grip
                                scaleX = scale
                                scaleY = scale
                                if (icon in SUNS) rotationZ = 180f * shownFraction
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Circular telemetry ring gauge (CPU, GPU, PWR, RAM) implementing [RingGaugePolicy].
 */
@Composable
fun PanelRingGauge(
    title: String,
    value: Float,
    fraction: Float,
    unit: String,
    ringColor: Color,
    modifier: Modifier = Modifier,
    bidirectional: Boolean = false,
) {
    val palette = LocalPanelPalette.current
    val targetFraction = if (bidirectional) {
        fraction.coerceIn(-1f, 1f)
    } else {
        fraction.coerceIn(0f, 1f)
    }

    val animatedFraction = remember { Animatable(0f) }
    var isInitial by remember { mutableStateOf(true) }
    val animateUpdates = !LocalPanelInGame.current

    LaunchedEffect(targetFraction, animateUpdates) {
        val decision = RingGaugePolicy.decide(
            currentFraction = animatedFraction.value,
            targetFraction = targetFraction,
            isInitial = isInitial,
            animateUpdates = animateUpdates,
        )
        isInitial = false
        when (decision) {
            RingGaugeUpdate.Skip -> Unit
            is RingGaugeUpdate.Snap -> animatedFraction.snapTo(decision.targetFraction)
            is RingGaugeUpdate.Animate -> animatedFraction.animateTo(
                targetValue = decision.toFraction,
                animationSpec = tween(
                    durationMillis = decision.durationMs,
                    easing = Easing { RingGaugePolicy.easeOutQuad(it) },
                ),
            )
        }
    }

    val arcColor = if (LocalPanelCardColor.current.alpha < 1f) ringColor
        else ringColor.copy(alpha = RingGaugeColors.RING_ARC_ALPHA)
    val trackColor = palette.fourth
    val topDotColor = palette.ringGaugeColors.topDot
    val formattedValue = remember(value) { RingGaugePolicy.formatValue(value) }

    BoxWithConstraints(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        val diameter = min(maxWidth, maxHeight)
        val density = LocalDensity.current
        val diameterPx = with(density) { diameter.toPx() }
        val titleSp = with(density) { (diameterPx * 0.13f).toSp() }
        val valueSp = with(density) { (diameterPx * 0.25f).toSp() }
        val unitSp = with(density) { (diameterPx * 0.13f).toSp() }

        Box(
            modifier = Modifier.size(diameter),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    // The ring's own layer: without it every animation frame redraws the whole card.
                    .graphicsLayer()
                    .drawWithCache {
                        val strokeWidth = size.minDimension * 0.055f
                        val inset = strokeWidth / 2f
                        val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
                        val topLeft = Offset(inset, inset)
                        val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                        val dotCenter = Offset(size.width / 2f, inset)
                        val dotRadius = strokeWidth * 0.425f
                        onDrawBehind {
                            // 360° background track
                            drawArc(
                                color = trackColor,
                                startAngle = 0f,
                                sweepAngle = 360f,
                                useCenter = false,
                                topLeft = topLeft,
                                size = arcSize,
                                style = stroke,
                            )

                            // Value arc from 12 o'clock (-90°)
                            val sweep = animatedFraction.value * 360f
                            if (sweep != 0f) {
                                drawArc(
                                    color = arcColor,
                                    startAngle = -90f,
                                    sweepAngle = sweep,
                                    useCenter = false,
                                    topLeft = topLeft,
                                    size = arcSize,
                                    style = stroke,
                                )
                            }

                            // 12 o'clock top cap dot
                            drawCircle(
                                color = topDotColor,
                                radius = dotRadius,
                                center = dotCenter,
                            )
                        }
                    },
            )

            // Title (top 44% box)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.44f)
                    .align(Alignment.TopCenter),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = title,
                    color = palette.smallLabel,
                    fontSize = titleSp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Value (full box, centered)
            Text(
                text = formattedValue,
                color = palette.primary,
                fontSize = valueSp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Clip,
            )

            // Unit (bottom 52% box)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.52f)
                    .align(Alignment.BottomCenter),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Text(
                    text = unit,
                    color = palette.smallLabel,
                    fontSize = unitSp,
                    maxLines = 1,
                    modifier = Modifier.padding(bottom = diameter * 0.14f),
                )
            }
        }
    }
}

/** `18` raw dp radio check circle used in option dialogs, Lights chips, and Close Tip checkbox. */
@Composable
fun PanelRadioCheck(
    checked: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    val mark = animateFloatAsState(if (checked) 1f else 0f, Motion.slide(), label = "mark")
    Box(
        modifier = modifier
            .size(18.tdp)
            .drawWithCache {
                val diameter = size.minDimension
                val center = Offset(size.width / 2f, size.height / 2f)
                val checkPath = Path().apply {
                    moveTo(size.width * 0.27f, size.height * 0.51f)
                    lineTo(size.width * 0.43f, size.height * 0.67f)
                    lineTo(size.width * 0.74f, size.height * 0.35f)
                }
                val checkStroke = Stroke(
                    width = diameter * 0.11f,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )
                val ringStrokeWidth = diameter * 0.08f
                val ringStroke = Stroke(width = ringStrokeWidth)
                val ringRadius = (diameter * 0.90f - ringStrokeWidth) / 2f
                onDrawBehind {
                    val full = mark.value
                    if (full > 0f) {
                        drawCircle(
                            color = palette.accent,
                            radius = diameter / 2f * full,
                            center = center,
                        )
                        scale(full, center) { drawPath(path = checkPath, color = palette.onAccent, style = checkStroke) }
                    }
                    if (full < 1f) {
                        drawCircle(
                            color = palette.primary,
                            radius = ringRadius,
                            center = center,
                            alpha = (1f - full).coerceIn(0f, 1f),
                            style = ringStroke,
                        )
                    }
                }
            },
    )
}

/** Square checkbox indicator (`18` raw dp, rounded corners) for boolean checkboxes in dialogs. */
@Composable
fun PanelCheckbox(
    checked: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    val mark = animateFloatAsState(if (checked) 1f else 0f, Motion.slide(), label = "mark")
    Box(
        modifier = modifier
            .size(18.tdp)
            .drawWithCache {
                val side = size.minDimension
                val radius = CornerRadius(side * 0.22f, side * 0.22f)
                val checkPath = Path().apply {
                    moveTo(size.width * 0.24f, size.height * 0.51f)
                    lineTo(size.width * 0.42f, size.height * 0.69f)
                    lineTo(size.width * 0.76f, size.height * 0.33f)
                }
                val checkStroke = Stroke(
                    width = side * 0.12f,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )
                val borderWidth = side * 0.09f
                val borderStroke = Stroke(width = borderWidth)
                val inset = borderWidth / 2f
                onDrawBehind {
                    val full = mark.value
                    if (full > 0f) scale(full) {
                        drawRoundRect(
                            color = palette.accent,
                            cornerRadius = radius,
                        )
                        drawPath(
                            path = checkPath,
                            color = palette.onAccent,
                            style = checkStroke,
                        )
                    }
                    if (full < 1f) {
                        drawRoundRect(
                            color = palette.primary,
                            topLeft = Offset(inset, inset),
                            size = Size(size.width - borderWidth, size.height - borderWidth),
                            cornerRadius = radius,
                            alpha = (1f - full).coerceIn(0f, 1f),
                            style = borderStroke,
                        )
                    }
                }
            },
    )
}

/** Standard dialog toggle row (`42` raw dp height, `20` raw dp H padding, `38 × 20` raw dp pill switch). */
@Composable
fun PanelToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    val answer = rememberAnswer(checked)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(42.tdp)
            .panelClick(role = Role.Switch, onClick = {
                val next = !answer.shown
                answer.give(next)
                onCheckedChange(next)
            })
            .padding(horizontal = 20.tdp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = panelLabel(label),
            color = palette.primary,
            fontSize = 13.tsp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(12.tdp))

        PanelSwitch(answer.shown)
    }
}

/** The knob slides and the colour follows it. */
@Composable
private fun PanelSwitch(on: Boolean) {
    val palette = LocalPanelPalette.current
    val lit = animateFloatAsState(if (on) 1f else 0f, Motion.slide(), label = "switch")
    Canvas(Modifier.size(width = 38.tdp, height = 20.tdp)) {
        val at = lit.value
        val part = at.coerceIn(0f, 1f)
        val round = CornerRadius(10.tdp.toPx())
        drawRoundRect(lerp(palette.fourth, palette.accent, part), cornerRadius = round)
        if (part < 1f) {
            val line = 1.dp.toPx()
            drawRoundRect(
                palette.tertiary, Offset(line / 2, line / 2), Size(size.width - line, size.height - line),
                CornerRadius(round.x - line / 2), alpha = 1f - part, style = Stroke(line),
            )
        }
        val knob = 8.tdp.toPx()
        val room = 2.tdp.toPx() + knob
        drawCircle(lerp(palette.secondary, palette.onAccent, part), knob, Offset(room + (size.width - 2 * room) * at.coerceIn(-0.05f, 1.05f), center.y))
    }
}

/** Standard dialog segmented pill row (`42` raw dp height, `20` raw dp H padding). */
@Composable
fun <T : Any> PanelSegmentedRow(
    label: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPanelPalette.current
    val answer = rememberAnswer(selected)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(42.tdp)
            .padding(horizontal = 20.tdp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = panelLabel(label),
            color = palette.primary,
            fontSize = 13.tsp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(12.tdp))

        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(10.tdp))
                .background(palette.fourth)
                .padding(2.tdp),
            horizontalArrangement = Arrangement.spacedBy(2.tdp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEach { (optionValue, optionLabel) ->
                val isSelected = optionValue == answer.shown
                val pillShape = RoundedCornerShape(8.tdp)

                val pillBg by animateColorAsState(
                    when {
                        isSelected -> palette.accent
                        else -> palette.accent.copy(alpha = 0f)
                    },
                    Motion.answer(), label = "segment",
                )
                val textColor by animateColorAsState(
                    when {
                        isSelected -> palette.onAccent
                        else -> palette.secondary
                    },
                    Motion.answer(), label = "segment text",
                )

                Box(
                    modifier = Modifier
                        .clip(pillShape)
                        .background(pillBg)
                        .semantics { this.selected = isSelected }
                        .panelClick(role = Role.RadioButton, onClick = { answer.give(optionValue); onSelect(optionValue) })
                        .padding(horizontal = 9.tdp, vertical = 4.tdp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = panelLabel(optionLabel),
                        color = textColor,
                        fontSize = 11.tsp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
