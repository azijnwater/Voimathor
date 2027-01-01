package fi.voima.thor.panel.keyboard

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.panel.theme.PanelFont
import fi.voima.thor.panel.theme.PanelPalette
import fi.voima.thor.panel.theme.PanelStyle
import fi.voima.thor.panel.theme.PanelThemes
import fi.voima.thor.panel.theme.ThorMetrics
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The panel's theme, style and font, as the keyboard draws them. */
class KeyboardLook(context: Context, palette: PanelPalette, private val style: PanelStyle, font: PanelFont) {
    private val ground = palette.primaryBackground.copy(alpha = 1f)
    private val card = palette.panelBackground.copy(alpha = 1f)

    /** The panel's card outline, in the themes whose cards need one to show. */
    val border: Int? = palette.cardBorder?.toArgb()

    // A key is a tile's circle in a dark theme and a card in a light one. Tiles sit on cards and keys on the bare
    // background, where some themes' circles vanish.
    private val keyColor = if (palette.isDark) edge(palette.fifth, palette.primary, listOf(ground)) else maxOf(card, palette.fifth, compareBy { it.luminance() })
    private val functionColor = edge(
        if (palette.isDark) card else minOf(palette.fourth, palette.panelBackgroundSelected, compareBy { it.luminance() }),
        palette.primary, listOf(ground),
    )
    private val popupColor = edge(palette.panelBackgroundSelected, palette.primary, listOf(keyColor, ground))

    val background = ground.toArgb()
    /** The bar and the touchpad: cards. */
    val surface = card.toArgb()
    val key = keyColor.toArgb()
    val function = functionColor.toArgb()
    val popup = popupColor.toArgb()
    val text = PanelThemes.readableText(palette.primary, keyColor).toArgb()
    val onSurface = PanelThemes.readableText(palette.primary, card).toArgb()
    val onFunction = PanelThemes.readableText(palette.primary, functionColor).toArgb()
    val onPopup = PanelThemes.readableText(palette.primary, popupColor).toArgb()
    val onBackground = palette.onBackground().primary.toArgb()
    val hint = PanelThemes.mutedText(ComposeColor(text), keyColor).toArgb()
    val accent = palette.accent.copy(alpha = 1f).toArgb()
    val onAccent = palette.onAccent.copy(alpha = 1f).toArgb()
    val regular: Typeface = font.resolve(style).typeface(context, 500)
    val bold: Typeface = font.resolve(style).typeface(context, 700)
    fun label(text: String) = style.label(text)

    /** [color], eased toward [ink] only as far as its edge needs to show on [on]. An outline shows it already. */
    private fun edge(color: ComposeColor, ink: ComposeColor, on: List<ComposeColor>): ComposeColor {
        val opaque = color.copy(alpha = 1f)
        if (border != null) return opaque
        return (0..20).map { lerp(opaque, ink, it * 0.02f) }.firstOrNull { c -> on.all { PanelThemes.contrast(c, it) >= MIN_EDGE } } ?: opaque
    }

    private companion object {
        /** What the panel's own cards have on their background in its dark themes. */
        const val MIN_EDGE = 1.12f
    }
}

/**
 * Draws the keyboard and hands its touches on. One plain view: a key shows pressed in the next frame, with nothing to
 * lay out or compose, and nothing is drawn while nothing changes.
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
) : View(context) {
    /** Only colours and letters come from it, so it can change under a finger. */
    var look: KeyboardLook = look
        set(value) {
            field = value
            invalidate()
        }

    var typeLayout: TypeLayout
        get() = typist.typingLayout
        set(value) {
            typist.useLayout(value.resolve(context))
            refresh()
        }

    var mode: KeyboardMode = if (low) KeyboardMode.TYPE else KeyboardMode.TOUCHPAD
        private set
    private var selection = mode.ordinal.toFloat()
    private var sliding: ValueAnimator? = null
    private val padFingers = HashSet<Int>()
    private var layout = layoutNow(fn = false)
    private var shown = listOf<Any>()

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
    private val emojiGrid = KeyboardLayouts.emojiGrid(low)

    private val rect = RectF()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = BORDER }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.9f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    /** A letter stays in sight for a moment after a quick tap, or the eye would miss it. */
    private var lingering: Key? = null
    private var lingerUntil = 0L

    private val previewHeight = if (low) 112f else 156f

    init {
        isFocusable = false
        contentDescription = str(R.string.voimathor_keyboard)
    }

    fun show(next: KeyboardMode, animate: Boolean) {
        // The touchpad outlives this view and may still scroll as the last one left it.
        pad.likeAWheel = next == KeyboardMode.GAME
        if (next == mode) return
        mode = next
        sliding?.cancel()
        if (animate && isAttachedToWindow) {
            sliding = ValueAnimator.ofFloat(selection, next.ordinal.toFloat()).apply {
                duration = SLIDE_MS
                interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
                addUpdateListener { selection = it.animatedValue as Float; invalidate() }
                start()
            }
        } else {
            selection = next.ordinal.toFloat()
        }
        refresh()
    }

    fun refresh() {
        val fn = mode == KeyboardMode.GAME && touches().fn
        val hasPaste = typist.paste != null
        val wasEmoji = shown.getOrNull(1) == TypePage.EMOJI
        val now = listOf(mode, typist.page, typist.field.kind, typist.field.suggest, hasPaste, typist.letterLayout, typist.typingLayout, fn)
        if (now != shown) {
            shown = now
            layout = layoutNow(fn)
            if (mode == KeyboardMode.TYPE && typist.page == TypePage.EMOJI && !wasEmoji) openEmojis()
        }
        invalidate()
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
        invalidate()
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
        return if (low) KeyboardLayouts.low(typist.page, typist.field.kind, typist.field.suggest, hasPaste, typist.letterLayout)
        else KeyboardLayouts.of(mode, typist.page, typist.field.kind, typist.field.suggest, fn, hasPaste, typist.letterLayout)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (!low) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (w * KeyboardLayouts.LOW_HEIGHT / KeyboardLayouts.WIDTH).roundToInt())
    }

    private val unit get() = width / KeyboardLayouts.WIDTH

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val s = unit
        if (s <= 0f) return true
        val keys = touches()
        keys.lastTime = e.eventTime
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                // Moves arrive as the screen reads them instead of once per frame.
                if (e.actionMasked == MotionEvent.ACTION_DOWN) requestUnbufferedDispatch(e)
                val i = e.actionIndex
                val id = e.getPointerId(i)
                val x = e.getX(i) / s
                val y = e.getY(i) / s
                val area = if (low || y < KeyboardLayouts.BAR_BOTTOM) null else layout.padAt(x, y)
                if (area != null) {
                    padFingers += id
                    pad.down(id, x, y, e.eventTime, area.scroll)
                } else if (inEmojiGrid(x, y)) {
                    emojiScrollPointer = id
                    emojiDownY = y
                    emojiStartScroll = emojiScroll
                    emojiDragging = false
                    emojiKeyAt(x, y)?.let { keys.down(id, it, x, e.eventTime) }
                } else {
                    layout.keyAt(x, y)?.let { keys.down(id, it, x, e.eventTime) { layout.keyAt(x, y) } }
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
                        if (!emojiDragging && kotlin.math.abs(y - emojiDownY) > EMOJI_SCROLL_SLOP) {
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
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val id = e.getPointerId(e.actionIndex)
                if (padFingers.remove(id)) {
                    pad.up(id, e.eventTime)
                } else if (id == emojiScrollPointer) {
                    val wasDragging = emojiDragging
                    emojiScrollPointer = -1
                    emojiDragging = false
                    if (!wasDragging) keys.up(id, e.eventTime)
                } else {
                    keys.pressOf(id)?.takeIf { it.key.act is KeyAct.Text && it.alternate < 0 }?.let { linger(it.key) }
                    keys.up(id, e.eventTime)
                }
            }
            MotionEvent.ACTION_CANCEL -> release()
        }
        return true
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
        lingerUntil = android.os.SystemClock.uptimeMillis() + LINGER_MS
        postInvalidateDelayed(LINGER_MS + 1)
    }

    override fun onDraw(canvas: Canvas) {
        val s = unit
        canvas.drawColor(look.background)
        canvas.save()
        canvas.scale(s, s)
        if (!low) drawBar(canvas)
        for (p in layout.pads) box(canvas, p.x, p.y, p.w, p.h, look.surface, CARD_RADIUS, outlined = true)
        val keys = touches()
        for (k in layout.keys) drawKey(canvas, k, keys)
        if (mode == KeyboardMode.TYPE && typist.page == TypePage.EMOJI) drawEmojiGrid(canvas, keys)
        if (mode == KeyboardMode.TYPE) drawAboveThumbs(canvas, keys)
        canvas.restore()
    }

    private fun drawEmojiGrid(canvas: Canvas, keys: KeyTouches) {
        val gx = emojiGrid[0]
        val gy = emojiGrid[1]
        val gw = emojiGrid[2] - gx
        val gh = emojiGrid[3] - gy
        box(canvas, gx, gy, gw, gh, look.surface, CARD_RADIUS, outlined = true)
        if (emojiItems.isEmpty()) {
            icon(canvas, KeyIcon.EMOJI_RECENT, gx + gw / 2, gy + gh / 2, 72f, look.hint)
            return
        }
        val cw = emojiCellWidth
        val ch = emojiCellHeight
        val firstRow = max(0, (emojiScroll / ch).toInt())
        val lastRow = min((emojiItems.size - 1) / EMOJI_COLS, ((emojiScroll + gh) / ch).toInt())
        val pressed = keys.pressed.mapNotNull { (it.key.act as? KeyAct.Emoji)?.glyph }.toSet()
        canvas.save()
        canvas.clipRect(gx + 4f, gy + 4f, gx + gw - 4f, gy + gh - 4f)
        text.typeface = Typeface.DEFAULT
        text.textSize = if (low) 44f else 62f
        text.color = look.onSurface
        for (r in firstRow..lastRow) {
            val cy = gy + r * ch - emojiScroll
            for (c in 0 until EMOJI_COLS) {
                val entry = emojiItems.getOrNull(r * EMOJI_COLS + c) ?: break
                val cx = gx + c * cw
                if (entry.glyph in pressed) box(canvas, cx + 8f, cy + 6f, cw - 16f, ch - 12f, look.accent, KEY_RADIUS)
                canvas.drawText(entry.glyph, cx + cw / 2, cy + ch / 2 + text.textSize * 0.36f, text)
            }
        }
        val maxS = emojiMaxScroll
        if (maxS > 0f) {
            val trackH = gh - 32f
            val totalH = ((emojiItems.size + EMOJI_COLS - 1) / EMOJI_COLS) * ch
            val thumbH = max(48f, trackH * gh / totalH)
            val thumbY = gy + 16f + (trackH - thumbH) * (emojiScroll / maxS)
            box(canvas, gx + gw - 14f, thumbY, 6f, thumbH, look.hint, 3f)
        }
        canvas.restore()
    }

    private fun drawBar(canvas: Canvas) {
        val first = layout.bar.first()
        val close = layout.bar.last()
        val pressed = touches().pressed
        val r = first.h / 2
        box(canvas, first.x, first.y, first.w * 3, first.h, look.surface, r, outlined = true)
        box(canvas, first.x + selection * first.w + 6, first.y + 6, first.w - 12, first.h - 12, look.accent, r - 6)
        for (k in layout.bar) {
            if (k === close) {
                box(canvas, k.x, k.y, k.w, k.h, if (pressed.any { it.key == k }) look.accent else look.surface, r, outlined = pressed.none { it.key == k })
                icon(canvas, KeyIcon.CLOSE, k.centerX, k.y + r, 52f, if (pressed.any { it.key == k }) look.onAccent else look.onSurface)
                continue
            }
            val m = (k.act as KeyAct.Mode).mode
            val on = 1f - min(1f, kotlin.math.abs(selection - m.ordinal))
            val color = blend(look.onSurface, look.onAccent, on)
            val label = look.label(str(title(m)))
            text.typeface = look.bold
            text.textSize = 32f
            val w = text.measureText(label)
            val left = k.centerX - (w + 56f) / 2
            icon(canvas, k.icon!!, left + 22f, k.y + r, 46f, color)
            text.color = color
            canvas.drawText(label, left + 56f + w / 2, k.y + r + 11f, text)
        }
    }

    private fun drawKey(canvas: Canvas, k: Key, keys: KeyTouches) {
        val down = keys.pressed.any { it.key == k } || keys.isHeld(k.act)
        if (k.act is KeyAct.Suggestion) {
            val word = typist.suggestions.getOrNull(k.act.index) ?: return
            if (down) box(canvas, k.x, k.y, k.w, k.h, look.surface)
            label(canvas, word, k, 36f, if (down) look.onSurface else look.onBackground, look.regular)
            return
        }
        if (k.act == KeyAct.Paste) {
            val clip = typist.paste ?: return
            val r = k.h / 2
            box(canvas, k.x, k.y, k.w, k.h, if (down) look.accent else look.surface, r, outlined = !down)
            val ink = if (down) look.onAccent else look.onSurface
            val iconSize = min(40f, k.h * 0.56f)
            text.typeface = look.regular
            text.textSize = min(34f, k.h * 0.52f)
            val gap = 14f
            val pad = 32f
            val shown = fitText(clip.preview(), max(0f, k.w - pad * 2 - iconSize - gap))
            val w = text.measureText(shown)
            val left = k.centerX - (iconSize + gap + w) / 2
            icon(canvas, KeyIcon.PASTE, left + iconSize / 2, k.y + k.h / 2, iconSize, ink)
            text.color = ink
            canvas.drawText(shown, left + iconSize + gap + w / 2, k.y + k.h / 2 + text.textSize * 0.35f, text)
            return
        }
        if (k.act == KeyAct.DismissPaste) {
            val r = k.h / 2
            box(canvas, k.x, k.y, k.w, k.h, if (down) look.accent else look.surface, r, outlined = !down)
            val ink = if (down) look.onAccent else look.onSurface
            icon(canvas, KeyIcon.DISMISS, k.centerX, k.y + k.h / 2, min(36f, k.h * 0.5f), ink)
            return
        }
        val active = when (k.act) {
            KeyAct.Shift -> typist.upper
            KeyAct.StickyCtrl -> typist.ctrl
            is KeyAct.EmojiGroupTab -> k.act.group == emojiGroup
            else -> false
        }
        val lit = down || active || k.role == KeyRole.ENTER
        val color = when {
            lit -> look.accent
            k.role == KeyRole.FUNCTION -> look.function
            else -> look.key
        }
        box(canvas, k.x, k.y, k.w, k.h, color, outlined = !lit)
        val ink = if (lit) look.onAccent else if (k.role == KeyRole.FUNCTION) look.onFunction else look.text
        if (k.act == KeyAct.Space && mode == KeyboardMode.TYPE && keys.pressed.any { it.key == k && it.movesCursor }) {
            icon(canvas, KeyIcon.LEFT, k.centerX - 70f, k.y + k.h / 2, 48f, ink)
            icon(canvas, KeyIcon.RIGHT, k.centerX + 70f, k.y + k.h / 2, 48f, ink)
            return
        }
        val action = if (k.act == KeyAct.Enter) enterLabel(typist.field.enter) else null
        when {
            action != null -> label(canvas, look.label(str(action)), k, 34f, ink, look.bold)
            k.icon != null -> icon(canvas, k.icon, k.centerX, k.y + k.h / 2, min(54f, k.h * 0.62f), ink)
            k.label.isNotEmpty() -> {
                val big = k.role == KeyRole.KEY
                val shownText = when {
                    k.act == KeyAct.SwitchLayout -> typist.typingLayout.switchLabel
                    k.isLetter && mode == KeyboardMode.TYPE && typist.upper -> k.label.uppercase()
                    else -> k.label
                }
                val size = if (!big) 32f else if (k.isLetter && mode == KeyboardMode.TYPE) 58f else if (mode == KeyboardMode.GAME) 40f else 48f
                label(canvas, shownText, k, size, ink, if (big) look.regular else look.bold)
            }
        }
        // The line under a key that stays on until it is tapped again.
        if (k.act == KeyAct.Shift && typist.shift == ShiftState.CAPS) box(canvas, k.centerX - 20f, k.bottom - 40f, 40f, 6f, ink, 3f)
        if (keys.isLocked(k.act)) box(canvas, k.centerX - 20f, k.bottom - 17f, 40f, 6f, ink, 3f)
        val digit = layout.hint(k)
        if (digit != null) {
            text.typeface = look.bold
            text.textSize = 26f
            text.color = if (lit) ink else look.hint
            canvas.drawText(digit, k.right - 22f, k.y + 34f, text)
        }
    }

    private fun drawAboveThumbs(canvas: Canvas, keys: KeyTouches) {
        var any = false
        for (p in keys.pressed) {
            val what = when (val act = p.key.act) {
                is KeyAct.Text -> act.text
                is KeyAct.Emoji -> act.glyph
                else -> continue
            }
            if (p.alternate >= 0) drawAlternates(canvas, p) else drawPreview(canvas, p.key, what, isEmoji = p.key.act is KeyAct.Emoji)
            any = true
        }
        val last = lingering ?: return
        if (any || android.os.SystemClock.uptimeMillis() >= lingerUntil) lingering = null
        else drawPreview(canvas, last, (last.act as KeyAct.Text).text)
    }

    private fun drawPreview(canvas: Canvas, k: Key, what: String, isEmoji: Boolean = false) {
        val w = max(k.w + 34f, 146f)
        val x = (k.centerX - w / 2).coerceIn(4f, KeyboardLayouts.WIDTH - 4f - w)
        val y = max(k.y - previewHeight - 10f, 4f)
        box(canvas, x, y, w, previewHeight, look.accent, POPUP_RADIUS)
        text.typeface = if (isEmoji) Typeface.DEFAULT else look.bold
        text.textSize = if (isEmoji) (if (low) 64f else 82f) else if (what.length > 1) 48f else if (low) 72f else 92f
        text.color = look.onAccent
        val shownText = if (!isEmoji && typist.upper) what.uppercase() else what
        canvas.drawText(shownText, x + w / 2, y + previewHeight / 2 + text.textSize * 0.35f, text)
    }

    private fun drawAlternates(canvas: Canvas, p: KeyTouches.Press) {
        val k = p.key
        val isEmoji = k.act is KeyAct.Emoji
        val cell = KeyTouches.ALTERNATE_WIDTH
        val left = KeyTouches.alternatesLeft(k)
        val y = max(k.y - previewHeight - 10f, 4f)
        box(canvas, left - 8f, y, k.alternates.size * cell + 16f, previewHeight, look.popup, POPUP_RADIUS, outlined = true)
        k.alternates.forEachIndexed { i, a ->
            val on = i == p.alternate
            if (on) box(canvas, left + i * cell + 2f, y + 10f, cell - 4f, previewHeight - 20f, look.accent, 26f)
            text.typeface = if (isEmoji) Typeface.DEFAULT else look.bold
            text.textSize = if (isEmoji) 62f else if (a.length > 1) 36f else 64f
            text.color = if (on) look.onAccent else look.onPopup
            canvas.drawText(if (!isEmoji && typist.upper) a.uppercase() else a, left + (i + 0.5f) * cell, y + previewHeight / 2 + text.textSize * 0.35f, text)
        }
    }

    private fun box(canvas: Canvas, x: Float, y: Float, w: Float, h: Float, color: Int, r: Float = KEY_RADIUS, outlined: Boolean = false) {
        fill.color = color
        rect.set(x, y, x + w, y + h)
        canvas.drawRoundRect(rect, r, r, fill)
        val border = look.border?.takeIf { outlined } ?: return
        outline.color = border
        rect.inset(BORDER / 2, BORDER / 2)
        canvas.drawRoundRect(rect, r - BORDER / 2, r - BORDER / 2, outline)
    }

    private fun fitText(s: String, maxWidth: Float): String {
        if (text.measureText(s) <= maxWidth) return s
        val ellipsis = "…"
        val budget = maxWidth - text.measureText(ellipsis)
        if (budget <= 0f) return ellipsis
        var lo = 0
        var hi = s.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (text.measureText(s, 0, mid) <= budget) lo = mid else hi = mid - 1
        }
        return s.substring(0, lo).trimEnd() + ellipsis
    }

    private fun label(canvas: Canvas, what: String, k: Key, size: Float, color: Int, face: Typeface) {
        text.typeface = face
        text.textSize = size
        val room = k.w - 16f
        val w = text.measureText(what)
        if (w > room) text.textSize = size * room / w
        text.color = color
        canvas.drawText(what, k.centerX, k.y + k.h / 2 + text.textSize * 0.35f, text)
    }

    private fun icon(canvas: Canvas, icon: KeyIcon, cx: Float, cy: Float, size: Float, color: Int) {
        val scale = size / 24f
        canvas.save()
        canvas.translate(cx - size / 2, cy - size / 2)
        canvas.scale(scale, scale)
        stroke.color = color
        val art = ICONS.getValue(icon)
        canvas.drawPath(art.line, stroke)
        art.solid?.let { fill.color = color; canvas.drawPath(it, fill) }
        canvas.restore()
    }

    private fun blend(a: Int, b: Int, t: Float) =
        lerp(ComposeColor(a), ComposeColor(b), t).toArgb()

    private class Art(line: String, solid: String? = null) {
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
        // The panel's corners: its cards, its small parts and its larger ones.
        private const val CARD_RADIUS = 20 * ThorMetrics.THOR_DP_TO_PX
        private const val KEY_RADIUS = 10 * ThorMetrics.THOR_DP_TO_PX
        private const val POPUP_RADIUS = 15 * ThorMetrics.THOR_DP_TO_PX
        private const val BORDER = 1.5f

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
        private val ICONS: Map<KeyIcon, Art> by lazy {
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
                KeyIcon.BACK to Art("M14.5 5.5L8 12l6.5 6.5"),
                KeyIcon.HOME to Art("M18.5 12a6.5 6.5 0 1 1-13 0a6.5 6.5 0 1 1 13 0Z"),
                KeyIcon.RECENTS to Art(
                    "M8.5 6h7a2.5 2.5 0 0 1 2.5 2.5v7a2.5 2.5 0 0 1-2.5 2.5h-7a2.5 2.5 0 0 1-2.5-2.5v-7a2.5 2.5 0 0 1 2.5-2.5Z",
                ),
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
