package fi.voima.thor.panel.keyboard

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.PathParser
import androidx.core.graphics.ColorUtils
import fi.voima.thor.R
import fi.voima.thor.core.str
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What a controller shows on the keys: the [key] it stands on, and with [signs] the button at each key that has one. */
data class KeyMarks(val key: Key? = null, val signs: Boolean = false)

/**
 * Draws the keyboard and hands its touches on. What stays, what is written over the keys and what a finger covers are three
 * layers, so a press draws only the piece around its key, and nothing is drawn while nothing changes.
 */
@SuppressLint("ViewConstructor")
class KeyboardView(
    context: Context,
    look: KeyboardLook,
    private val typist: Typist,
    private val touches: () -> KeyTouches,
    private val pad: TouchpadGestures,
    /** Only Type's keys, along the lower edge under the app whose field it is for. */
    private val low: Boolean = false,
    /** Kept from one opening to the next, so opening makes nothing that is there already. */
    private val surfaces: KeySurfaces = KeySurfaces(),
) : ViewGroup(context) {
    /** The surfaces are for another look or layout. They follow with the next picture, so what is never shown is never made. */
    private var stale = true

    /** Only colours and letters come from it, so it can change under a finger. */
    var look: KeyboardLook = look
        set(value) {
            if (field !== value) stale = true
            field = value
            enterWord = enterWordNow()
            redraw()
        }

    var place: KeyPlace = KeyPlace.MIDDLE
        set(value) {
            if (field == value) return
            field = value
            refresh()
        }

    /**
     * For a field on the bottom screen: the keys cover the app too, so the typed text shows above them. A password can't show there,
     * so its field stays in sight.
     */
    var coversApp = false
        private set
    private val small: Boolean get() = low && !coversApp
    private val fit: KeyFit get() = if (coversApp && width > 0) KeyFit.overTheApp(height / unit) else place.fit

    var mode: KeyboardMode = if (low) KeyboardMode.TYPE else KeyboardMode.TOUCHPAD
        private set

    /** The modes the player shows, in the bar's order. With one, the bar has only the arrow. */
    var modes: List<KeyboardMode> = KeyboardMode.entries
        set(value) {
            val next = value.ifEmpty { KeyboardMode.entries }
            if (field == next) return
            field = next
            sliding?.cancel()
            selection = slot(mode)
            refresh()
        }

    /** Touchpad has one for each thumb, and both move the pointer. */
    var twoPads = false
        set(value) {
            if (field == value) return
            // What is down belongs to the touchpad it started on.
            if (mode == KeyboardMode.TOUCHPAD) release()
            field = value
            refresh()
        }

    var marks = KeyMarks()
        set(value) {
            if (field == value) return
            if (field.signs != value.signs) redraw()
            field = value
            showStand()
        }

    /** The buttons for [marks], while the controller types. */
    internal var padMark: PadMark? = null
        set(value) {
            if (marks.signs && value != null && field?.buttons != value.buttons) redraw()
            field = value
        }

    /** The keys as they are on the screen now. */
    internal val keys: List<Key> get() = layout.keys

    /** A short tap of the motor as a key of Type goes down. */
    var vibrate = false
    private var selection = slot(mode)
    private var sliding: ValueAnimator? = null
    private val padFingers = HashSet<Int>()
    private var layout = layoutNow(fn = false)
    private var shown = listOf<Any?>()
    private var enterWord: String? = null

    /** What is lit without a finger, as bits. */
    private var lit = 0
    private var line = ""
    private var suggestions = emptyList<String>()

    /** Loaded only when [TypePage.EMOJI] opens, and dropped when the view leaves. */
    private var emojiCatalog: EmojiCatalog? = null
    private val emojiRecents: EmojiRecents by lazy { EmojiRecents(context) }
    var emojiGroup: EmojiGroup = EmojiGroup.SMILEYS
        private set
    private var emojiItems: List<EmojiEntry> = emptyList()
    private var emojiScroll = 0f
    private var emojiScrollPointer = -1
    private var emojiDownY = 0f
    private var emojiStartScroll = 0f
    private var emojiDragging = false
    private var emojiGrid = KeyboardLayouts.emojiGrid(low)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    /** The typed line, and the words, digits or copied text over the bar. */
    private val words = object : View(context) {
        override fun onDraw(canvas: Canvas) = drawWords(canvas)
    }

    /** One for each finger on the keys; most of the time that is one or two. */
    private val fingers = arrayListOf(Finger(), Finger())

    /** The key the controller stands on, drawn only once there is one. */
    private var stand: Finger? = null

    /** There from the start: a view added with the first swipe would draw the keys again. */
    private val trail = SwipeTrail(context)

    /** A letter stays in sight for a moment after a quick tap, or the eye would miss it. */
    private var lingering: Key? = null

    /** Typing it can end Shift, and it stays the letter that was typed. */
    private var lingersUpper = false
    private val stopLingering = Runnable {
        lingering = null
        showFingers()
    }

    init {
        isFocusable = false
        contentDescription = str(R.string.voimathor_keyboard)
        setWillNotDraw(false)
        addView(words)
        fingers.forEach(::addView)
        addView(trail)
    }

    fun show(next: KeyboardMode, animate: Boolean) {
        // The touchpad outlives this view and may still scroll as the last one left it.
        pad.likeAWheel = next == KeyboardMode.GAME
        if (next == mode) return
        mode = next
        sliding?.cancel()
        if (animate && isAttachedToWindow) {
            sliding = ValueAnimator.ofFloat(selection, slot(next)).apply {
                duration = SLIDE_MS
                interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
                addUpdateListener { selection = it.animatedValue as Float; invalidate() }
                start()
            }
        } else {
            selection = slot(next)
        }
        refresh()
    }

    /** Where [m] sits in the bar. */
    private fun slot(m: KeyboardMode): Float = modes.indexOf(m).coerceAtLeast(0).toFloat()

    /** The typed state or a finger changed. Only the layers that show it are drawn again. */
    fun refresh() {
        val fn = mode == KeyboardMode.GAME && touches().fn
        val wasEmoji = shown.getOrNull(1) == TypePage.EMOJI
        val covers = low && place == KeyPlace.FULL && typist.field.takesText && !typist.field.secret
        if (covers != coversApp) {
            coversApp = covers
            requestLayout()
        }
        val now = listOf(
            mode, typist.page, typist.field, typist.paste, typist.letterLayout, typist.languageLabel, fn, modes, fit, coversApp, extras(),
            twoPads,
        )
        if (now != shown) {
            shown = now
            layout = layoutNow(fn)
            stale = true
            enterWord = enterWordNow()
            emojiGrid = if (small) KeyboardLayouts.emojiGrid(low = true) else fit.emojiGrid
            emojiScroll = min(emojiScroll, emojiMaxScroll)
            if (mode == KeyboardMode.TYPE && typist.page == TypePage.EMOJI && !wasEmoji) openEmojis()
            lit = litNow()
            placeLayers()
            redraw()
        } else if (lit != litNow()) {
            lit = litNow()
            redraw()
        }
        if (line != typist.line || suggestions != typist.suggestions) words.invalidate()
        line = typist.line
        suggestions = typist.suggestions
        showFingers()
    }

    private fun redraw() {
        invalidate()
        words.invalidate()
        for (i in fingers.indices) fingers[i].invalidate()
        stand?.invalidate()
    }

    private fun enterWordNow() = enterLabel(typist.field.enter)?.let { look.label(str(it)) }

    private fun extras() = Extras(typist.pcKeys, typist.fn, typist.selecting)

    private fun litNow(): Int {
        val keys = touches()
        var bits = 0
        fun add(on: Boolean) { bits = bits * 2 + if (on) 1 else 0 }
        add(typist.upper)
        add(typist.shift == ShiftState.CAPS)
        add(typist.ctrl)
        add(typist.alt)
        for (i in LATCHED.indices) {
            add(keys.isHeld(LATCHED[i]))
            add(keys.isLocked(LATCHED[i]))
        }
        return bits
    }

    /** On without a finger, or for as long as something else holds it. */
    private fun isOn(act: KeyAct): Boolean = when (act) {
        KeyAct.Shift -> typist.upper
        KeyAct.StickyCtrl -> typist.ctrl
        KeyAct.StickyAlt -> typist.alt
        KeyAct.StickyFn -> typist.fn
        KeyAct.Select -> typist.selecting
        is KeyAct.EmojiGroupTab -> act.group == emojiGroup
        is KeyAct.Modifier, is KeyAct.Mouse -> touches().isHeld(act)
        else -> false
    }

    /** A key that changes the keys can have another one under the finger then. Two labels on each other read as neither. */
    private fun isThere(k: Key): Boolean = k.act is KeyAct.Emoji || k in layout.keys || k in layout.bar

    private fun showFingers() {
        var used = 0
        for (p in touches().pressed) {
            if (p.swipes || isOn(p.key.act) || !isThere(p.key)) continue
            if (used == fingers.size) fingers += Finger().also { addView(it); placeLayers() }
            fingers[used++].show(p.key, p.alternate, p.movesCursor)
        }
        if (used == 0) lingering?.takeIf(::isThere)?.let { fingers[used++].show(it, upper = lingersUpper) } else lingering = null
        while (used < fingers.size) fingers[used++].show(null)
        if (!touches().swiping) trail.clear()
    }

    private fun showStand() {
        // Another place for the keys moves the highlight with its key.
        val key = marks.key?.let { on -> layout.keys.firstOrNull { it == on } ?: layout.keys.firstOrNull { it.act == on.act } }
        if (key == null && stand == null) return
        // Over the words, which would write their own quiet label on it.
        val on = stand ?: Finger(raises = false).also { stand = it; addView(it, indexOfChild(words) + 1); placeLayers() }
        on.show(key)
    }

    private fun openEmojis() {
        val catalog = emojiCatalog ?: EmojiCatalog.load(context).also { emojiCatalog = it }
        val recents = emojiRecents.list()
        emojiGroup = if (recents.isNotEmpty()) EmojiGroup.RECENTS else EmojiGroup.SMILEYS
        emojiItems = catalog.items(emojiGroup, recents)
        emojiScroll = 0f
    }

    fun showEmojiGroup(group: EmojiGroup) {
        val catalog = emojiCatalog ?: EmojiCatalog.load(context).also { emojiCatalog = it }
        emojiGroup = group
        emojiItems = catalog.items(group, emojiRecents.list())
        emojiScroll = 0f
        redraw()
    }

    fun recordEmoji(glyph: String) {
        emojiRecents.record(glyph)
        // Refresh recents when the player isn't currently tapping inside the Recents grid.
        if (emojiGroup != EmojiGroup.RECENTS) return
    }

    private val emojiCellWidth: Float get() = (emojiGrid[2] - emojiGrid[0]) / EMOJI_COLS
    private val emojiCellHeight: Float get() = (emojiGrid[3] - emojiGrid[1]) / EMOJI_VISIBLE_ROWS
    private val emojiMaxScroll: Float
        get() {
            val rows = (emojiItems.size + EMOJI_COLS - 1) / EMOJI_COLS
            return max(0f, rows * emojiCellHeight - (emojiGrid[3] - emojiGrid[1]))
        }

    private fun inEmojiGrid(x: Float, y: Float): Boolean =
        mode == KeyboardMode.TYPE && typist.page == TypePage.EMOJI &&
            x >= emojiGrid[0] && x <= emojiGrid[2] && y >= emojiGrid[1] && y <= emojiGrid[3]

    private fun emojiKeyAt(x: Float, y: Float): Key? {
        val col = ((x - emojiGrid[0]) / emojiCellWidth).toInt().coerceIn(0, EMOJI_COLS - 1)
        val row = ((y - emojiGrid[1] + emojiScroll) / emojiCellHeight).toInt()
        if (row < 0) return null
        val index = row * EMOJI_COLS + col
        val entry = emojiItems.getOrNull(index) ?: return null
        val kx = emojiGrid[0] + col * emojiCellWidth
        val ky = emojiGrid[1] + row * emojiCellHeight - emojiScroll
        return Key(KeyAct.Emoji(entry.glyph), entry.glyph, kx, ky, emojiCellWidth, emojiCellHeight, alternates = entry.skinTones)
    }

    private fun layoutNow(fn: Boolean): KeyboardLayout {
        val hasPaste = typist.paste != null
        val kind = typist.field.kind
        if (small) return KeyboardLayouts.low(typist.page, kind, typist.field.suggest, hasPaste, typist.letterLayout, typist.languageLabel, extras())
        if (mode != KeyboardMode.TYPE) return KeyboardLayouts.of(mode, typist.page, kind, typist.field.suggest, fn, modes = modes, twoPads = twoPads)
        return fit.of(
            KeyboardLayouts.type(typist.page, kind, typist.field.suggest, hasPaste, typist.letterLayout, typist.languageLabel, modes, extras(), signs = !low),
        )
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (!low) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val covers = coversApp && MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED
        setMeasuredDimension(w, if (covers) MeasureSpec.getSize(heightMeasureSpec) else (w * KeyboardLayouts.LOW_HEIGHT / KeyboardLayouts.WIDTH).roundToInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (coversApp) refresh()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = placeLayers()

    private fun placeLayers() {
        words.layout(0, 0, width, ceil(layout.surfaces.minOf { it.y } * unit).toInt())
        val high = ceil((OVER + layout.keys.maxOf { it.h }) * unit).toInt()
        for (i in fingers.indices) fingers[i].place(high)
        stand?.place(high)
        trail.layout(0, 0, width, height)
        showStand()
    }

    private val unit get() = width / KeyboardLayouts.WIDTH

    /** The layers only draw. */
    override fun onInterceptTouchEvent(e: MotionEvent) = true

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val s = unit
        if (s <= 0f || !isEnabled) return true
        val keys = touches()
        keys.lastTime = e.eventTime
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                padMark?.onTouch?.invoke()
                // Moves arrive as the screen reads them instead of once per frame.
                if (e.actionMasked == MotionEvent.ACTION_DOWN) requestUnbufferedDispatch(e)
                val i = e.actionIndex
                val id = e.getPointerId(i)
                val x = e.getX(i) / s
                val y = e.getY(i) / s
                val area = layout.padAt(x, y)
                if (area != null) {
                    padFingers += id
                    pad.down(id, x, y, e.eventTime, area.scroll, area.apart)
                } else if (inEmojiGrid(x, y)) {
                    emojiScrollPointer = id
                    emojiDownY = y
                    emojiStartScroll = emojiScroll
                    emojiDragging = false
                    emojiKeyAt(x, y)?.let { keys.down(id, it, x, e.eventTime); tap() }
                } else if (!coversApp || y >= KeyFit.LINE_BOTTOM) {
                    // The typed text looks like a field, so a tap on it must not type or pick a word.
                    layout.keyAt(x, y)?.let {
                        // Asked first: the key can change the words in the strip.
                        val taps = shouldTap(it)
                        keys.down(id, it, x, e.eventTime, y) { layout.keyAt(x, y) }
                        if (taps) tap()
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> for (i in 0 until e.pointerCount) {
                val id = e.getPointerId(i)
                val x = e.getX(i) / s
                val y = e.getY(i) / s
                if (id in padFingers) {
                    pad.move(id, x, y)
                } else if (id == emojiScrollPointer) {
                    val p = keys.pressOf(id)
                    if (p != null && p.alternate >= 0) {
                        keys.move(id, x, y, layout)
                    } else {
                        if (!emojiDragging && abs(y - emojiDownY) > EMOJI_SCROLL_SLOP) {
                            emojiDragging = true
                            keys.cancelPointer(id)
                        }
                        if (emojiDragging) {
                            val next = (emojiStartScroll + (emojiDownY - y)).coerceIn(0f, emojiMaxScroll)
                            if (next != emojiScroll) {
                                emojiScroll = next
                                invalidate()
                            }
                        }
                    }
                } else {
                    keys.move(id, x, y, layout)
                    if (keys.swiping) trail.follow(keys.path, look.accent)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val id = e.getPointerId(e.actionIndex)
                if (padFingers.remove(id)) {
                    pad.up(id, e.eventTime, cancelled = e.flags and MotionEvent.FLAG_CANCELED != 0)
                } else if (id == emojiScrollPointer) {
                    val wasDragging = emojiDragging
                    emojiScrollPointer = -1
                    emojiDragging = false
                    if (!wasDragging) keys.up(id, e.eventTime)
                } else {
                    keys.pressOf(id)?.takeIf { it.key.act is KeyAct.Text && it.alternate < 0 && !it.swipes }?.let { linger(it.key) }
                    keys.up(id, e.eventTime)
                }
            }
            MotionEvent.ACTION_CANCEL -> release()
        }
        return true
    }

    private var keyTap: KeyTap? = null

    private fun shouldTap(k: Key): Boolean = when (val act = k.act) {
        is KeyAct.Mode, KeyAct.Close -> false
        is KeyAct.Suggestion -> typist.suggestions.getOrNull(act.index) != null
        else -> true
    }

    /** Only in Type: in a game a key is a hotkey, often held, and the motor would shake the aim. */
    private fun tap() {
        if (vibrate && mode == KeyboardMode.TYPE) (keyTap ?: KeyTap(context).also { keyTap = it }).play()
    }

    /** Lets go of everything without typing or clicking. */
    fun release() {
        padFingers.clear()
        emojiScrollPointer = -1
        emojiDragging = false
        pad.cancel()
        touches().cancel()
    }

    private fun linger(key: Key) {
        lingering = key
        lingersUpper = typist.upper
        removeCallbacks(stopLingering)
        postDelayed(stopLingering, LINGER_MS)
    }

    /** What a finger covers of its key, and the letter or the row of signs over it. */
    private inner class Finger(private val raises: Boolean = true) : View(context) {
        private var key: Key? = null
        private var alternate = -1
        private var movesCursor = false
        private var upper = false

        fun show(next: Key?, pick: Int = -1, slides: Boolean = false, upper: Boolean = typist.upper) {
            if (key == next && alternate == pick && movesCursor == slides && this.upper == upper) return
            key = next
            alternate = pick
            movesCursor = slides
            this.upper = upper
            move()
            invalidate()
        }

        fun place(high: Int) {
            layout(0, 0, this@KeyboardView.width, high)
            move()
        }

        private fun move() {
            key?.let { translationY = (it.y - OVER) * unit }
        }

        override fun onDraw(canvas: Canvas) {
            val k = key ?: return
            canvas.scale(unit, unit)
            canvas.translate(0f, OVER - k.y)
            val emoji = k.act is KeyAct.Emoji
            canvas.save()
            if (emoji) canvas.clipRect(emojiGrid[0], emojiGrid[1], emojiGrid[2], emojiGrid[3])
            patch(canvas, k)
            if (movesCursor) {
                icon(canvas, KeyIcon.LEFT, k.centerX - 100f, k.centerY, 44f, look.onLit)
                icon(canvas, KeyIcon.RIGHT, k.centerX + 100f, k.centerY, 44f, look.onLit)
            }
            if (emoji) glyph(canvas, k.label, k.centerX, k.centerY, emojiSize) else label(canvas, k, on = true)
            drawButton(canvas, k, on = true)
            canvas.restore()
            if (raises && mode == KeyboardMode.TYPE && (emoji || k.act is KeyAct.Text)) {
                if (alternate >= 0) alternates(canvas, k, alternate) else raise(canvas, k, emoji, upper)
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(look.background)
        canvas.save()
        canvas.scale(unit, unit)
        if (stale) surfaces.fit(look, layout)
        stale = false
        surfaces.draw(canvas)
        val keys = layout.keys
        for (i in keys.indices) {
            val k = keys[i]
            if (k.role != KeyRole.BAR) drawKey(canvas, k)
        }
        for (i in layout.bar.indices) drawSwitch(canvas, layout.bar[i])
        if (mode == KeyboardMode.TYPE && typist.page == TypePage.EMOJI) drawEmojiGrid(canvas)
        if (mode == KeyboardMode.TOUCHPAD) for (i in layout.pads.indices) layout.pads[i].let {
            if (it.scroll) icon(canvas, KeyIcon.SCROLL, it.x + it.w / 2, it.y + it.h / 2, 50f, ColorUtils.setAlphaComponent(look.text, 0x73))
        }
        canvas.restore()
    }

    /** The middle of the letter or sign on [k], at rest and under a finger. */
    private fun signY(k: Key): Float = if (buttonOf(k) != null) k.centerY - PadSigns.lift(k) else k.centerY

    private fun buttonOf(k: Key): String? = if (marks.signs) padMark?.buttons?.get(k.act) else null

    /** The controller's button for [k], under the key's own sign. */
    private fun drawButton(canvas: Canvas, k: Key, on: Boolean) {
        PadSigns.draw(canvas, buttonOf(k) ?: return, k, look, on)
    }

    private fun drawKey(canvas: Canvas, k: Key) {
        val on = isOn(k.act)
        if (on) patch(canvas, k)
        label(canvas, k, on)
        drawButton(canvas, k, on)
        // The line under a key that stays on until it is tapped again.
        if (k.act == KeyAct.Shift && typist.shift == ShiftState.CAPS || touches().isLocked(k.act)) {
            val under = if (buttonOf(k) != null) PadSigns.end(k) + 4f else 30f
            box(canvas, k.centerX - 18f, k.centerY + under, 36f, 5f, look.onLit, 2.5f)
        }
    }

    /** Closing, switching and emoji: small and quiet, with what shows now in the accent. */
    private fun drawSwitch(canvas: Canvas, k: Key) {
        val on = when (val act = k.act) {
            is KeyAct.Mode -> 1f - min(1f, abs(selection - slot(act.mode)))
            is KeyAct.Page -> if (typist.page == TypePage.EMOJI) 1f else 0f
            else -> 0f
        }
        icon(canvas, k.icon!!, k.centerX, k.centerY, 42f, ColorUtils.blendARGB(look.faint, look.signOnBackground, on))
    }

    private fun patch(canvas: Canvas, k: Key) {
        val h = k.h - if (k.role == KeyRole.SLIM) 12f else 16f
        val color = if (k.role == KeyRole.ENTER) ColorUtils.setAlphaComponent(look.onAccent, 0x38) else look.lit
        box(canvas, k.x + 5f, k.centerY - h / 2, k.w - 10f, h, color, min(PATCH, h / 2))
    }

    private fun label(canvas: Canvas, k: Key, on: Boolean) {
        val act = k.act
        if (act is KeyAct.Suggestion) {
            val word = typist.suggestions.getOrNull(act.index) ?: return
            val first = act.index == 0
            write(canvas, word, k, 38f, if (first) look.bold else look.regular, if (on) look.onLitBackground else if (first) look.onBackground else look.quiet)
            return
        }
        if (act == KeyAct.Paste) return pasteOffer(canvas, k)
        val ink = when {
            k.role == KeyRole.ENTER -> look.onAccent
            k.role == KeyRole.BAR -> if (on) look.onLitBackground else look.quiet
            on -> look.onLit
            k.role == KeyRole.KEY -> look.text
            else -> look.sign
        }
        val word = if (act == KeyAct.Enter) enterWord else null
        val typing = mode == KeyboardMode.TYPE
        when {
            word != null -> write(canvas, word, k, 36f, look.bold, ink)
            k.icon == KeyIcon.SPACE -> icon(canvas, KeyIcon.SPACE, k.centerX, signY(k), 64f, ColorUtils.setAlphaComponent(ink, if (on) 0xFF else 0x73))
            k.icon != null -> icon(canvas, k.icon, k.centerX, signY(k), if (k.role == KeyRole.FUNCTION && typing) 50f else 42f, ink)
            k.role == KeyRole.KEY -> {
                val size = if (!typing) 40f else if (k.label.length > 1) 36f else if (small) 46f else 52f
                write(canvas, if (typing && k.isLetter && typist.upper) k.capital else k.label, k, size, look.regular, ink)
            }
            k.role == KeyRole.BAR && k.label.length == 1 -> write(canvas, k.label, k, 38f, look.regular, ink)
            else -> write(canvas, k.label, k, if (k.role == KeyRole.FUNCTION && typing) 38f else 32f, look.bold, ink)
        }
    }

    private fun drawWords(canvas: Canvas) {
        canvas.scale(unit, unit)
        for (i in layout.keys.indices) layout.keys[i].let { if (it.role == KeyRole.BAR) drawKey(canvas, it) }
        val room = fit.rowsTop - KeyboardLayouts.STRIP_ABOVE
        if (mode == KeyboardMode.TYPE && !small && room > 90f && (coversApp || typist.line.isNotEmpty())) typedLine(canvas, room / 2)
    }

    /** The line in front of the cursor, so the eyes can stay with the keys. */
    private fun typedLine(canvas: Canvas, y: Float) {
        text.typeface = look.regular
        text.textSize = LINE_SIZE
        text.color = look.onBackground
        val left = 60f
        val line = typist.line
        val end = line.takeLast(text.breakText(line, false, KeyboardLayouts.WIDTH - 2 * left - 6f, null))
        val w = text.measureText(end)
        canvas.drawText(end, left + w / 2, y + LINE_SIZE * MIDDLE, text)
        box(canvas, left + w + 5f, y - 28f, 4f, 56f, look.accent, 2f)
    }

    /** The copied text, a tap away. */
    private fun pasteOffer(canvas: Canvas, k: Key) {
        val clip = typist.paste ?: return
        box(canvas, k.x, k.y + 6f, k.w, k.h - 12f, look.tint, k.h / 2 - 6f)
        text.typeface = look.regular
        text.textSize = 34f
        text.color = look.onBackground
        val shown = fitText(clip.preview(), k.w - 118f)
        val w = text.measureText(shown)
        val left = k.centerX - (54f + w) / 2
        canvas.drawText(shown, left + 54f + w / 2, k.centerY + 34f * MIDDLE, text)
        icon(canvas, KeyIcon.PASTE, left + 20f, k.centerY, 40f, look.onBackground)
    }

    private fun drawEmojiGrid(canvas: Canvas) {
        val gx = emojiGrid[0]
        val gy = emojiGrid[1]
        val gw = emojiGrid[2] - gx
        val gh = emojiGrid[3] - gy
        if (emojiItems.isEmpty()) {
            icon(canvas, KeyIcon.EMOJI_RECENT, gx + gw / 2, gy + gh / 2, 72f, look.sign)
            return
        }
        val cw = emojiCellWidth
        val ch = emojiCellHeight
        val firstRow = max(0, (emojiScroll / ch).toInt())
        val lastRow = min((emojiItems.size - 1) / EMOJI_COLS, ((emojiScroll + gh) / ch).toInt())
        canvas.save()
        canvas.clipRect(gx, gy + 4f, gx + gw, gy + gh)
        for (r in firstRow..lastRow) for (c in 0 until EMOJI_COLS) {
            val entry = emojiItems.getOrNull(r * EMOJI_COLS + c) ?: break
            glyph(canvas, entry.glyph, gx + (c + 0.5f) * cw, gy + (r + 0.5f) * ch - emojiScroll, emojiSize)
        }
        val maxS = emojiMaxScroll
        if (maxS > 0f) {
            val trackH = gh - 64f
            val thumbH = max(48f, trackH * gh / (maxS + gh))
            box(canvas, gx + gw - 12f, gy + 48f + (trackH - thumbH) * (emojiScroll / maxS), 5f, thumbH, ColorUtils.setAlphaComponent(look.sign, 0x80), 2.5f)
        }
        canvas.restore()
    }

    private val emojiSize get() = if (small) 44f else 60f

    private fun glyph(canvas: Canvas, what: String, x: Float, y: Float, size: Float) {
        text.typeface = Typeface.DEFAULT
        text.textSize = size
        text.color = look.text
        canvas.drawText(what, x, y + size * 0.36f, text)
    }

    /** The letter over the finger that covers it, and small beside it the sign a hold gives. */
    private fun raise(canvas: Canvas, k: Key, emoji: Boolean, upper: Boolean) {
        val x = k.centerX.coerceIn(62f, KeyboardLayouts.WIDTH - 62f)
        val y = max(k.y - 48f, 56f)
        canvas.drawBitmap(surfaces.raised, x - KeySurfaces.RAISED_W / 2f, y - KeySurfaces.RAISED_H / 2f, null)
        if (emoji) return glyph(canvas, k.label, x, y, 66f)
        val hint = layout.hint(k)
        write(canvas, if (upper) k.capital else k.label, if (hint != null) x - 6f else x, y, 92f, 72f, look.regular, look.onPopup)
        if (hint != null) write(canvas, hint, x + 38f, y - 32f, 30f, 24f, look.bold, look.hint)
    }

    private fun alternates(canvas: Canvas, k: Key, picked: Int) {
        val emoji = k.act is KeyAct.Emoji
        val cell = KeyTouches.ALTERNATE_WIDTH
        val left = KeyTouches.alternatesLeft(k)
        val h = if (small) 104f else 124f
        val y = max(k.y - h - 10f, 4f)
        val w = k.alternates.size * cell + 16f
        surfaces.drawRaised(canvas, left - 8f, y, w, h)
        for (i in k.alternates.indices) {
            val a = k.alternates[i]
            val on = i == picked
            if (on) box(canvas, left + i * cell + 2f, y + 10f, cell - 4f, h - 20f, look.accent, 28f)
            val x = left + (i + 0.5f) * cell
            if (emoji) glyph(canvas, a, x, y + h / 2, 62f)
            else write(canvas, if (typist.upper) a.uppercase() else a, x, y + h / 2, cell - 16f, 56f, look.regular, if (on) look.onAccent else look.onPopup)
        }
    }

    private fun box(canvas: Canvas, x: Float, y: Float, w: Float, h: Float, color: Int, r: Float) {
        fill.color = color
        canvas.drawRoundRect(x, y, x + w, y + h, r, r, fill)
    }

    private fun fitText(s: String, maxWidth: Float): String {
        if (text.measureText(s) <= maxWidth) return s
        val fits = text.breakText(s, true, maxWidth - text.measureText("…"), null)
        return s.substring(0, fits).trimEnd() + "…"
    }

    private fun write(canvas: Canvas, what: String, k: Key, size: Float, face: Typeface, color: Int) =
        write(canvas, what, k.centerX, signY(k), k.w - 16f, size, face, color)

    /** [what] around ([x], [y]), smaller only where [room] is too narrow for it. */
    private fun write(canvas: Canvas, what: String, x: Float, y: Float, room: Float, size: Float, face: Typeface, color: Int) {
        text.typeface = face
        text.textSize = size
        val w = if (what.length > 1) text.measureText(what) else 0f
        if (w > room) text.textSize = size * room / w
        text.color = color
        canvas.drawText(what, x, y + text.textSize * MIDDLE, text)
    }

    private fun icon(canvas: Canvas, icon: KeyIcon, cx: Float, cy: Float, size: Float, color: Int) {
        canvas.save()
        canvas.translate(cx - size / 2, cy - size / 2)
        canvas.scale(size / 24f, size / 24f)
        stroke.color = color
        stroke.strokeWidth = 1.9f
        val art = ICONS.getValue(icon)
        canvas.drawPath(art.line, stroke)
        art.solid?.let { fill.color = color; canvas.drawPath(it, fill) }
        canvas.restore()
    }

    internal class Art(line: String, solid: String? = null) {
        val line: Path = parse(line)
        val solid: Path? = solid?.let(::parse)
        private fun parse(d: String) = PathParser().parsePathString(d).toPath().asAndroidPath()
    }

    companion object {
        const val SLIDE_MS = 220L
        private const val LINGER_MS = 70L
        private const val EMOJI_COLS = 8
        private const val EMOJI_VISIBLE_ROWS = 4
        private const val EMOJI_SCROLL_SLOP = 18f

        /** How far over its key a letter over a finger, or a row of signs, reaches. */
        private const val OVER = 172f
        private const val PATCH = KeySurfaces.PATCH
        private const val LINE_SIZE = 46f

        /** From the middle of a letter to its baseline, as a part of its size. */
        private const val MIDDLE = 0.33f

        /** What Game keeps down for the next key or click. */
        private val LATCHED = listOf(
            KeyAct.Modifier(Scan.SHIFT), KeyAct.Modifier(Scan.CTRL), KeyAct.Modifier(Scan.ALT), KeyAct.Modifier(Scan.FN), KeyAct.Mouse(0), KeyAct.Mouse(1),
        )

        @StringRes internal fun title(mode: KeyboardMode): Int = when (mode) {
            KeyboardMode.TYPE -> R.string.keyboard_type
            KeyboardMode.GAME -> R.string.keyboard_game
            KeyboardMode.TOUCHPAD -> R.string.keyboard_touchpad
        }

        @StringRes private fun enterLabel(action: EnterAction): Int? = when (action) {
            EnterAction.NEW_LINE -> null
            EnterAction.GO -> R.string.enter_go
            EnterAction.SEARCH -> R.string.enter_search
            EnterAction.SEND -> R.string.enter_send
            EnterAction.NEXT -> R.string.enter_next
            EnterAction.DONE -> R.string.enter_done
            EnterAction.PREVIOUS -> R.string.enter_previous
        }

        private const val MOUSE = "M6 10a6 6 0 0 1 12 0v4a6 6 0 0 1-12 0ZM12 4v6M6 10h12"

        /** Drawn in a 24-unit box. */
        internal val ICONS: Map<KeyIcon, Art> by lazy {
            mapOf(
                KeyIcon.KEYBOARD to Art(
                    "M5 6h14a2.5 2.5 0 0 1 2.5 2.5v7.5a2.5 2.5 0 0 1-2.5 2.5H5a2.5 2.5 0 0 1-2.5-2.5V8.5A2.5 2.5 0 0 1 5 6Z" +
                        "M6.5 10h.01M10.2 10h.01M13.8 10h.01M17.5 10h.01M8 14.5h8",
                ),
                KeyIcon.GAME to Art(
                    "M7.5 7h9a5 5 0 0 1 4.9 4l.9 4.5a2.3 2.3 0 0 1-4 1.9L16.5 15h-9l-1.8 2.4a2.3 2.3 0 0 1-4-1.9l.9-4.5a5 5 0 0 1 4.9-4Z" +
                        "M8.5 9.5v3M7 11h3M15.5 11h.01",
                ),
                KeyIcon.TOUCHPAD to Art(
                    "M8.2 11V5.6a1.7 1.7 0 0 1 3.4 0V11m0-1.4a1.7 1.7 0 0 1 3.3.4v1.4a1.7 1.7 0 0 1 3.3.6v3.4c0 3.6-2 5.6-5.2 5.6-3 0-4.2-1.4-5.4-3.6" +
                        "l-2.2-4c-.9-1.7 1.3-3 2.5-1.5l.3.4",
                ),
                KeyIcon.CLOSE to Art("M5 9l7 7 7-7"),
                KeyIcon.SHIFT to Art("M12 4L4.5 12H8.5v7h7v-7h4Z"),
                KeyIcon.BACKSPACE to Art("M9 5.5h10a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H9L3 12ZM12 9.5l4.5 5M16.5 9.5L12 14.5"),
                KeyIcon.ENTER to Art("M19.5 6v4.5a3 3 0 0 1-3 3h-12M8.5 9.5l-4 4 4 4"),
                KeyIcon.SCROLL to Art("M8 8.5l4-4 4 4M8 15.5l4 4 4-4"),
                KeyIcon.LEFT to Art("M19 12H5m5-5l-5 5 5 5"),
                KeyIcon.RIGHT to Art("M5 12h14m-5-5l5 5-5 5"),
                KeyIcon.UP to Art("M12 19V5m-5 5l5-5 5 5"),
                KeyIcon.DOWN to Art("M12 5v14m-5-5l5 5 5-5"),
                KeyIcon.LEFT_CLICK to Art(MOUSE, "M6 10a6 6 0 0 1 6-6v6Z"),
                KeyIcon.RIGHT_CLICK to Art(MOUSE, "M18 10a6 6 0 0 0-6-6v6Z"),
                KeyIcon.PASTE to Art(
                    "M9 4.5h6a1.5 1.5 0 0 1 1.5 1.5v1.5h-9V6A1.5 1.5 0 0 1 9 4.5Z" +
                        "M7.5 6H6a2 2 0 0 0-2 2v11a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-1.5",
                ),
                KeyIcon.DISMISS to Art("M7 7l10 10M17 7L7 17"),
                KeyIcon.COPY to Art("M10.5 8.5h7a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2h-7a2 2 0 0 1-2-2v-7a2 2 0 0 1 2-2ZM5.5 15.5a1 1 0 0 1-1-1v-8a2 2 0 0 1 2-2h8a1 1 0 0 1 1 1"),
                KeyIcon.SELECT to Art("M4.5 5h3M6 5v14M4.5 19h3M16.5 5h3M18 5v14M16.5 19h3M9.8 12h4.4"),
                KeyIcon.SPACE to Art("M3.5 10v4h17v-4"),
                KeyIcon.EMOJI to Art("M12 20a8 8 0 1 1 0-16a8 8 0 0 1 0 16ZM9 10h.01M15 10h.01M8.8 14.2a4 4 0 0 0 6.4 0"),
                KeyIcon.EMOJI_RECENT to Art("M12 20a8 8 0 1 1 0-16a8 8 0 0 1 0 16ZM12 7.5V12l3 2"),
                KeyIcon.EMOJI_SMILEYS to Art("M12 20a8 8 0 1 1 0-16a8 8 0 0 1 0 16ZM9 10h.01M15 10h.01M8.8 14.2a4 4 0 0 0 6.4 0"),
                KeyIcon.EMOJI_PEOPLE to Art("M12 11a3.5 3.5 0 1 1 0-7a3.5 3.5 0 0 1 0 7ZM5.5 19.5a6.5 6.5 0 0 1 13 0"),
                KeyIcon.EMOJI_NATURE to Art("M6 18C6 10 12 5 19 5c0 7-5 13-13 13ZM6 18l6-6"),
                KeyIcon.EMOJI_FOOD to Art("M5.5 9h10v6a4 4 0 0 1-4 4h-2a4 4 0 0 1-4-4V9ZM15.5 10.5h2a2 2 0 0 1 0 4h-2M8 5.5v1.5M12 5.5v1.5"),
                KeyIcon.EMOJI_ACTIVITY to Art("M12 20a8 8 0 1 1 0-16a8 8 0 0 1 0 16ZM6.5 6.5c3.5 3 3.5 8 0 11M17.5 6.5c-3.5 3-3.5 8 0 11M4 12h16"),
                KeyIcon.EMOJI_OBJECTS to Art("M12 20l-6.8-6.4a4.4 4.4 0 0 1 6.2-6.2L12 8l.6-.6a4.4 4.4 0 0 1 6.2 6.2Z"),
            )
        }
    }
}
