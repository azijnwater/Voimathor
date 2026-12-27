package fi.voima.thor.panel.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.theme.VerticalFillSpec
import fi.voima.thor.ui.Motion
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.flow.collectLatest

// The panel is open while a game runs, so nothing here moves by itself: every movement answers the player and ends within
// half a second.

/** How the picture on a tile answers a press. */
internal enum class TileNod { SPIN, REWIND, SHAKE, BEAT, SHUTTER, TAKEOFF, SWING, HOP }

private val NODS: Map<PanelIcon, TileNod> = buildMap {
    fun of(nod: TileNod, vararg icons: PanelIcon) = icons.forEach { put(it, nod) }
    fun of(nod: TileNod, vararg tiles: PanelTile) = tiles.forEach { put(PanelIcons.forTile(it), nod) }
    of(TileNod.SPIN, PanelIcons.fan, PanelIcons.fanQuiet, PanelIcons.fanSmart, PanelIcons.fanSport, PanelIcons.fanCustom, PanelIcons.swapScreens)
    of(TileNod.SPIN, PanelTile.FAN_CONTROL, PanelTile.REFRESH_RATE)
    of(TileNod.REWIND, PanelTile.INSTANT_REPLAY)
    of(TileNod.SHAKE, PanelTile.VIBRATION, PanelTile.CLEAR_MEMORY, PanelTile.CLEAR_ALL_TASKS, PanelTile.CLOSE_GAME)
    of(TileNod.BEAT, PanelTile.AMBIENT_LIGHT, PanelTile.SCREEN_RECORD, PanelTile.WIFI, PanelTile.BLUETOOTH, PanelTile.SCREEN_CAST, PanelTile.NIGHT_LIGHT)
    of(TileNod.SHUTTER, PanelTile.SCREENSHOT, PanelTile.KEEP_SCREEN_ON, PanelTile.DISPLAYS_OFF, PanelTile.SLEEP)
    of(TileNod.TAKEOFF, PanelTile.AIRPLANE_MODE)
    of(TileNod.SWING, PanelTile.PERFORMANCE_MODE, PanelTile.MIC_MUTE, PanelTile.MUTE, PanelTile.CONTROLLER_STYLE)
    of(TileNod.SWING, PanelIcons.navSettings, PanelIcons.navEdit, PanelIcons.micOn)
}

/** The pictures of a brightness slider: a sun that turns as its slider goes up. */
internal val SUNS = setOf(PanelIcons.forBrightness(0), PanelIcons.forBrightness(50), PanelIcons.forBrightness(100))

/** One tile's colour and picture on the move. A tile that is there already shows its state at once. */
@Stable
internal class TileMotion(on: Boolean) {
    /** How much of the circle has the colour of a tile that is on. */
    val fill = Animatable(if (on) 1f else 0f)
    private val nod = Animatable(1f)
    /** How the picture was drawn last, and what was left of that when the next press came. */
    private var seen = Look.STILL
    private var rest = Look.STILL

    suspend fun turn(on: Boolean) { fill.animateTo(if (on) 1f else 0f, if (on) Motion.slide() else Motion.answer()) }

    suspend fun nod() {
        rest = if (nod.value < 1f) seen else Look.STILL
        nod.snapTo(0f)
        nod.animateTo(1f, tween(460, easing = LinearEasing))
    }

    fun GraphicsLayerScope.pose(kind: TileNod) {
        val p = nod.value
        if (p >= 1f) return
        // A press in the middle of the last answer goes on from there.
        val now = look(kind, p) + rest * (1f - p / 0.4f).coerceAtLeast(0f).let { it * it }
        seen = now
        rotationZ = now.turn
        scaleX = 1f + now.wide
        scaleY = 1f + now.tall
        translationX = now.x * size.width
        translationY = now.y * size.height
    }

    private fun look(kind: TileNod, p: Float): Look {
        val left = 1f - p
        fun turn(x: Float) = sin(x * 2 * PI).toFloat()
        return when (kind) {
            TileNod.SPIN -> Look(turn = 360f * (1f - left * left * left))
            TileNod.REWIND -> Look(turn = -360f * (1f - left * left * left))
            TileNod.SHAKE -> Look(turn = 17f * turn(p * 3f) * left)
            TileNod.BEAT -> (0.24f * abs(turn(p)) * left).let { Look(wide = it, tall = it) }
            TileNod.SHUTTER -> Look(tall = -0.85f * sin(minOf(p * 2.2f, 1f) * PI).toFloat())
            TileNod.TAKEOFF -> {
                // Off at the top right, and back in from the bottom left.
                val way = if (p < 0.45f) (p / 0.45f).let { it * it } else -((1f - p) / 0.55f).let { it * it }
                Look(x = way * 1.3f, y = -way * 1.3f)
            }
            TileNod.SWING -> Look(turn = -20f * turn(p * 1.5f) * left)
            TileNod.HOP -> Look(y = -0.16f * abs(turn(p)) * left * 1.4f, wide = 0.10f * turn(p * 1.5f) * left)
        }
    }

    /** How far the picture is from its rest: in degrees, and in its own size. */
    private class Look(val turn: Float = 0f, val wide: Float = 0f, val tall: Float = 0f, val x: Float = 0f, val y: Float = 0f) {
        operator fun plus(o: Look) = Look(turn + o.turn, wide + o.wide, tall + o.tall, x + o.x, y + o.y)
        // The short way back after most of a turn.
        operator fun times(k: Float) = Look((turn - 360f * (turn / 360f).roundToInt()) * k, wide * k, tall * k, x * k, y * k)

        companion object {
            val STILL = Look()
        }
    }
}

@Composable
internal fun rememberTileMotion(on: Boolean): TileMotion {
    val motion = remember { TileMotion(on) }
    LaunchedEffect(on) { motion.turn(on) }
    return motion
}

/** The answer of [icon]'s picture to a press. */
internal fun Modifier.nods(motion: TileMotion, icon: PanelIcon): Modifier {
    val kind = NODS[icon] ?: TileNod.HOP
    return graphicsLayer { with(motion) { pose(kind) } }
}

/** The colour of a tile that is on, growing out of the middle over the [off] colour. */
internal fun Modifier.tileFill(on: VerticalFillSpec, off: Color, motion: TileMotion): Modifier = drawWithCache {
    val gradient = if (on.isGradient) Brush.verticalGradient(*on.stops.map { it.fraction to it.color }.toTypedArray()) else null
    val whole = size.minDimension / 2f
    onDrawBehind {
        val fill = motion.fill.value
        if (fill < 1f) drawRect(off)
        if (fill >= 1f) {
            drawRect(on.baseColor)
            if (gradient != null) drawRect(gradient)
        } else if (fill > 0f) {
            drawCircle(on.baseColor, whole * fill)
            if (gradient != null) drawCircle(gradient, whole * fill)
        }
    }
}

/** How a page's cards come in: up with the panel when it opens, from their own side when the player turns the page. */
@Stable
internal class PageEntrance(playing: Boolean, private val side: Offset) {
    private val clock = Animatable(if (playing) 0f else 1f)

    suspend fun run() { if (clock.value < 1f) clock.animateTo(1f, tween(330, easing = LinearEasing)) }

    /** The way a card at [card] on a page of [page] still has to go. Cards further along the way follow the first ones. */
    fun left(card: Rect, page: Size, far: Float): Offset {
        val p = clock.value
        if (p >= 1f) return Offset.Zero
        val along = when {
            side.x > 0f -> card.left / page.width
            side.x < 0f -> 1f - card.right / page.width
            else -> card.top / page.height
        }.coerceIn(0f, 1f)
        val x = (p * (1f + LAG) - LAG * along).coerceIn(0f, 1f) - 1f
        // Just past its place and back.
        val at = 1f + (BACK + 1f) * x * x * x + BACK * x * x
        return side * (far * (1f - at))
    }

    private companion object {
        const val LAG = 0.45f
        const val BACK = 1.1f
    }
}

/** A new entrance each time the page becomes [visible]. [side] is where it comes from once the panel is open. */
@Composable
internal fun rememberPageEntrance(visible: Boolean, side: Float, still: Boolean, opened: Boolean): PageEntrance {
    val entrance = remember(visible) { PageEntrance(visible && !still, if (opened) Offset(side, 0f) else Offset(0f, 1f)) }
    LaunchedEffect(entrance) { entrance.run() }
    return entrance
}

/** How a card hangs from the finger: it leans back from the way it goes, and hangs straight again when that stops. In degrees. */
@Composable
internal fun rememberLean(held: Boolean, at: () -> Offset): () -> Float {
    val lean = remember { Animatable(0f) }
    LaunchedEffect(held) {
        if (!held) {
            if (lean.value != 0f) lean.animateTo(0f, spring(0.45f, 420f))
            return@LaunchedEffect
        }
        var last = at()
        var time = withFrameNanos { it }
        // Frames only while the card moves: a finger that lies still draws nothing.
        snapshotFlow(at).collectLatest { here ->
            val now = withFrameNanos { it }
            val speed = (here.x - last.x) / ((now - time) / 1e9f).coerceIn(0.008f, 0.1f)
            last = here
            time = now
            lean.animateTo((speed * 0.0042f).coerceIn(-7f, 7f), spring(1f, 500f))
            lean.animateTo(0f, spring(0.5f, 320f))
        }
    }
    return { lean.value }
}
