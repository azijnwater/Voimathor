package fi.voima.thor.ui.screens

import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.sound.SpeakersState
import fi.voima.thor.sound.VoimaSpeakers
import fi.voima.thor.ui.components.RowIcon
import fi.voima.thor.ui.components.ToggleRow
import fi.voima.thor.ui.components.Txt
import fi.voima.thor.ui.components.focusClick
import fi.voima.thor.ui.setup.LocalSealWear
import fi.voima.thor.ui.setup.SealMood
import fi.voima.thor.ui.setup.SealPoses
import fi.voima.thor.ui.setup.SealWear
import fi.voima.thor.ui.setup.drawVoima
import fi.voima.thor.ui.setup.soft
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaType
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * The switch, with a small player plugged into it to hear what it does. On another output there is nothing to compare, and the switch
 * says so. [equalizer] hangs on the same cable and works on every output.
 */
@Composable
internal fun BetterSpeakers(on: Boolean, state: SpeakersState, equalizer: (@Composable () -> Unit)? = null, onChange: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val song = remember { SpeakerSong(ctx) }
    val onSpeakers by remember { VoimaSpeakers.onSpeakers(ctx) }.collectAsStateWithLifecycle(true)
    LifecycleStartEffect(song) { onStopOrDispose { song.close() } }
    LaunchedEffect(onSpeakers) { if (!onSpeakers) song.pause() }
    val detail = when {
        state == SpeakersState.OTHER_APP -> str(R.string.off_because_of_another_sound_app)
        state == SpeakersState.FAILED -> str(R.string.not_working_turn_it_off_and_on)
        !onSpeakers -> str(if (fi.voima.thor.core.Thor.isDuo()) R.string.only_for_the_built_in_speakers else R.string.only_for_the_thors_speakers)
        else -> null
    }
    PluggedIn(
        // A title alone leaves room below it. Voima needs that too, to stick out over the player.
        gap = if (detail == null) (-4).dp else 6.dp,
        row = { ToggleRow(str(R.string.better_speakers), on, detail, icon = Icons.Rounded.Speaker, onChange = onChange) },
        plugs = listOfNotNull(if (onSpeakers) ({ SongRow(song, remember { SongDance() }, boosted = state == SpeakersState.ON) }) else null, equalizer),
    )
}

/** [plugs] under the title of [row], each on the cable from its icon. One child of the card, so no line comes between them. */
@Composable
internal fun PluggedIn(gap: Dp, row: @Composable () -> Unit, plugs: List<@Composable () -> Unit>) {
    val tops = remember { mutableStateMapOf<Int, Float>() }
    val cable = Voima.Text
    Column(
        Modifier.drawBehind {
            val first = tops[0] ?: return@drawBehind
            val x = 12.dp.toPx()
            val from = (first - gap.toPx()) / 2 + 10.dp.toPx()
            for (n in plugs.indices) {
                val to = (tops[n] ?: continue) + TAG_HEIGHT.toPx() / 2
                // The second one comes straight down past the first.
                val turn = if (n == 0) from else to - 24.dp.toPx()
                val line = Path().apply { moveTo(x, from); lineTo(x, turn); cubicTo(x, to - 4.dp.toPx(), x + 6.dp.toPx(), to, UNDER_TITLE.toPx(), to) }
                drawPath(line, cable, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
            }
        },
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        row()
        plugs.forEachIndexed { n, plug ->
            Box(Modifier.padding(start = UNDER_TITLE, top = if (n > 0) 6.dp - gap else 0.dp, bottom = if (n == plugs.lastIndex) 4.dp else 0.dp).onPlaced { tops[n] = it.positionInParent().y }) { plug() }
        }
    }
}

/** Play or pause, the bars of the song with Voima on them, and what plays. One stop for the D-pad: A plays, left and right go four beats on. */
@Composable
private fun SongRow(song: SpeakerSong, dance: SongDance, boosted: Boolean) {
    var visible by remember { mutableStateOf(true) }
    // Runs only while something moves, so a paused song draws nothing.
    LaunchedEffect(song.playing, song.held, song.gliding, boosted, visible) {
        if (!visible) return@LaunchedEffect
        dance.begin()
        var last = withInfiniteAnimationFrameNanos { it }
        while (dance.moves(song.playing, song.held || song.gliding, boosted)) withInfiniteAnimationFrameNanos { now ->
            val passed = ((now - last) / 1e9f).coerceIn(0f, 0.1f)
            last = now
            song.follow(now, passed)
            dance.step(passed, song.playing, boosted, song.held || song.gliding, song.at)
        }
    }
    SongTag(
        song.playing, { song.at }, { song.held || song.gliding }, dance,
        Modifier
            .onGloballyPositioned { visible = !it.boundsInWindow().isEmpty }
            .onKeyEvent { e ->
                val way = when (e.key) { Key.DirectionLeft -> -1; Key.DirectionRight -> 1; else -> return@onKeyEvent false }
                if (e.type == KeyEventType.KeyDown) song.skip(way * SKIP_BEATS)
                true
            }
            .focusClick(TagShape, pressSound = false, onClick = song::toggle),
        Modifier.pointerInput(song) {
            val edge = EDGE.toPx()
            fun part(x: Float) = (x - edge) / (size.width - 2 * edge)
            awaitEachGesture {
                // Consumed, so the row's own click doesn't also fire.
                val down = awaitFirstDown().also { it.consume() }
                try {
                    song.hold(part(down.position.x))
                    // Up and down as well, or the page takes a finger that isn't quite level for a scroll.
                    drag(down.id) { song.hold(part(it.position.x)); it.consume() }
                } finally {
                    song.letGo()
                }
            }
        },
    )
}

/** Dark has less between a card and what is sunk into it. */
@Composable
internal fun tagTray() = if (Voima.Dark) Voima.Sunken else Voima.Sunken.copy(alpha = 0.5f)

@Composable
internal fun SongTag(playing: Boolean, at: () -> Float, held: () -> Boolean, dance: SongDance, tag: Modifier = Modifier, line: Modifier = Modifier) {
    val rest = Voima.Muted.copy(alpha = 0.35f)
    val played = Voima.Accent
    val tray = tagTray()
    val wear = LocalSealWear.current
    val name = str(if (playing) R.string.pause else R.string.play)
    Box {
        Row(tag.background(tray, TagShape).semantics { contentDescription = name }, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(PLAY_WIDTH, TAG_HEIGHT), contentAlignment = Alignment.Center) {
                RowIcon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, size = 20.dp)
            }
            Canvas(line.size(BARS_WIDTH, TAG_HEIGHT)) { with(dance) { drawBars(at(), rest, played) } }
            Txt(TITLE, Modifier.padding(start = 4.dp, end = 12.dp), style = VoimaType.Caption, maxLines = 1)
        }
        // On top of the focus mark, as Voima sticks out over the edge. It takes no touches.
        Canvas(Modifier.padding(start = PLAY_WIDTH).size(BARS_WIDTH, TAG_HEIGHT)) { with(dance) { drawSeal(at(), held(), playing, wear) } }
    }
}

/** How the bars and Voima on them move. Everything keeps to the beat and fits in four of them, so a skip of four doesn't show. */
@Stable
internal class SongDance {
    /** From Voima asleep, 0, to the full dance, 1. */
    var energy by mutableFloatStateOf(0f)
    /** From 0 to 1 as Better speakers comes on: higher bars, higher hops and a turn every eight beats. */
    var boost by mutableFloatStateOf(0f)
    private var now by mutableFloatStateOf(0f)
    private var settled = 0f

    /** From dancing, 0, to carried along the bars, 1: by a finger, or by a skip. Carried, nothing keeps to a beat that flies past. */
    var carried by mutableFloatStateOf(0f)
        private set
    /** How far Voima leans back while it is carried, in degrees. */
    private var lean by mutableFloatStateOf(0f)
    private var was = Float.NaN
    /** Let go in the middle of a turn, Voima waits for the next one. */
    private var turnMissed = false

    private val poses = SealPoses()

    /** Something changed, and Voima takes a moment to get into its next pose. */
    fun begin() { settled = now + 0.3f }

    fun moves(playing: Boolean, held: Boolean, boosted: Boolean) =
        playing || held || now < settled || energy > 0f || carried > 0f || boost != (if (boosted) 1f else 0f)

    fun step(passed: Float, playing: Boolean, boosted: Boolean, held: Boolean = false, at: Float = 0f) {
        now += passed
        fun Float.to(on: Boolean, over: Float = CHANGE_S) = if (on) (this + passed / over).coerceAtMost(1f) else (this - passed / over).coerceAtLeast(0f)
        energy = energy.to(playing)
        boost = boost.to(boosted)
        carried = carried.to(held, GRAB_S)
        val speed = if (held && passed > 0f && !was.isNaN()) (at - was) / passed else 0f
        was = at
        lean += ((speed * -24f).coerceIn(-14f, 14f) - lean) * (1f - exp(-passed / LEAN_S))
        if (carried == 1f) turnMissed = true else if ((at * SpeakerSong.BEATS).mod(8f) < 7f) turnMissed = false
    }

    private fun DrawScope.pitch() = (size.width - 2 * EDGE.toPx()) / LOUD.size

    /** The top of a bar. Better speakers makes them all higher. */
    private fun DrawScope.top(bar: Int) = floor() - LOUD[bar.coerceIn(LOUD.indices)] * (9f + 3f * soft(boost)).dp.toPx()

    /** The height at [place] over the bars around it, so Voima glides over them instead of taking each one. */
    private fun DrawScope.hills(place: Float): Float {
        var sum = 0f
        var all = 0f
        for (bar in place.toInt() - 4..place.toInt() + 4) {
            val far = (bar + 0.5f - place) / 1.6f
            val weight = exp(-far * far)
            sum += top(bar) * weight
            all += weight
        }
        return sum / all
    }

    private fun DrawScope.floor() = size.height - 7.dp.toPx()

    fun DrawScope.drawBars(at: Float, rest: Color, played: Color) {
        val pitch = pitch()
        val wide = pitch * 0.62f
        for (n in LOUD.indices) {
            val top = top(n)
            val from = Offset(EDGE.toPx() + pitch * n + (pitch - wide) / 2, top)
            drawRoundRect(if (n <= (at * LOUD.size).toInt()) played else rest, from, Size(wide, floor() - top), CornerRadius(wide / 2))
        }
    }

    fun DrawScope.drawSeal(at: Float, held: Boolean, playing: Boolean, wear: SealWear?) {
        val grip = soft(carried)
        val life = soft(energy) * (1f - grip)
        val more = soft(boost)
        val beats = at * SpeakerSong.BEATS
        val beat = beats.mod(1f)
        val place = at * LOUD.size
        val bar = place.toInt()
        val steps = top(bar) + (top(bar + 1) - top(bar)) * soft(place - bar)
        val foot = steps + (hills(place) - steps) * grip
        val span = SEAL.toPx()
        val last = beats.mod(8f) - 7f
        val spins = boost == 1f && last > 0f && !turnMissed
        drawVoima(
            if (!playing) SealMood.SLEEPY else if (boost > 0.5f) SealMood.CHEERING else SealMood.PLAYING,
            // Asleep the "z z" stands still, wherever in the song that is.
            if (held) (now * SpeakerSong.BEATS / SpeakerSong.SECONDS).mod(4f) / 4f else if (playing) beats.mod(4f) / 4f else 0f,
            Offset(EDGE.toPx() + pitch() * place, foot - 19.5f * span / 60f), span,
            turn = life * (6f + 3f * more) * sin(beats * PI.toFloat()) - (if (spins) 360f * soft(last) * (1f - grip) else 0f) + lean * grip,
            stretch = 1f - life * (0.05f + 0.05f * more) * cos(beat * 2 * PI.toFloat()),
            hop = 9f * grip + life * 4f * beat * (1f - beat) * (6f + 4f * more + if (spins) 3f else 0f),
            glad = held, wear = wear, poses = poses, now = now,
        )
    }

    private companion object {
        const val CHANGE_S = 0.45f
        const val GRAB_S = 0.14f
        const val LEAN_S = 0.09f
    }
}

private const val SKIP_BEATS = 4
private const val TITLE = "Do It"
internal val TAG_HEIGHT = 36.dp
internal val PLAY_WIDTH = 34.dp
private val BARS_WIDTH = 188.dp
/** Where the title of a row with an icon starts. */
private val UNDER_TITLE = 38.dp
internal val TagShape = RoundedCornerShape(12.dp)
private val SEAL = 28.dp
/** Room at both ends for Voima. */
private val EDGE = 12.dp

/** How loud the song is, for every two beats of it. */
private val LOUD = floatArrayOf(0.48f, 0.93f, 0.9f, 0.95f, 0.79f, 0.9f, 0.88f, 0.93f, 0.81f, 0.9f, 0.9f, 0.98f, 0.79f, 0.76f, 0.48f, 0.67f, 0.62f, 0.71f, 0.93f, 0.95f, 0.81f, 0.81f, 0.81f, 0.81f, 0.74f, 0.79f, 0.76f, 0.74f)
