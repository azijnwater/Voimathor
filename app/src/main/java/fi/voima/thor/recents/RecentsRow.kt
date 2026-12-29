package fi.voima.thor.recents

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.ImageBitmap
import fi.voima.thor.core.Thor
import fi.voima.thor.ui.components.FaceButtons
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sqrt

/** The screen is laid out on a stage of 1920x1080, whatever the density. */
internal object Stage {
    const val W = 1920f
    const val H = 1080f
    const val CARD_W = 1040f
    const val CARD_H = 585f
    /** Fallback aspect ratio for the Thor's bottom screen (1240x1080 landscape) when DisplayManager has none. */
    const val BOTTOM_ASPECT = 1240f / 1080f
    const val CARD_Y = 424f
    /** A neighbour's size next to the selected app's. */
    const val SMALL = .66f
    const val GAP = 80f
    /** From the top of a card to under its name. */
    const val WITH_NAME = 697f
    const val NAME_WIDE = 750f
    const val NAME_SMALL = 354f
}

internal class Spring(var x: Float, private val k: Float, damping: Float, private val unit: Float = 1f) {
    var target = x
    var v = 0f
    private val c = 2 * damping * sqrt(k)

    fun snap(to: Float) { x = to; target = to; v = 0f }

    /** False once it stands still. */
    fun step(dt: Float): Boolean {
        val n = ceil(dt / .004f).toInt()
        val h = dt / n
        repeat(n) { v += (-k * (x - target) - c * v) * h; x += v * h }
        if (abs(x - target) >= .0008f * unit || abs(v) >= .01f * unit) return true
        snap(target)
        return false
    }
}

internal sealed interface Picture {
    data object Loading : Picture
    /** The app forbids pictures or has none, so its icon shows. */
    data object None : Picture
    class Shot(val image: ImageBitmap) : Picture
}

/** [home]: the card of the home app, which is always there and only opens. */
internal class AppCard(val id: Int, val app: String, val name: String, screen: Int, val home: Boolean = false) {
    var screen by mutableIntStateOf(screen)
    var picture by mutableStateOf<Picture>(Picture.Loading)
    var icon by mutableStateOf<ImageBitmap?>(null)
    /** The long name fits only in the middle. */
    var wide by mutableStateOf(false)
    var order by mutableFloatStateOf(0f)
    val slot = Spring(0f, 510f, .9f)
    val y = Spring(0f, 420f, .8f, unit = 300f)
    val width = Spring(Stage.CARD_W, 510f, .9f, unit = 300f)
    var nameWidth = 0f
}

/** Where a card is drawn on the [Stage]: its middle, size and strength. [side] runs from -1 (left neighbour) to 1. */
internal class Place(val x: Float, val y: Float, val scale: Float, val alpha: Float, val side: Float)

/**
 * The buttons by what games get from them: A opens and B goes back wherever they sit, as everywhere in Android. What is printed on
 * the button that does so is up to [FaceButtons]. [code] is null for one that has no hint.
 */
internal enum class PadButton(val code: Int? = null) {
    LEFT, RIGHT, A(FaceButtons.A), X(FaceButtons.X), Y(FaceButtons.Y), B(FaceButtons.B), L1(310), R1(311),
}

/** What the row asks of Android. */
internal interface RowActions {
    fun open(card: AppCard)
    fun home()
    /** False, with a word to the player, when [to] can't take an app now. */
    fun canMove(to: Int): Boolean = true
    fun bothScreensOn(): Boolean = true
    fun staysOnSwap(pkg: String): Boolean = false
    fun move(card: AppCard, to: Int)
    fun minimize(card: AppCard) {}
    fun swap() {}
    fun close(cards: List<AppCard>)
    /** The player goes back to the top screen: from now on the buttons are for what is there. */
    fun leaving()
    /** Nothing of the screen shows any more. */
    fun gone()
}

/** Everything the recent apps screen does, without Android. The buttons and the touches come in, [Place]s come out. */
internal class RecentsRow(
    private val scope: CoroutineScope,
    private val actions: RowActions,
    /** Real landscape width / height of the bottom display, used to shape bottom-screen cards. */
    private val bottomAspect: Float = Stage.BOTTOM_ASPECT,
) {
    /** Width of a bottom-screen card on the 1920x1080 stage, matching the bottom display's aspect ratio at [Stage.CARD_H]. */
    val bottomCardW: Float = (Stage.CARD_H * bottomAspect).coerceIn(Stage.CARD_H * 0.8f, Stage.CARD_W)

    fun cardWidthFor(screen: Int, home: Boolean): Float =
        if (!home && screen == Thor.BOTTOM_DISPLAY) bottomCardW else Stage.CARD_W

    fun widthOf(card: AppCard): Float {
        frame
        return card.width.x
    }

    val cards = mutableStateListOf<AppCard>()
    /** Closed ones that still fly off. */
    val going = mutableStateListOf<AppCard>()
    var selected by mutableIntStateOf(0)
        private set
    var shown by mutableStateOf(false)
        private set
    /** The app in front on the top screen, if it is in the list. */
    var front by mutableStateOf<AppCard?>(null)
        private set
    /** The app in front on the bottom screen, if it is in the list. */
    var bottomFront by mutableStateOf<AppCard?>(null)
        private set
    var pressed by mutableStateOf<PadButton?>(null)
        private set
    var holding by mutableStateOf(false)
        private set
    val current: AppCard? get() = cards.getOrNull(selected)
    /** Without the home app. */
    val apps: Int get() = cards.count { !it.home }
    private val swappableTop: AppCard? get() = front?.takeIf { !it.home && !actions.staysOnSwap(it.app) }
    private val swappableBottom: AppCard? get() = bottomFront?.takeIf { !it.home && !actions.staysOnSwap(it.app) }
    val canSwap: Boolean get() = actions.bothScreensOn() && (swappableTop != null || swappableBottom != null)
    /** Only apps currently showing on either screen can be minimized to the background. */
    val canMinimize: Boolean get() = current?.let { !it.home && (it === front || it === bottomFront) } == true

    private val pos = Spring(0f, 510f, .9f)
    private var zoom = Spring(0f, 1600f, 1f)
    private val appear = Spring(1f, 700f, 1f)
    /** The card that grows out of the top screen and back into it. */
    private var hero: AppCard? = null
    /** The card that drops to the bottom screen. */
    private var drop: AppCard? = null
    private var frame by mutableLongStateOf(0L)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var hold: Job? = null
    private var repeating: Job? = null
    private var flash: Job? = null
    private var closingAfterAction: Job? = null
    private var left = false
    /** An app that isn't on the top screen yet opens behind its picture, which stays until [opened]. */
    private var awaits = false
    /** It is drawn out of sight and goes nowhere by itself until [begin]. */
    private var waits by mutableStateOf(false)
    /** The row comes up from below over the home screen, and goes back down there. */
    private var rises = false
    /** The way up is done, so work that can cost a frame may start. */
    private var settled by mutableStateOf(false)
    /** Loading a picture holds up the drawing for a moment, so only what shows is loaded while the row comes up. */
    val calm: Boolean get() = waits || settled
    /** The player uses the screen by touch, so it needs no buttons. */
    var touched = false

    /** 0 is the top screen as it was, 1 the row. */
    val open: Float get() { frame; return zoom.x.coerceIn(0f, 1f) }
    /** Of the whole screen, for one that comes up in place. */
    val strength: Float get() { frame; return appear.x.coerceIn(0f, 1f) }
    val hintAlpha: Float get() = (open * 1.6f - .6f).coerceIn(0f, 1f)
    /** How far below its place everything is, on the [Stage]. */
    val lift: Float get() { frame; return if (hero != null) 0f else (1 - zoom.x) * if (rises) RISE else LIFT }
    val backdropAlpha: Float get() = if (hero != null) (open * 7).coerceIn(0f, 1f) else (open * 1.4f).coerceIn(0f, 1f)

    /**
     * [home] on the left, then [apps] in the order they were used. The one in front on the top screen goes first. [inPlace]: the row comes
     * up as it is, and nothing shrinks into it. [rises]: it waits for [begin] and then comes up over the home screen. Until then it is
     * drawn nearly in place, so that everything is loaded and drawn once before the movement. [follows]: it waits for [begin] as well, and
     * keeps the front app where Android has it under the finger.
     */
    fun fill(
        home: AppCard,
        apps: List<AppCard>,
        frontId: Int,
        inPlace: Boolean = false,
        bottomFrontId: Int = -1,
        rises: Boolean = false,
        follows: Boolean = false,
        waits: Boolean = false,
    ) {
        this.rises = rises
        zoom = Spring(0f, 1600f, 1f)
        this.waits = rises || follows || waits
        // Takeover opens opaque from frame 1 so Android's recents never shows through behind ours.
        if (inPlace || rises) { zoom.snap(0.92f); appear.snap(1f) }
        val first = apps.firstOrNull { it.id == frontId }
        cards.clear()
        cards += home
        cards += listOfNotNull(first) + apps.filter { it !== first }
        front = first
        bottomFront = apps.firstOrNull { it.id == bottomFrontId }
        hero = first
        select(1)
        pos.snap(pos.target)
        cards.forEachIndexed { i, card ->
            card.slot.snap(i.toFloat())
            card.width.snap(cardWidthFor(card.screen, card.home))
        }
        layers()
    }

    /** Everything is drawn: it goes to where the movement starts, which shows nothing. */
    fun rest() {
        if (!waits) return
        zoom.snap(0f)
        frame++
    }

    /** [covers]: something behind it may not show, so it comes up as it is after all. Otherwise it goes on from where the finger has it. */
    fun begin(covers: Boolean = false) {
        if (!waits) return
        waits = false
        if (covers) { rises = false; zoom.snap(0.92f) }
        show()
    }

    /**
     * The finger is [up] above where it began, on the [Stage]. Android keeps the bottom of the app at the finger, so the front app's card
     * goes there too. Over the home screen the row comes up a part of its way.
     */
    fun follow(up: Float) {
        if (!waits) return
        if (rises) {
            // Follow the finger directly so the row slides up with the thumb instead of lagging behind.
            zoom.snap((up / HOME_WAY).coerceIn(0f, 1f) * HOME_PART)
            frame++
        } else {
            // Allow z up to 1.24 (0.43 of screen width) to match Android's shrunken app before growing smoothly to 0.54 on begin().
            zoom.snap((up / APP_WAY).coerceIn(0f, 1.24f))
            frame++
        }
    }

    /** The swipe ended in nothing: what shows of it goes back down. */
    fun retreat() {
        waits = false
        shown = false
        zoom.target = 0f
        wake()
    }

    /** The app from [leave] is there now, or won't come. */
    fun opened() {
        awaits = false
        wake()
    }

    fun show() {
        if (waits) return
        shown = true
        zoom.target = 1f
        appear.target = 1f
        wake()
    }

    /** Moves whenever something has to, and waits without a frame when nothing does. */
    suspend fun run() {
        while (true) {
            wake.receive()
            var last = withFrameNanos { it }
            do {
                val busy = withFrameNanos { now -> tick(((now - last) / 1e9f).coerceIn(.001f, .034f)).also { last = now } }
            } while (busy)
        }
    }

    internal fun tick(dt: Float): Boolean {
        var busy = zoom.step(dt)
        busy = appear.step(dt) || busy
        if (drag == null) busy = pos.step(dt) || busy
        for (card in cards + going) {
            busy = card.slot.step(dt) || busy
            busy = card.width.step(dt) || busy
            if (drag?.lifted !== card) busy = card.y.step(dt) || busy
        }
        going.removeAll { it.y.x < -700f }
        layers()
        frame++
        if (shown && abs(zoom.x - 1f) < .03f) settled = true
        if (!shown && !waits && zoom.x < .003f && !left && !awaits) {
            // The picture of an app is never quite what the app draws now, so one fades into the other.
            if (hero != null && appear.target != 0f) {
                appear.target = 0f
                busy = true
            } else if (hero == null || appear.x < .02f) {
                left = true
                actions.gone()
            }
        }
        return busy && !left
    }

    private fun layers() {
        for (card in cards + going) {
            val away = abs(card.slot.x - pos.x)
            card.wide = away < .12f
            card.order = if (card === hero && zoom.x < .98f) 3f else if (away < .5f) 2f else 1f
        }
    }

    private fun scaleAt(slot: Float): Float = 1 - (1 - Stage.SMALL) * min(abs(slot - pos.x), 1f)

    /** Center x for every slot index in [cards] with constant visual gap [Stage.GAP] between adjacent cards. */
    private fun anchors(): FloatArray {
        val n = cards.size
        if (n == 0) return FloatArray(0)
        val hw = FloatArray(n) { i -> cards[i].width.x * scaleAt(i.toFloat()) / 2f }
        val p = pos.x.coerceIn(0f, (n - 1).toFloat())
        val lo = floor(p).toInt()
        val hi = min(lo + 1, n - 1)
        val frac = p - lo
        val d = if (lo == hi) 0f else hw[lo] + Stage.GAP + hw[hi]
        val xs = FloatArray(n)
        xs[lo] = Stage.W / 2f - frac * d
        for (i in lo + 1 until n) xs[i] = xs[i - 1] + hw[i - 1] + Stage.GAP + hw[i]
        for (i in lo - 1 downTo 0) xs[i] = xs[i + 1] - hw[i + 1] - Stage.GAP - hw[i]
        // Rubber-band shift when dragged past either end of the row.
        val over = pos.x - p
        if (over != 0f) {
            val edgeStep = (if (over < 0f) cards.first().width.x else cards.last().width.x) * Stage.SMALL + Stage.GAP
            val shift = -over * edgeStep
            for (i in 0 until n) xs[i] += shift
        }
        return xs
    }

    private fun centerForSlot(slot: Float, cardW: Float, xs: FloatArray): Float {
        val n = xs.size
        if (n == 0) return Stage.W / 2f + (slot - pos.x) * (cardW * Stage.SMALL + Stage.GAP)
        val step = cardW * Stage.SMALL + Stage.GAP
        if (slot <= 0f) return xs[0] + slot * step
        if (slot >= n - 1) return xs[n - 1] + (slot - (n - 1)) * step
        val lo = floor(slot).toInt()
        val hi = lo + 1
        return mix(xs[lo], xs[hi], slot - lo)
    }

    fun place(card: AppCard): Place {
        frame
        val z = zoom.x
        val off = card.slot.x - pos.x
        val away = abs(off)
        val t = min(away, 1f)
        var scale = 1 - (1 - Stage.SMALL) * t
        val cardW = card.width.x
        var x = centerForSlot(card.slot.x, cardW, anchors())
        var y = Stage.CARD_Y + card.y.x
        var alpha = 1f
        val from = hero
        if (card === from) {
            scale = mix(Stage.W / cardW, scale, z)
            x = mix(Stage.W / 2, x, z)
            y = mix(Stage.H / 2, y, z)
        } else if (from != null && card !== drop) {
            val nz = z.coerceIn(0f, 1f)
            x += (if (card.slot.x < from.slot.x) -1 else 1) * (1 - nz) * 1500
        } else if (from == null) {
            // Reach full opacity quickly as the row rises so it moves solidly with the finger instead of looking like a ghost.
            alpha = if (rises) (z * 3.5f).coerceIn(0f, 1f) else z.coerceIn(0f, 1f)
            y += lift
            if (rises) scale *= 1 - (1 - z) * RISE_SMALLER
        }
        if (card.y.x < -30) alpha *= (1 + (card.y.x + 30) / 520).coerceIn(0f, 1f)
        if ((!shown && z <= 0f && from == null) || abs(x - Stage.W / 2) >= Stage.W / 2 + cardW * scale / 2 + 40) alpha = 0f
        return Place(x, y, scale, alpha, sign(off) * t)
    }

    // ---- buttons ----

    fun press(button: PadButton) {
        if (!shown) return
        if (closingAfterAction?.isActive == true) {
            if (button == PadButton.B) leave()
            return
        }
        when (button) {
            PadButton.LEFT, PadButton.RIGHT -> {
                val by = if (button == PadButton.LEFT) -1 else 1
                letGoOfY(act = false)
                go(by)
                repeating?.cancel()
                repeating = scope.launch {
                    delay(REPEAT_AFTER_MS)
                    while (true) { go(by, held = true); delay(REPEAT_MS) }
                }
            }
            PadButton.Y -> holdY()
            PadButton.L1 -> {
                if (!canMinimize) return
                letGoOfY(act = false)
                flash(button)
                minimize()
            }
            PadButton.R1 -> {
                if (!canSwap) return
                letGoOfY(act = false)
                flash(button)
                swap()
            }
            else -> {
                if (button == PadButton.X && current?.home != false || button != PadButton.B && current == null) return
                letGoOfY(act = false)
                flash(button)
                when (button) {
                    PadButton.A -> leave(current)
                    PadButton.X -> move()
                    else -> leave()
                }
            }
        }
    }

    fun release(button: PadButton) {
        if (button == PadButton.LEFT || button == PadButton.RIGHT) repeating?.cancel()
        if (button == PadButton.Y) letGoOfY(act = true)
    }

    /** A button's release never comes when the window loses the buttons. */
    fun letGoOfAll() {
        repeating?.cancel()
        letGoOfY(act = false)
    }

    private fun flash(button: PadButton) {
        flash?.cancel()
        pressed = button
        flash = scope.launch { delay(FLASH_MS); pressed = null }
    }

    private fun go(by: Int, held: Boolean = false) {
        if (!shown || cards.isEmpty()) return
        val to = (selected + by).coerceIn(0, cards.lastIndex)
        if (to == selected) {
            // One bump against the end, not one for every repeat.
            if (!held) pos.v += by * 3.2f
        } else {
            select(to)
        }
        wake()
    }

    private fun select(index: Int) {
        selected = index.coerceIn(0, max(0, cards.lastIndex))
        pos.target = selected.toFloat()
    }

    /** Goes back to the top screen, or to [card]. */
    fun leave(card: AppCard? = null) {
        if (!shown) return
        closingAfterAction?.cancel()
        closingAfterAction = null
        letGoOfAll()
        shown = false
        zoom.target = 0f
        if (card?.home == true) {
            // Nothing grows back: the row fades away over the home screen.
            hero = null
            actions.leaving()
            actions.home()
            return wake()
        }
        // The app in front never left, so nothing has to start it.
        val start = card?.takeIf { it !== front }
        if (card != null) {
            if (card.screen == Thor.BOTTOM_DISPLAY) { drop = card; card.y.target = 1000f } else front = card
        }
        hero = front
        awaits = start != null && start === hero
        actions.leaving()
        if (start != null) actions.open(start)
        wake()
    }

    /** Lets an action's motion play briefly so the player sees it happen, then closes the screen. */
    private fun leaveAfter(delayMs: Long, dropping: AppCard? = null) {
        closingAfterAction?.cancel()
        closingAfterAction = scope.launch {
            delay(delayMs)
            closingAfterAction = null
            if (!shown) return@launch
            if (dropping != null) {
                drop = dropping
                dropping.y.target = 1000f
            }
            leave()
        }
    }

    private fun move() {
        val card = current ?: return
        val to = if (card.screen == Thor.TOP_DISPLAY) Thor.BOTTOM_DISPLAY else Thor.TOP_DISPLAY
        if (!actions.canMove(to)) return
        card.screen = to
        card.width.target = cardWidthFor(to, card.home)
        if (to == Thor.TOP_DISPLAY) {
            front = card
            if (bottomFront === card) bottomFront = null
        } else {
            bottomFront = card
            if (front === card) front = null
        }
        card.y.v = if (to == Thor.BOTTOM_DISPLAY) 1500f else -1500f
        actions.move(card, to)
        leaveAfter(ACTION_LEAVE_MS, dropping = if (to == Thor.BOTTOM_DISPLAY) card else null)
        wake()
    }

    private fun minimize() {
        val card = current ?: return
        if (card.home || (card !== front && card !== bottomFront)) return
        if (card === front) {
            front = null
            if (hero === card) hero = null
        }
        if (card === bottomFront) bottomFront = null
        card.y.v = 900f
        actions.minimize(card)
        leaveAfter(ACTION_LEAVE_MS)
        wake()
    }

    private fun swap() {
        val top = swappableTop
        val bottom = swappableBottom
        if (top == null && bottom == null) return
        top?.let {
            it.screen = Thor.BOTTOM_DISPLAY
            it.width.target = cardWidthFor(Thor.BOTTOM_DISPLAY, it.home)
            it.y.v = 1500f
        }
        bottom?.let {
            it.screen = Thor.TOP_DISPLAY
            it.width.target = cardWidthFor(Thor.TOP_DISPLAY, it.home)
            it.y.v = -1500f
        }
        front = bottom ?: if (front === top) null else front
        bottomFront = top ?: if (bottomFront === bottom) null else bottomFront
        actions.swap()
        leaveAfter(ACTION_LEAVE_MS)
        wake()
    }

    private fun close(card: AppCard) {
        if (card.home) return
        val at = cards.indexOf(card)
        if (at < 0) return
        cards.remove(card)
        fly(card)
        // The app after it takes its place. Another one that is selected stays so.
        select(if (at < selected) selected - 1 else selected)
        reslot()
        actions.close(listOf(card))
        if (apps == 0) leaveAfter(CLOSE_LEAVE_MS)
        wake()
    }

    /** All of them, the app in front too: hold Y is for starting clean. */
    private fun closeAll() {
        val all = cards.filter { !it.home }
        val from = selected
        cards.removeAll(all)
        all.forEachIndexed { i, card -> fly(card, after = min(abs(i - from), 3) * 45L) }
        select(0)
        reslot()
        actions.close(all)
        leaveAfter(CLOSE_ALL_LEAVE_MS)
        wake()
    }

    private fun fly(card: AppCard, after: Long = 0) {
        if (front === card) front = null
        if (bottomFront === card) bottomFront = null
        if (hero === card) hero = null
        going += card
        if (after == 0L) card.y.target = -1100f
        else scope.launch { delay(after); card.y.target = -1100f; wake() }
    }

    private fun reslot() = cards.forEachIndexed { i, card -> card.slot.target = i.toFloat() }

    private fun holdY() {
        val card = current ?: return
        if (hold != null || card.home && apps == 0) return
        if (!card.home) card.y.target = -22f
        pressed = PadButton.Y
        holding = !card.home && apps > 1
        hold = scope.launch {
            delay(HOLD_MS)
            hold = null
            pressed = null
            holding = false
            if (card.home || apps > 1) closeAll() else close(card)
        }
        wake()
    }

    private fun letGoOfY(act: Boolean) {
        val held = hold ?: return
        held.cancel()
        hold = null
        pressed = null
        holding = false
        cards.forEach { it.y.target = 0f }
        if (act) current?.let { if (it.home) closeAll() else close(it) }
        wake()
    }

    // ---- what Android made of it ----

    /** After a move or a close, what is in front on the top screen can be another app than the row expects. */
    fun frontIs(id: Int) {
        if (shown) front = cards.firstOrNull { it.id == id }
    }

    /** Puts the row right after a request that failed. [now] has a card for every open app, the row's own one where it has it. */
    fun correct(now: List<AppCard>, frontId: Int, bottomFrontId: Int = -1) {
        closingAfterAction?.cancel()
        closingAfterAction = null
        val known = cards.filter { it.home || it in now }
        cards.clear()
        cards += known + now.filter { it !in known }
        going.removeAll { it in now }
        cards.forEach {
            if (it !in known) it.y.target = 0f
            it.width.target = cardWidthFor(it.screen, it.home)
        }
        select(selected)
        reslot()
        frontIs(frontId)
        if (shown) bottomFront = cards.firstOrNull { it.id == bottomFrontId }
        wake()
    }

    // ---- touch, in the stage's own measures ----

    /** [stopped]: the row was still gliding, so the touch only stops it. */
    private class Drag(val x: Float, val y: Float, var at: Long, val from: Float, val card: AppCard?, val stopped: Boolean) {
        var lastX = x
        var lastY = y
        var vx = 0f
        var vy = 0f
        var sideways = false
        var lifted: AppCard? = null
        var started = false
    }

    private var drag: Drag? = null

    fun touch(x: Float, y: Float, at: Long) {
        if (!shown || closingAfterAction?.isActive == true) return
        drag = Drag(x, y, at, pos.x, cardAt(x, y), stopped = abs(pos.x - pos.target) > .08f)
        pos.v = 0f
        wake()
    }

    fun drag(x: Float, y: Float, at: Long) {
        val d = drag ?: return
        val dt = max(1L, at - d.at).toFloat()
        d.vx = mix(d.vx, (x - d.lastX) / dt, .5f)
        d.vy = mix(d.vy, (y - d.lastY) / dt, .5f)
        d.lastX = x; d.lastY = y; d.at = at
        val dx = x - d.x
        val dy = y - d.y
        if (!d.started && hypot(dx, dy) > 18) {
            d.started = true
            d.sideways = abs(dx) > abs(dy)
            if (!d.sideways) d.lifted = d.card
        }
        if (d.sideways) {
            val end = max(0, cards.lastIndex).toFloat()
            var to = d.from - dx / PER_CARD
            if (to < 0) to *= .3f
            if (to > end) to = end + (to - end) * .3f
            pos.x = to
            selected = to.roundToInt().coerceIn(0, max(0, cards.lastIndex))
        }
        // The home app can't be closed, and nothing goes down: those give way a little and come back.
        d.lifted?.let { it.y.x = if (dy < 0 && !it.home) dy else dy * .15f; it.y.v = 0f }
        wake()
    }

    fun lift(cancelled: Boolean = false, at: Long = drag?.at ?: 0) {
        val d = drag ?: return
        drag = null
        // A finger that rested before it let go throws nothing.
        if (at - d.at > RESTED_MS) { d.vx = 0f; d.vy = 0f }
        val lifted = d.lifted
        when {
            cancelled || !shown -> select(selected)
            d.sideways -> {
                pos.v = -d.vx * 1000 / PER_CARD
                select((pos.x + (pos.v * GLIDE_S).coerceIn(-GLIDE_MOST, GLIDE_MOST)).roundToInt())
            }
            lifted != null -> {
                lifted.y.v = d.vy * 1000
                if (lifted.y.x < -190 || lifted.y.x < -40 && d.vy < -.9f) close(lifted)
            }
            d.started -> Unit
            d.stopped -> select(pos.x.roundToInt())
            d.card == null || d.card in cards -> leave(d.card)
        }
        wake()
    }

    private fun cardAt(x: Float, y: Float): AppCard? = cards.sortedByDescending { it.order }.firstOrNull {
        val p = place(it)
        val top = p.y - Stage.CARD_H / 2 * p.scale
        p.alpha > 0 && abs(x - p.x) <= it.width.x / 2 * p.scale && y in top..top + Stage.WITH_NAME * p.scale
    }

    private fun wake() { wake.trySend(Unit) }

    companion object {
        const val HOLD_MS = 600L
        const val REPEAT_AFTER_MS = 340L
        const val REPEAT_MS = 115L
        const val ACTION_LEAVE_MS = 200L
        const val CLOSE_LEAVE_MS = 260L
        const val CLOSE_ALL_LEAVE_MS = 320L
        private const val FLASH_MS = 130L
        private const val PER_CARD = 930f
        private const val RESTED_MS = 60L
        /** From how far below its place the row fades in, and how much smaller. */
        private const val LIFT = 70f
        private const val RISE = 360f
        private const val RISE_SMALLER = .12f
        /** From the bottom of the screen to the bottom of the selected card. */
        private const val APP_WAY = Stage.H - Stage.CARD_Y - Stage.CARD_H / 2
        /** Over the home screen this far up brings the row directly with the finger up to [HOME_PART]. */
        private const val HOME_WAY = 340f
        private const val HOME_PART = .88f
        /** How far a throw goes on: its speed for this long, and at most so many cards. */
        private const val GLIDE_S = .22f
        private const val GLIDE_MOST = 4f
    }
}

internal fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
