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

    var mode: KeyboardMode = if (low) KeyboardMode.TYPE else KeyboardMode.TOUCHPAD
        private set
    private var selection = mode.ordinal.toFloat()
    private var sliding: ValueAnimator? = null
    private val padFingers = HashSet<Int>()
    private var layout = layoutNow(fn = false)
    private var shown = listOf<Any>()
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
        val now = listOf(mode, typist.page, typist.field.kind, typist.field.suggest, fn, typist.letterLayout)
        if (now != shown) {
            shown = now
            layout = layoutNow(fn)
        }
        invalidate()
    }

    private fun layoutNow(fn: Boolean) =
        if (low) KeyboardLayouts.low(typist.page, typist.field.kind, typist.field.suggest, typist.letterLayout)
        else KeyboardLayouts.of(mode, typist.page, typist.field.kind, typist.field.suggest, fn, typist.letterLayout)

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
                } else {
                    layout.keyAt(x, y)?.let { keys.down(id, it, x, e.eventTime) { layout.keyAt(x, y) } }
                }
            }
            MotionEvent.ACTION_MOVE -> for (i in 0 until e.pointerCount) {
                val id = e.getPointerId(i)
                if (id in padFingers) pad.move(id, e.getX(i) / s, e.getY(i) / s) else keys.move(id, e.getX(i) / s, e.getY(i) / s, layout)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val id = e.getPointerId(e.actionIndex)
                if (padFingers.remove(id)) {
                    pad.up(id, e.eventTime)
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
        if (mode == KeyboardMode.TYPE) drawAboveThumbs(canvas, keys)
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
        val active = when (k.act) {
            KeyAct.Shift -> typist.upper
            KeyAct.StickyCtrl -> typist.ctrl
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
            k.icon != null -> icon(canvas, k.icon, k.centerX, k.y + k.h / 2, 54f, ink)
            k.label.isNotEmpty() -> {
                val big = k.role == KeyRole.KEY
                val shownText = when {
                    k.act == KeyAct.SwitchLayout -> typist.typingLayout.label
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
            val act = p.key.act as? KeyAct.Text ?: continue
            if (p.alternate >= 0) drawAlternates(canvas, p) else drawPreview(canvas, p.key, act.text)
            any = true
        }
        val last = lingering ?: return
        if (any || android.os.SystemClock.uptimeMillis() >= lingerUntil) lingering = null
        else drawPreview(canvas, last, (last.act as KeyAct.Text).text)
    }

    private fun drawPreview(canvas: Canvas, k: Key, what: String) {
        val w = max(k.w + 34f, 146f)
        val x = (k.centerX - w / 2).coerceIn(4f, KeyboardLayouts.WIDTH - 4f - w)
        val y = max(k.y - previewHeight - 10f, 4f)
        box(canvas, x, y, w, previewHeight, look.accent, POPUP_RADIUS)
        text.typeface = look.bold
        text.textSize = if (what.length > 1) 48f else if (low) 72f else 92f
        text.color = look.onAccent
        val shownText = if (typist.upper) what.uppercase() else what
        canvas.drawText(shownText, x + w / 2, y + previewHeight / 2 + text.textSize * 0.35f, text)
    }

    private fun drawAlternates(canvas: Canvas, p: KeyTouches.Press) {
        val k = p.key
        val cell = KeyTouches.ALTERNATE_WIDTH
        val left = KeyTouches.alternatesLeft(k)
        val y = max(k.y - previewHeight - 10f, 4f)
        box(canvas, left - 8f, y, k.alternates.size * cell + 16f, previewHeight, look.popup, POPUP_RADIUS, outlined = true)
        k.alternates.forEachIndexed { i, a ->
            val on = i == p.alternate
            if (on) box(canvas, left + i * cell + 2f, y + 10f, cell - 4f, previewHeight - 20f, look.accent, 26f)
            text.typeface = look.bold
            text.textSize = if (a.length > 1) 36f else 64f
            text.color = if (on) look.onAccent else look.onPopup
            canvas.drawText(if (typist.upper) a.uppercase() else a, left + (i + 0.5f) * cell, y + previewHeight / 2 + text.textSize * 0.35f, text)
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
            )
        }
    }
}
