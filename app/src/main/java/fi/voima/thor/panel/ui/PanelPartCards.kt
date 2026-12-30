package fi.voima.thor.panel.ui

import fi.voima.thor.core.Thor
import fi.voima.thor.core.Feature
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.flow.first
import fi.voima.thor.R
import fi.voima.thor.core.str
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.round
import fi.voima.thor.panel.controls.TelemetryParsers
import fi.voima.thor.panel.controls.TelemetrySnapshot
import fi.voima.thor.panel.controls.VolumeStep
import fi.voima.thor.panel.edit.PanelEditor
import fi.voima.thor.panel.model.DisplayMode
import fi.voima.thor.panel.model.PanelDetail
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelPalette
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.ThorMetrics
import fi.voima.thor.ui.gigabytes
import fi.voima.thor.ui.mhz
import fi.voima.thor.ui.percent
import fi.voima.thor.ui.temperature
import fi.voima.thor.ui.watts
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The look every part shares: rounded, on the card colour, with the theme's border. */
@Composable
internal fun Modifier.panelCard(color: Color = LocalPanelCardColor.current): Modifier {
    val shape = RoundedCornerShape(20.tdp)
    return clip(shape).background(color).panelCardBorder(LocalPanelPalette.current, shape)
}

/** Opens the editor when a card that does nothing else is held. */
@Composable
internal fun Modifier.holdToEdit(onHold: () -> Unit): Modifier {
    val hold by rememberUpdatedState(onHold)
    return pointerInput(Unit) { detectTapGestures(onLongPress = { hold() }) }
}

/** The refresh-rate pill, the frame rate and its recent frame times. A small card keeps only the number. */
@Composable
internal fun FpsRefreshCard(
    readings: State<TelemetrySnapshot>,
    badge: String?,
    refreshRateHz: Int,
    cardColor: Color,
    showRate: Boolean,
    card: DpSize,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fps by remember(readings) { derivedStateOf { readings.value.fps } }
    val frameTimesMs by remember(readings) { derivedStateOf { readings.value.frameTimesMs } }
    val palette = LocalPanelPalette.current
    val is120 = refreshRateHz >= 90
    val canSwitch = remember { Thor.has(Feature.REFRESH_RATE) }
    val pillFill = if (is120) palette.fps120Fill else palette.fps60Fill
    val style = LocalPanelStyle.current
    val voima = style == PanelStyle.VOIMA
    val hz = if (is120) 120 else 60
    val pillLabel = style.pick(str(R.string.x_hz_mode, hz), "$hz Hz")
    val roomy = card.height >= 130.tdp && card.width >= 120.tdp
    val showFrameTime = roomy && frameTimesMs.size >= 2
    val clampedFps = fps.coerceIn(0, refreshRateHz.coerceAtLeast(60))

    val fpsCardShape = RoundedCornerShape(20.tdp)
    Column(
        modifier = modifier
            .clip(fpsCardShape)
            .background(cardColor)
            .panelCardBorder(palette, fpsCardShape)
            .then(if (canSwitch) Modifier.panelClick(onLongClick = onLongClick) { if (showRate) onClick() } else Modifier),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (roomy && showRate) {
            // Top 30%: Refresh-rate pill badge
            Box(
                modifier = Modifier
                    .weight(0.30f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .verticalFill(pillFill, RoundedCornerShape(25.tdp))
                        .padding(horizontal = 15.tdp, vertical = 3.tdp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = pillLabel,
                        color = palette.fpsPillText,
                        fontSize = 16.tsp,
                        fontWeight = if (voima) FontWeight.Bold else if (palette.isStock) FontWeight.Normal else FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }

        // Middle 40%: Canvas-drawn live FPS counter
        val primaryArgb = palette.primary.toArgb()
        val unitArgb = (if (voima) palette.secondary else palette.primary).toArgb()
        val context = LocalContext.current
        val font = LocalPanelFont.current
        // Roboto keeps AYN's bold number over a regular unit; the bundled fonts go a step heavier.
        val roboto = font == PanelFont.ROBOTO
        val numberTypeface = remember(font) { font.typeface(context, if (roboto) 700 else 800) }
        val unitTypeface = remember(font) { font.typeface(context, if (roboto) 400 else 700) }
        val gapPx = with(LocalDensity.current) { 10.tdp.toPx() }
        val marginPx = with(LocalDensity.current) { 10.tdp.toPx() }

        val numberPaint = remember(primaryArgb, numberTypeface) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = primaryArgb
                typeface = numberTypeface
            }
        }
        val unitPaint = remember(unitArgb, unitTypeface) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = unitArgb
                typeface = unitTypeface
            }
        }
        val fontMetrics = remember { Paint.FontMetrics() }
        val numberText = clampedFps.toString()
        Canvas(
            modifier = Modifier
                // Voima uses the extra space for the counter until frame times arrive.
                .weight(if (voima && !showFrameTime || !roomy) 0.55f else 0.40f)
                .fillMaxWidth(),
        ) {
            val unitText = "FPS"
            numberPaint.textSize = size.height * 0.75f
            unitPaint.textSize = size.height * 0.20f

            val rawWidth = numberPaint.measureText(numberText) + gapPx +
                maxOf(unitPaint.measureText(unitText), badge?.let { unitPaint.measureText(it) } ?: 0f)
            val availableWidth = (size.width - marginPx).coerceAtLeast(1f)
            val scale = (availableWidth / rawWidth).coerceAtMost(1f)
            if (scale < 1.0f) {
                numberPaint.textSize *= scale
                unitPaint.textSize *= scale
            }

            val numW = numberPaint.measureText(numberText)
            val unitW = maxOf(unitPaint.measureText(unitText), badge?.let { unitPaint.measureText(it) } ?: 0f)
            val scaledGap = gapPx * scale
            val totalW = numW + scaledGap + unitW
            val startX = (size.width - totalW) / 2f
            numberPaint.getFontMetrics(fontMetrics)
            val baseline = size.height / 2f - (fontMetrics.ascent + fontMetrics.descent) / 2f

            drawContext.canvas.nativeCanvas.drawText(numberText, startX, baseline, numberPaint)
            drawContext.canvas.nativeCanvas.drawText(unitText, startX + numW + scaledGap, baseline, unitPaint)
            // Stacked over the unit, inside the number's height, so the card keeps its layout.
            if (badge != null) {
                drawContext.canvas.nativeCanvas.drawText(badge, startX + numW + scaledGap, baseline - unitPaint.textSize * 1.15f, unitPaint)
            }
        }

        if (roomy) {
            // Keep the caption until there are enough samples to draw a line.
            Box(
                modifier = Modifier
                    .weight(if (voima && !showFrameTime) 0.15f else 0.30f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                if (showFrameTime) {
                    FrameTime(frameTimesMs, hz)
                } else if (!voima) Text(
                    text = str(R.string.current_fps),
                    color = palette.smallLabel,
                    fontSize = 16.tsp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun FrameTime(samples: List<Float>, hz: Int) {
    val palette = LocalPanelPalette.current
    val peak = samples.max()
    val ink = lerp(palette.accent, palette.primary, 0.35f)
    // The graph always shows, so steady pacing is a flat line rather than a different card.
    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.tdp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Canvas(Modifier.fillMaxWidth().fillMaxHeight(0.46f)) {
            val target = 1000f / hz
            // From zero to well above the slowest frame or the target, so a flat line sits clear of the top edge.
            val ceiling = maxOf(peak, target) * 1.3f
            fun y(ms: Float) = size.height * (1f - ms / ceiling)
            val step = size.width / samples.lastIndex.coerceAtLeast(1)
            val line = Path().apply {
                moveTo(0f, y(samples.first()))
                if (samples.size == 1) lineTo(size.width, y(samples.first()))
                for (i in 1..samples.lastIndex) lineTo(i * step, y(samples[i]))
            }
            drawPath(line, ink, style = Stroke(2.dp.toPx()))
            line.lineTo(size.width, size.height)
            line.lineTo(0f, size.height)
            line.close()
            drawPath(line, palette.accent.copy(alpha = 0.22f))
            drawLine(
                palette.primary.copy(alpha = 0.55f), Offset(0f, y(target)), Offset(size.width, y(target)),
                1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())),
            )
            drawCircle(ink, 2.5.dp.toPx(), Offset(size.width, y(samples.last())))
        }
        Text(
            str(R.string.x_ms, samples.last().roundToInt()),
            color = palette.secondary, fontSize = 13.tsp, fontWeight = FontWeight.Normal, maxLines = 1,
        )
    }
}

/** Below this a reading has no room for its caption. Three rows of the grid are 82. */
private const val LOW_CARD = 70
/** What the numbered pages take of an open tile box. */
internal const val PAGE_BAR = 42

/** How the tile box divides its card, in px: the tiles above, the page dots below. */
internal class TileBoard(val card: Size, val columns: Int, val rows: Int, tdp: Float, editing: Boolean) {
    private val padX = 10f * tdp
    val height = if (editing) card.height - PAGE_BAR * tdp else card.height * 0.92f
    val cell = Size((card.width - 2 * padX) / columns, height / rows)

    fun offset(index: Int) = Offset(padX + index % columns * cell.width, index / columns * cell.height)

    /** The place in the page nearest to a tile centred at [at]. */
    fun indexAt(at: Offset): Int {
        val column = ((at.x - padX) / cell.width).toInt().coerceIn(0, columns - 1)
        val row = (at.y / cell.height).toInt().coerceIn(0, rows - 1)
        return row * columns + column
    }

    /** As [indexAt], staying with [last] a little past its edge, so neighbours don't swap to and fro under a finger on the line. */
    fun indexAt(at: Offset, last: Int): Int {
        if (last < 0) return indexAt(at)
        val middle = offset(last) + Offset(cell.width / 2, cell.height / 2)
        val stays = abs(at.x - middle.x) < STAY * cell.width && abs(at.y - middle.y) < STAY * cell.height
        return if (stays) last else indexAt(at)
    }

    private companion object {
        const val STAY = 0.65f
    }
}

/** The page numbers and "+" at the foot of the open tile box at [box], as places to tap and to drop a held tile on. */
internal class TilePageSpots(private val box: Rect, pages: Int, private val tdp: Float) {
    val count = if (pages < PanelEditor.MAX_TILE_PAGES) pages + 1 else pages
    private val width = minOf(56 * tdp, (box.width - 16 * tdp) / count)
    private val left = box.center.x - width * count / 2
    private val zone = Rect(left, box.bottom - (PAGE_BAR + 4) * tdp, left + width * count, box.bottom + 8 * tdp)

    fun spot(i: Int): Rect {
        val x = left + i * width
        return Rect(x + 3 * tdp, box.bottom - (PAGE_BAR - 1) * tdp, x + width - 3 * tdp, box.bottom - 8 * tdp)
    }

    /** The spot at [at], with the room around the numbers counted in; null when it is somewhere else. */
    fun at(at: Offset): Int? = if (zone.contains(at)) ((at.x - left) / width).toInt().coerceIn(0, count - 1) else null
}

/** One quick toggle in a cell of [cell] px. */
@Composable
internal fun QuickTile(
    item: QuickToggleTileUi,
    cell: Size,
    showLabel: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
) {
    val density = LocalDensity.current.density
    val unit = ThorMetrics.THOR_DP_TO_CANONICAL
    val scale = PanelLayout.tileScale(
        cellW = cell.width / density,
        cellH = cell.height / density,
        tileW = 50.5f * unit,
        tileH = PanelLayout.baseTileHeight(8f * unit, 50.5f * unit, showLabel, qsTitleHeight = 29f * unit),
    )
    PanelTileButton(
        icon = item.icon,
        label = item.label,
        selected = item.active,
        variant = PanelTileVariant.QUICK_SETTING,
        enabled = item.enabled,
        showLabel = showLabel,
        tileScale = scale,
        textScale = PanelLayout.textScale(scale),
        labelMaxWidth = (cell.width / density * 0.94f).dp,
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier,
    )
}

/** The quick toggles, a page at a time. */
@Composable
internal fun QuickTogglesCard(
    pages: List<List<QuickToggleTileUi>>,
    layout: PanelLayout,
    pagerState: PagerState,
    size: DpSize,
    onTileClick: (PanelTile) -> Unit,
    onTileLongClick: (PanelTile) -> Unit,
    pointAt: Set<String> = emptySet(),
) {
    val palette = LocalPanelPalette.current
    val density = LocalDensity.current
    val board = remember(size, layout.shownColumns, layout.shownRows, density) {
        with(density) { TileBoard(Size(size.width.toPx(), size.height.toPx()), layout.shownColumns, layout.shownRows, 1.tdp.toPx(), false) }
    }
    Column(Modifier.fillMaxSize().panelCard()) {
        HorizontalPager(state = pagerState, modifier = Modifier.weight(0.92f).fillMaxWidth()) { page ->
            Box(Modifier.fillMaxSize()) {
                pages.getOrNull(page)?.forEachIndexed { i, item ->
                    key(item.tile) {
                        Box(
                            Modifier.boardCell(board) { board.offset(i) },
                            contentAlignment = Alignment.Center,
                        ) {
                            QuickTile(
                                item, board.cell, layout.namesShown, onClick = { onTileClick(item.tile) },
                                modifier = Modifier.setupPointer(item.tile.key in pointAt),
                                onLongClick = if (item.tile.supportsLongPress) ({ onTileLongClick(item.tile) }) else null,
                            )
                        }
                    }
                }
            }
        }
        Box(Modifier.weight(0.08f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (pages.size > 1) PageDots(pages.size, pagerState.currentPage, size, palette)
        }
    }
}

/** The pages of a [card] as dots at its foot. When they don't all fit, six at most move along with the page. */
@Composable
internal fun PageDots(count: Int, current: Int, card: DpSize, palette: PanelPalette) {
    val fit = pageDotsThatFit(card.width / 1.tdp, card.height / 1.tdp)
    val shown = if (count <= fit) count else minOf(fit, 6)
    val first = (current - shown / 2).coerceIn(0, count - shown)
    Row(horizontalArrangement = Arrangement.spacedBy(8.tdp), verticalAlignment = Alignment.CenterVertically) {
        repeat(shown) { i ->
            Box(Modifier.size(6.tdp).clip(CircleShape).background(if (first + i == current) palette.accent else palette.secondary))
        }
    }
}

/** How many dots of 6, 8 apart, stay clear of the card's round corners of 20. The lower the card, the closer they are to its foot. */
private fun pageDotsThatFit(width: Float, height: Float): Int {
    val up = (20 - height * 0.04f).coerceIn(0f, 17f)
    val side = 17 - sqrt(17 * 17 - up * up)
    return ((width - 2 * side + 8) / 14).toInt().coerceAtLeast(1)
}

/** A cell of [board] at [offset], which is read while placing: moving it draws nothing again. */
internal fun Modifier.boardCell(board: TileBoard, offset: () -> Offset): Modifier = layout { measurable, _ ->
    val p = measurable.measure(Constraints.fixed(board.cell.width.roundToInt(), board.cell.height.roundToInt()))
    layout(p.width, p.height) { p.placeWithLayer(offset().round()) }
}

/** [readings] without the frame rate, which has a card of its own and changes more often. */
@Composable
private fun hardwareReadings(readings: State<TelemetrySnapshot>): State<TelemetrySnapshot> =
    remember(readings) { derivedStateOf { readings.value.copy(fps = 0, frameTimesMs = emptyList()) } }

/** The CPU temperature; a tap switches the unit. */
@Composable
internal fun TemperatureCard(
    readings: State<TelemetrySnapshot>,
    fahrenheit: Boolean,
    size: DpSize,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val telemetry by hardwareReadings(readings)
    val palette = LocalPanelPalette.current
    TelemetryStatCard(
        icon = PanelIcons.temp,
        iconTint = palette.tempIconTint(telemetry.cpuTempC),
        iconFraction = 0.20f,
        title = LocalPanelStyle.current.pick(str(R.string.temp), str(R.string.temp_2)),
        valueText = temperature(telemetry.cpuTempC, fahrenheit),
        size = size,
        onClick = onClick,
        onLongClick = onLongClick,
    )
}

/** The fan's speed: a reading, not a button, so no tap or press feedback. */
@Composable
internal fun FanCard(readings: State<TelemetrySnapshot>, size: DpSize, onLongClick: () -> Unit) {
    val telemetry by hardwareReadings(readings)
    // Once as the panel opens: as many turns as the fan is fast, slowing down to a stop.
    val turn = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        val speed = snapshotFlow { telemetry.fanPercent }.first { it > 0 }
        turn.animateTo(360f * (1 + speed / 25), tween(1100, easing = LinearOutSlowInEasing))
    }
    TelemetryStatCard(
        icon = PanelIcons.fan,
        iconTint = LocalPanelPalette.current.fanIconTint,
        iconFraction = 0.19f,
        title = LocalPanelStyle.current.pick(str(R.string.fan_2), str(R.string.fan)),
        valueText = percent(telemetry.fanPercent.coerceIn(0, 100)),
        size = size,
        onClick = null,
        onLongClick = onLongClick,
        iconTurn = { turn.value },
    )
}

private class Gauge(val title: String, val value: Float, val fraction: Float, val unit: String, val color: Color, val signed: Boolean = false)

/** CPU, GPU, power and RAM as rings: beside each other, or two by two in a squarer card. */
@Composable
internal fun GaugesCard(readings: State<TelemetrySnapshot>, layout: PanelLayout, size: DpSize, onLongClick: () -> Unit) {
    val telemetry by hardwareReadings(readings)
    val palette = LocalPanelPalette.current
    val style = LocalPanelStyle.current
    fun share(value: Float, of: Float) = if (of > 0f) (value / of).coerceIn(0f, 1f) else 0f
    val watts = telemetry.powerWatts
    val gauges = buildList {
        val rings = palette.ringGaugeColors
        if (layout.shows(PanelDetail.CPU)) {
            val part = share(telemetry.cpuCurFreqMhz, telemetry.cpuMaxFreqMhz)
            add(Gauge("CPU", telemetry.cpuCurFreqMhz.roundToInt().toFloat(), part, "MHz", rings.cpuBase))
        }
        if (layout.shows(PanelDetail.GPU)) {
            val part = share(telemetry.gpuCurFreqMhz, telemetry.gpuMaxFreqMhz)
            add(Gauge("GPU", telemetry.gpuCurFreqMhz.roundToInt().toFloat(), part, "MHz", rings.gpuBase))
        }
        if (layout.shows(PanelDetail.POWER)) {
            val part = if (watts >= 0f) (watts / TelemetryParsers.POWER_MAX_WATTS).coerceIn(0f, 1f)
            else (watts / abs(TelemetryParsers.POWER_MIN_WATTS)).coerceIn(-1f, 0f)
            val title = if (watts < 0f) str(R.string.charging_2) else style.pick(str(R.string.pwr), str(R.string.power))
            add(Gauge(title, abs(watts), part, "W", rings.pwrBase, signed = true))
        }
        if (layout.shows(PanelDetail.RAM)) {
            add(Gauge("RAM", telemetry.ramUsedGb, share(telemetry.ramUsedGb, telemetry.ramTotalGb), "GB", rings.ramBase))
        }
    }
    val columns = when {
        gauges.size < 3 -> if (size.height > size.width) 1 else gauges.size
        size.width / size.height > 1.9f -> gauges.size
        else -> 2
    }.coerceAtLeast(1)
    Column(
        Modifier
            .fillMaxSize()
            .panelCard()
            .holdToEdit(onLongClick)
            .padding(if (size.height < LOW_CARD.tdp) 6.tdp else 12.tdp),
    ) {
        gauges.chunked(columns).forEach { row ->
            Row(
                Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                row.forEach {
                    PanelRingGauge(
                        title = it.title, value = it.value, fraction = it.fraction, unit = it.unit, ringColor = it.color,
                        // Rings as wide as their column would touch.
                        bidirectional = it.signed, modifier = Modifier.weight(1f).fillMaxHeight()
                            .padding(horizontal = 3.tdp, vertical = if (gauges.size > columns) 3.tdp else 0.tdp),
                    )
                }
            }
        }
    }
}

@Composable
private fun TelemetryStatCard(
    icon: PanelIcon,
    iconTint: Color,
    iconFraction: Float,
    title: String,
    valueText: String,
    size: DpSize,
    onClick: (() -> Unit)?,
    onLongClick: () -> Unit,
    iconTurn: () -> Float = { 0f },
) {
    val palette = LocalPanelPalette.current
    val press = if (onClick != null) {
        Modifier.panelClick(onLongClick = onLongClick, onClick = onClick)
    } else {
        Modifier.holdToEdit(onLongClick)
    }

    Box(
        Modifier
            .fillMaxSize()
            .panelCard()
            .then(press),
    ) {
        // Too low for a title: the icon and the value beside each other.
        if (size.height < LOW_CARD.tdp) {
            Row(
                Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(6.tdp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PanelIconImage(icon, title, Modifier.size(18.tdp).graphicsLayer { rotationZ = iconTurn() }, tint = iconTint)
                Text(valueText, color = palette.primary, fontSize = 20.tsp, fontWeight = FontWeight.Medium, maxLines = 1)
            }
            return@Box
        }
        val maxWidth = size.width
        val maxHeight = size.height
        val density = LocalDensity.current
        val minDim = min(maxWidth, maxHeight)
        val minDimPx = with(density) { minDim.toPx() }
        val iconSize = minDim * iconFraction
        val titleSp = with(density) { (minDimPx * 0.12f).toSp() }
        val valueSp = with(density) { (minDimPx * 0.25f).toSp() }
        val horizontalInset = maxWidth * 0.20f
        val verticalInset = maxHeight * 0.20f

        PanelIconImage(
            icon = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset(x = horizontalInset, y = verticalInset)
                .size(iconSize)
                .graphicsLayer { rotationZ = iconTurn() },
        )

        Text(
            text = title,
            color = palette.smallLabel,
            fontSize = titleSp,
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = verticalInset, end = horizontalInset),
        )

        Text(
            text = valueText,
            color = palette.primary,
            fontSize = valueSp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = horizontalInset, bottom = verticalInset),
        )
    }
}

/** The gap between two readings on one line, in raw dp at full text size. */
private const val READING_GAP = 9

/** Every reading as text, one line high. A narrower card has smaller text, so that the readings stay apart. */
@Composable
internal fun OneLineTelemetryCard(
    readings: State<TelemetrySnapshot>,
    tempFahrenheit: Boolean,
    size: DpSize,
    onLongClick: () -> Unit,
) {
    val telemetry by hardwareReadings(readings)
    val palette = LocalPanelPalette.current
    val style = LocalPanelStyle.current
    val base = LocalTextStyle.current
    fun text(tsp: Int, weight: FontWeight, scale: Float) = base.merge(
        fontSize = tsp.tsp * scale,
        fontWeight = weight,
        letterSpacing = if (base.letterSpacing.isSpecified) base.letterSpacing * scale else TextUnit.Unspecified,
    )
    val measurer = rememberTextMeasurer()
    val room = with(LocalDensity.current) { (size.width - 16.tdp).toPx() }
    val gaps = with(LocalDensity.current) { (4.tdp * 6 + READING_GAP.tdp * 7).toPx() }
    val names = style.pick(str(R.string.temp), str(R.string.temp_2)) + style.pick(str(R.string.fan_2), str(R.string.fan)) + "CPUGPURAM"
    val powerNames = listOf(style.pick(str(R.string.pwr), str(R.string.power)), str(R.string.charging_2))
    // From the longest readings there can be, so the text keeps its size while they change.
    val scale = remember(measurer, base, room, gaps, names, powerNames) {
        fun width(text: String, look: TextStyle) = measurer.measure(text, look, softWrap = false, maxLines = 1).size.width
        val name = text(10, FontWeight.Normal, 1f)
        val value = text(13, FontWeight.Medium, 1f)
        val longest = width(names, name) + powerNames.maxOf { width(it, name) } +
            width(temperature(100f, false) + percent(100) + mhz(3000) + mhz(3000) + watts(20.0) + gigabytes(10.0), value)
        (room / (longest + gaps)).coerceAtMost(1f)
    }
    val nameStyle = text(10, FontWeight.Normal, scale)
    val valueStyle = text(13, FontWeight.Medium, scale)
    val items = listOf(
        style.pick(str(R.string.temp), str(R.string.temp_2)) to temperature(telemetry.cpuTempC, tempFahrenheit),
        style.pick(str(R.string.fan_2), str(R.string.fan)) to percent(telemetry.fanPercent.coerceIn(0, 100)),
        "CPU" to mhz(telemetry.cpuCurFreqMhz.roundToInt()),
        "GPU" to mhz(telemetry.gpuCurFreqMhz.roundToInt()),
        if (telemetry.powerWatts < 0f) str(R.string.charging_2) to watts(-telemetry.powerWatts.toDouble()) else style.pick(str(R.string.pwr), str(R.string.power)) to watts(telemetry.powerWatts.toDouble()),
        "RAM" to gigabytes(telemetry.ramUsedGb.toDouble()),
    )

    Row(
        modifier = Modifier.fillMaxSize().panelCard().holdToEdit(onLongClick).padding(horizontal = 8.tdp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEach { (label, value) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = label,
                    color = palette.secondary,
                    style = nameStyle,
                    maxLines = 1,
                )
                Spacer(modifier = Modifier.width(4.tdp * scale))
                Text(
                    text = value,
                    color = palette.primary,
                    style = valueStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** What a [PanelTileButton] takes: the gap above, the circle and two lines of name, in raw dp. */
private const val TILE_HEIGHT = 87.5f

/** Both screens, one of them, or swapped. */
@Composable
internal fun ScreenModesCard(state: ThorPanelUiState, callbacks: ThorPanelCallbacks, size: DpSize) {
    val count = if (state.showSwapScreensButton) 4 else 3
    val narrow = size.width / count < 90.tdp
    // On a low card the buttons give up the room around them first, then get smaller: the names have to stay whole.
    val spare = ((size.height - TILE_HEIGHT.tdp) / 2).coerceIn(0.dp, 6.tdp)
    val scale = (size.height / TILE_HEIGHT.tdp).coerceAtMost(1f)
    val spacing = Modifier.padding(horizontal = if (narrow) 2.tdp else 15.tdp, vertical = spare)
    val maxLabelWidth = if (narrow) size.width / count - 6.tdp else (size.width / count - 30.tdp).coerceAtLeast(72.dp)
    Row(
        Modifier.fillMaxSize().panelCard(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PanelTileButton(
            icon = PanelIcons.displayDual,
            label = if (narrow) str(R.string.both) else LocalPanelStyle.current.pick(str(R.string.dual_screen), str(R.string.both)),
            selected = state.displayMode == DisplayMode.DUAL,
            variant = PanelTileVariant.MODE,
            tileScale = scale,
            labelMaxWidth = maxLabelWidth,
            onClick = { callbacks.onSelectDisplayMode(DisplayMode.DUAL) },
            modifier = spacing,
        )
        PanelTileButton(
            icon = PanelIcons.displayTopOnly,
            label = if (narrow) str(R.string.top) else LocalPanelStyle.current.label(str(R.string.top_only)),
            selected = state.displayMode == DisplayMode.TOP_ONLY,
            variant = PanelTileVariant.MODE,
            tileScale = scale,
            labelMaxWidth = maxLabelWidth,
            onClick = { callbacks.onSelectDisplayMode(DisplayMode.TOP_ONLY) },
            modifier = spacing,
        )
        PanelTileButton(
            icon = PanelIcons.displayBottomOnly,
            label = if (narrow) str(R.string.bottom) else LocalPanelStyle.current.label(str(R.string.bottom_only)),
            selected = state.displayMode == DisplayMode.BOTTOM_ONLY,
            variant = PanelTileVariant.MODE,
            tileScale = scale,
            labelMaxWidth = maxLabelWidth,
            onClick = { callbacks.onSelectDisplayMode(DisplayMode.BOTTOM_ONLY) },
            modifier = spacing,
        )
        if (state.showSwapScreensButton) {
            PanelTileButton(
                icon = PanelIcons.swapScreens,
                label = if (narrow) str(R.string.swap) else LocalPanelStyle.current.pick(str(R.string.swap_screens), str(R.string.swap)),
                selected = false,
                variant = PanelTileVariant.MODE,
            tileScale = scale,
                labelMaxWidth = maxLabelWidth,
                onClick = callbacks.onSwapScreensClick,
                onLongClick = callbacks.onSwapScreensLongClick,
                modifier = spacing,
            )
        }
    }
}

private class SliderRow(
    val label: String,
    val icon: PanelIcon,
    val value: Int,
    val dimmed: Boolean = false,
    val min: Int = 0,
    val iconLabel: String? = null,
    val onIcon: (() -> Unit)? = null,
    val change: (Int, Boolean) -> Unit,
)

private data class BrightnessSliders(
    val dual: Int,
    val top: Int,
    val bottom: Int,
    val dualActive: Boolean,
    val sticks: Int,
)

private data class VolumeSliders(
    val dual: Int,
    val top: Int,
    val bottom: Int,
    val dualActive: Boolean,
)

@Composable
internal fun BrightnessCard(
    state: ThorPanelUiState,
    sliders: State<PanelSliderState>,
    callbacks: ThorPanelCallbacks,
    size: DpSize,
) {
    val showSticks = state.showStickLightsSlider
    val brightness by remember(sliders, showSticks) {
        derivedStateOf {
            val s = sliders.value
            BrightnessSliders(
                dual = s.dualBrightness,
                top = s.topBrightness,
                bottom = s.bottomBrightness,
                dualActive = s.isDualBrightnessActive,
                sticks = if (showSticks) s.lightsBrightness ?: s.stockLightsBrightness else 0,
            )
        }
    }
    val style = LocalPanelStyle.current
    val lights = state.lightsState
    val rows = buildList {
        if (state.layout.shows(PanelDetail.BRIGHTNESS_DUAL)) add(
            SliderRow(
                style.pick(str(R.string.dual_screen), str(R.string.both)), PanelIcons.forBrightness(brightness.dual), brightness.dual,
                dimmed = !brightness.dualActive, change = callbacks.onDualBrightnessChange,
            ),
        )
        if (state.layout.shows(PanelDetail.BRIGHTNESS_TOP)) add(
            SliderRow(
                style.pick(str(R.string.top_screen_2), str(R.string.top)), PanelIcons.forBrightness(brightness.top), brightness.top,
                change = callbacks.onTopBrightnessChange,
            ),
        )
        if (state.layout.shows(PanelDetail.BRIGHTNESS_BOTTOM)) add(
            SliderRow(
                style.pick(str(R.string.bottom_screen_2), str(R.string.bottom)), PanelIcons.forBrightness(brightness.bottom), brightness.bottom,
                change = callbacks.onBottomBrightnessChange,
            ),
        )
        if (showSticks) {
            add(
                SliderRow(
                    style.pick(str(R.string.stick_lights), str(R.string.sticks)), PanelIcons.stickLights, brightness.sticks,
                    dimmed = lights?.let { !it.sticksOn } ?: !state.stockLightsOn,
                ) { percent, temporary -> callbacks.onStickLightsSliderChange(percent, temporary) },
            )
        }
    }
    SlidersCard(rows, size)
}

private fun muteLabel(silent: Boolean) = str(if (silent) R.string.unmute else R.string.mute)

@Composable
internal fun VolumeCard(
    state: ThorPanelUiState,
    sliders: State<PanelSliderState>,
    callbacks: ThorPanelCallbacks,
    size: DpSize,
) {
    val volume by remember(sliders) {
        derivedStateOf {
            val s = sliders.value
            VolumeSliders(
                dual = s.dualVolume,
                top = s.topVolume,
                bottom = s.bottomVolume,
                dualActive = s.isDualVolumeActive,
            )
        }
    }
    val style = LocalPanelStyle.current
    val rows = buildList {
        if (state.layout.shows(PanelDetail.VOLUME_DUAL)) add(
            SliderRow(
                style.pick(str(R.string.dual_screen), str(R.string.both)), PanelIcons.forVolume(volume.dual), volume.dual,
                iconLabel = muteLabel(volume.top == 0 && volume.bottom == 0), onIcon = { callbacks.onVolumeIconClick(VolumeStep.BOTH) },
                dimmed = !volume.dualActive, change = callbacks.onDualVolumeChange,
            ),
        )
        if (state.layout.shows(PanelDetail.VOLUME_TOP)) add(
            SliderRow(
                style.pick(str(R.string.top_screen_2), str(R.string.top)), PanelIcons.forVolume(volume.top), volume.top,
                iconLabel = muteLabel(volume.top == 0), onIcon = { callbacks.onVolumeIconClick(VolumeStep.TOP) },
                change = callbacks.onTopVolumeChange,
            ),
        )
        if (state.layout.shows(PanelDetail.VOLUME_BOTTOM)) add(
            SliderRow(
                style.pick(str(R.string.bottom_screen_2), str(R.string.bottom)), PanelIcons.forVolume(volume.bottom), volume.bottom,
                iconLabel = muteLabel(volume.bottom == 0), onIcon = { callbacks.onVolumeIconClick(VolumeStep.BOTTOM) },
                change = callbacks.onBottomVolumeChange,
            ),
        )
    }
    SlidersCard(rows, size)
}

/** Sliders under each other, as many as fit. A narrow card stands its first one upright. */
@Composable
private fun SlidersCard(rows: List<SliderRow>, size: DpSize) {
    if (size.width < 130.tdp) {
        val row = rows.firstOrNull()
        Box(Modifier.fillMaxSize().panelCard().padding(horizontal = 14.tdp, vertical = 10.tdp)) {
            if (row != null) PanelSlider(
                value = row.value, onValueChange = row.change, label = row.label, icon = row.icon, isFillDimmed = row.dimmed,
                minValue = row.min, iconLabel = row.iconLabel, onIconClick = row.onIcon, upright = true, modifier = Modifier.fillMaxSize(),
            )
        }
        return
    }
    val pad = if (size.height < 90.tdp) 4.tdp else 10.tdp
    val room = size.height - pad * 2
    val shown = rows.take((room / 32.tdp).toInt().coerceAtLeast(1))
    val height = minOf(room / shown.size.coerceAtLeast(1), 52.tdp)
    Column(
        Modifier.fillMaxSize().panelCard().padding(horizontal = 10.tdp, vertical = pad),
        verticalArrangement = Arrangement.SpaceEvenly,
    ) {
        shown.forEach {
            PanelSlider(
                value = it.value, onValueChange = it.change, label = it.label, icon = it.icon, isFillDimmed = it.dimmed,
                minValue = it.min, iconLabel = it.iconLabel, onIconClick = it.onIcon, modifier = Modifier.fillMaxWidth().height(height),
            )
        }
    }
}

