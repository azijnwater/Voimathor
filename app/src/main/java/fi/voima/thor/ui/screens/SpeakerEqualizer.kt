package fi.voima.thor.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import fi.voima.thor.R
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.core.str
import fi.voima.thor.sound.EQUALIZER_DB
import fi.voima.thor.sound.EQUALIZER_HZ
import fi.voima.thor.sound.EqualizerPreset
import fi.voima.thor.sound.EqualizerState
import fi.voima.thor.sound.FLAT
import fi.voima.thor.sound.VoimaEqualizer
import fi.voima.thor.ui.Motion
import fi.voima.thor.ui.components.Chip
import fi.voima.thor.ui.components.FocusFlowRow
import fi.voima.thor.ui.components.FocusStrip
import fi.voima.thor.ui.components.RowIcon
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.dropsIn
import fi.voima.thor.ui.components.focusClick
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/** The equalizer on the cable under Better speakers. */
@Composable
internal fun SpeakerEqualizer(settings: VoimaSettings) {
    val ctx = LocalContext.current
    val app by settings.state.collectAsState()
    val state by VoimaEqualizer.state.collectAsState()
    var hindrance by remember { mutableStateOf<EqualizerState?>(null) }
    val life = LocalLifecycleOwner.current
    // Each time the player comes back: the other sound app can be gone.
    LaunchedEffect(life) { life.repeatOnLifecycle(Lifecycle.State.RESUMED) { hindrance = withContext(Dispatchers.IO) { VoimaEqualizer.hindrance(ctx) } } }
    EqualizerTag(
        app.equalizer, app.equalizerCustom ?: FLAT, if (state == EqualizerState.OFF) hindrance ?: state else state,
        onPick = { pick ->
            settings.update {
                // The first curve of one's own starts from the preset that plays. From Off it starts from AYN's.
                val custom = it.equalizerCustom ?: if (pick == EqualizerPreset.CUSTOM) it.equalizer?.curve else null
                it.copy(equalizer = pick, equalizerCustom = custom)
            }
        },
        onCustom = { curve -> settings.update { it.copy(equalizerCustom = curve) } },
        onRetry = { VoimaEqualizer.retry(ctx) },
    )
}

/** Off and the presets in one line, and under it the sliders while Custom is picked. Words instead when it can't work. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EqualizerTag(
    picked: EqualizerPreset?,
    custom: List<Int>,
    state: EqualizerState,
    onPick: (EqualizerPreset?) -> Unit,
    onCustom: (List<Int>) -> Unit,
    onRetry: () -> Unit,
) {
    val words = when (state) {
        EqualizerState.OTHER_APP -> str(R.string.off_because_of_another_sound_app)
        EqualizerState.MISSING -> str(if (fi.voima.thor.core.Thor.isDuo()) R.string.not_on_this_device else R.string.not_on_this_thor)
        EqualizerState.FAILED -> str(R.string.not_working_try_again)
        else -> null
    }
    Column((if (state == EqualizerState.FAILED) Modifier.focusClick(TagShape, onClick = onRetry) else Modifier).background(tagTray(), TagShape)) {
        FocusFlowRow(Modifier.padding(end = 4.dp)) {
            Row(Modifier.heightIn(min = TAG_HEIGHT), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(PLAY_WIDTH, TAG_HEIGHT), contentAlignment = Alignment.Center) { RowIcon(Icons.Rounded.Equalizer, size = 20.dp) }
                Txt(str(R.string.equalizer), Modifier.padding(end = 8.dp), style = VoimaType.Caption, maxLines = 1)
            }
            if (words != null) {
                Txt(words, Modifier.align(Alignment.CenterVertically).padding(start = 4.dp, end = 8.dp), style = VoimaType.Muted)
            } else {
                (listOf(null) + EqualizerPreset.entries).forEach { one ->
                    Box(Modifier.align(Alignment.CenterVertically).padding(vertical = 3.dp)) { Chip(one?.label ?: str(R.string.off), one == picked, minHeight = 30.dp) { onPick(one) } }
                }
            }
        }
        if (words == null && picked == EqualizerPreset.CUSTOM) Sliders(custom, onCustom, Modifier.align(Alignment.CenterHorizontally))
    }
}

/**
 * Ten sliders. With the controller each is a stop, and up and down leave as anywhere. A takes hold of one: then up and down move it, left and
 * right go on to the next with the hold kept, and A or B lets go.
 */
@Composable
private fun Sliders(curve: List<Int>, onChange: (List<Int>) -> Unit, modifier: Modifier) {
    var held by remember { mutableStateOf(false) }
    var focused by remember { mutableIntStateOf(-1) }
    var inside by remember { mutableStateOf(false) }
    var touched by remember { mutableIntStateOf(-1) }
    val now by rememberUpdatedState(curve)
    val change by rememberUpdatedState(onChange)
    fun set(band: Int, db: Int) {
        val next = db.coerceIn(-EQUALIZER_DB, EQUALIZER_DB)
        if (next != now[band]) change(now.toMutableList().also { it[band] = next })
    }
    BackHandler(enabled = held) { held = false }
    // Not at once: on the way from one slider to the next, none has the focus for a moment.
    LaunchedEffect(inside) { if (!inside) { held = false; focused = -1 } }
    FocusStrip(modifier) {
        Row(
            Modifier.dropsIn().widthIn(max = 480.dp).fillMaxWidth().padding(start = 6.dp, end = 6.dp, bottom = 6.dp)
                .onFocusChanged { inside = it.hasFocus },
        ) {
        EQUALIZER_HZ.forEachIndexed { band, hz ->
            val active = held && focused == band || touched == band
            Column(
                Modifier.weight(1f)
                    .onFocusChanged { if (it.hasFocus) focused = band }
                    .onPreviewKeyEvent { e ->
                        if (!held) return@onPreviewKeyEvent false
                        val way = when (e.key) {
                            Key.DirectionUp -> 1
                            Key.DirectionDown -> -1
                            // At the ends it stays where it is.
                            Key.DirectionLeft -> return@onPreviewKeyEvent band == 0
                            Key.DirectionRight -> return@onPreviewKeyEvent band == EQUALIZER_HZ.lastIndex
                            else -> return@onPreviewKeyEvent false
                        }
                        if (e.type == KeyEventType.KeyDown) set(band, now[band] + way)
                        true
                    }
                    // Not for a finger on the text around the track, which has no focus.
                    .focusClick(SliderShape) { held = inside && !held }
                    .semantics {
                        contentDescription = "${hzText(hz)} Hz"
                        progressBarRangeInfo = ProgressBarRangeInfo(curve[band].toFloat(), -EQUALIZER_DB.toFloat()..EQUALIZER_DB.toFloat(), 2 * EQUALIZER_DB - 1)
                        setProgress { set(band, it.roundToInt()); true }
                    }
                    .padding(vertical = 3.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // The number only while it matters: ten of them all the time are clutter.
                Txt(if (active || focused == band) signed(curve[band]) else "", Modifier.height(18.dp), style = VoimaType.Label.copy(textAlign = TextAlign.Center), maxLines = 1)
                Slider(
                    curve[band], active, arrows = held && focused == band,
                    Modifier.pointerInput(band) {
                        val edge = THUMB.toPx()
                        fun at(y: Float) = (EQUALIZER_DB - (y - edge) / (size.height - 2 * edge) * 2 * EQUALIZER_DB).roundToInt()
                        fun thumb() = edge + (EQUALIZER_DB - now[band]) / (2f * EQUALIZER_DB) * (size.height - 2 * edge)
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            if (abs(down.position.y - thumb()) > GRAB.toPx()) {
                                // Away from the thumb the finger may be on its way to scroll the page. Only a tap counts.
                                waitForUpOrCancellation()?.let { it.consume(); set(band, at(it.position.y)) }
                                return@awaitEachGesture
                            }
                            down.consume()
                            touched = band
                            val off = down.position.y - thumb()
                            try {
                                drag(down.id) { set(band, at(it.position.y - off)); it.consume() }
                            } finally {
                                touched = -1
                            }
                        }
                    },
                )
                Txt(hzText(hz), Modifier.height(18.dp), style = VoimaType.Muted.copy(textAlign = TextAlign.Center), maxLines = 1)
            }
        }
        }
    }
}

/** A track that is filled from the middle. */
@Composable
private fun Slider(db: Int, active: Boolean, arrows: Boolean, modifier: Modifier) {
    val at = animateFloatAsState(db.toFloat(), Motion.follow(), label = "band")
    val grown = animateFloatAsState(if (active) 1f else 0f, Motion.slide(), label = "thumb")
    val rest = Voima.Muted.copy(alpha = 0.35f)
    val accent = Voima.Accent
    val border = Voima.Border
    Canvas(modifier.fillMaxWidth().height(SLIDER_HEIGHT)) {
        val edge = THUMB.toPx()
        val x = size.width / 2
        val middle = size.height / 2
        val y = middle - at.value / EQUALIZER_DB * (middle - edge)
        val wide = 5.dp.toPx()
        fun bar(color: Color, from: Float, to: Float) =
            drawRoundRect(color, Offset(x - wide / 2, minOf(from, to)), Size(wide, abs(to - from)), CornerRadius(wide / 2))
        bar(rest, edge, size.height - edge)
        drawLine(rest, Offset(x - 8.dp.toPx(), middle), Offset(x + 8.dp.toPx(), middle), 1.5.dp.toPx())
        bar(accent, middle, y)
        val r = 8.dp.toPx() + 2.dp.toPx() * grown.value.coerceAtLeast(0f)
        drawCircle(if (arrows) accent else border, r + (if (arrows) 2.5.dp else 1.dp).toPx(), Offset(x, y))
        drawCircle(Color.White, r, Offset(x, y))
        if (arrows) {
            arrow(accent, x, y, -1)
            arrow(accent, x, y, 1)
        }
    }
}

/** In the thumb: up and down move it now. */
private fun DrawScope.arrow(color: Color, x: Float, y: Float, way: Int) {
    val near = y + way * 1.8.dp.toPx()
    val wide = 3.8.dp.toPx()
    drawPath(Path().apply { moveTo(x - wide, near); lineTo(x + wide, near); lineTo(x, near + way * 4.4.dp.toPx()); close() }, color)
}

private fun hzText(hz: Int) = if (hz >= 1_000) "${hz / 1_000}k" else "$hz"
private fun signed(db: Int) = if (db > 0) "+$db" else "$db"

private val SliderShape = RoundedCornerShape(12.dp)
private val SLIDER_HEIGHT = 104.dp
/** Room above and below the track for the thumb. */
private val THUMB = 13.dp
private val GRAB = 22.dp
