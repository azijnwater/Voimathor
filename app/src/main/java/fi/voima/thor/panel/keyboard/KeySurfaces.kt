package fi.voima.thor.panel.keyboard

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader

/**
 * The surfaces the keys lie on, with their shadows, tints and Enter. Everything soft is blurred once, small, and kept as a mask:
 * a picture then only stretches it, which costs next to nothing and never shows, because it is soft.
 */
class KeySurfaces {
    private class Piece(val at: RectF, val round: Float, val paint: Paint, val slim: Boolean) {
        /** The light along the upper edge in a dark theme. */
        val light = gradient(at.top, at.top + 60f, 0x0EFFFFFF, 0x00FFFFFF)
    }

    private val shadow = Bitmap.createBitmap(MASK_W, MASK_H, Bitmap.Config.ALPHA_8)
    private val tint = Bitmap.createBitmap(MASK_W, MASK_H, Bitmap.Config.ALPHA_8)
    private val whole = RectF(0f, 0f, KeyboardLayouts.WIDTH, KeyboardLayouts.HEIGHT)
    private var pieces = emptyList<Piece>()
    private var surfaces = emptyList<Surface>()
    private var tinted = emptyList<Key>()

    /** The parts of the tint mask with something on them, on the keys and in the mask. */
    private var tintAt: List<Rect> = emptyList()
    private var tintFrom: List<Rect> = emptyList()
    private var look: KeyboardLook? = null

    /** The slabs, which cut the tints at their edge. */
    private val slabs = Path()
    private val enter = Path()
    private var hasEnter = false

    private val shadowPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { color = Color.BLACK }
    private val tintPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val barTint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val enterPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val soft = Paint(Paint.ANTI_ALIAS_FLAG)

    /** The card under the letter over a finger, with its shadow: made ahead, so a press blurs nothing. */
    lateinit var raised: Bitmap
        private set
    private val pieceFrom = Rect()
    private val pieceAt = RectF()

    /** What is there already is kept: another page mostly only moves tints, and another opening changes nothing. */
    fun fit(next: KeyboardLook, layout: KeyboardLayout) {
        val last = look
        val recolored = next !== last
        val moved = layout.surfaces != surfaces
        look = next
        surfaces = layout.surfaces
        if (last == null || last.dark != next.dark || last.popup != next.popup || last.border != next.border) raised = raisedCard(next)
        if (recolored || moved) {
            pieces = surfaces.map { s ->
                Piece(RectF(s.x, s.y, s.right, s.bottom), if (s.slim) s.h / 2 else ROUND, shade(s.y, s.bottom, next.surfaceTop, next.surfaceEnd), s.slim)
            }
            slabs.rewind()
            for (p in pieces) if (!p.slim) slabs.addRoundRect(p.at, p.round, p.round, Path.Direction.CW)
            if (moved || last?.dark != next.dark) castShadows(next.dark)
        }
        tintPaint.color = next.tint
        barTint.color = next.barTint
        rim.strokeWidth = if (next.border != null) BORDER else 2f

        val keys = layout.keys.filter { it.role == KeyRole.FUNCTION }
        if (moved || keys.size != tinted.size || keys.indices.any { !samePlace(keys[it], tinted[it]) }) {
            tinted = keys
            paintTints()
        }
        val confirm = layout.keys.firstOrNull { it.role == KeyRole.ENTER }
        hasEnter = confirm != null
        if (confirm != null) {
            enter.rewind()
            enter.addRoundRect(
                confirm.x, confirm.y, confirm.right, confirm.bottom,
                floatArrayOf(PATCH, PATCH, 0f, 0f, ROUND, ROUND, 0f, 0f), Path.Direction.CW,
            )
            enterPaint.shader = gradient(confirm.y, confirm.bottom, next.accentTop, next.accentEnd)
        }
    }

    private fun samePlace(a: Key, b: Key) = a.x == b.x && a.y == b.y && a.w == b.w && a.h == b.h

    fun draw(canvas: Canvas) {
        val look = look ?: return
        canvas.save()
        canvas.clipRect(0f, pieces.minOf { it.at.top } - 40f, KeyboardLayouts.WIDTH, pieces.maxOf { it.at.bottom } + 70f)
        for (i in pieces.indices) pieces[i].at.let { canvas.clipOutRect(it.left + HIDDEN, it.top + HIDDEN, it.right - HIDDEN, it.bottom - HIDDEN) }
        canvas.drawBitmap(shadow, null, whole, shadowPaint)
        canvas.restore()
        for (i in pieces.indices) {
            val p = pieces[i]
            canvas.drawRoundRect(p.at, p.round, p.round, p.paint)
            if (p.slim) canvas.drawRoundRect(p.at, p.round, p.round, barTint)
        }
        canvas.save()
        canvas.clipPath(slabs)
        for (i in tintAt.indices) canvas.drawBitmap(tint, tintFrom[i], tintAt[i], tintPaint)
        canvas.restore()
        if (look.dark || look.border != null) for (i in pieces.indices) {
            val p = pieces[i]
            val inset = rim.strokeWidth / 2
            val border = look.border
            rim.shader = if (border == null) p.light else null
            rim.color = border ?: Color.WHITE
            canvas.drawRoundRect(p.at.left + inset, p.at.top + inset, p.at.right - inset, p.at.bottom - inset, p.round - inset, p.round - inset, rim)
        }
        if (hasEnter) canvas.drawPath(enter, enterPaint)
    }

    /** [raised] at another size, for the row of signs: its corners as they are, and what is between them stretched. */
    fun drawRaised(canvas: Canvas, x: Float, y: Float, w: Float, h: Float) {
        val right = x + w + RAISED_EDGE
        val bottom = y + h + RAISED_EDGE
        for (row in 0..2) for (column in 0..2) {
            pieceFrom.set(
                if (column == 0) 0 else if (column == 1) CORNER else RAISED_W - CORNER,
                if (row == 0) 0 else if (row == 1) CORNER else RAISED_H - CORNER,
                if (column == 0) CORNER else if (column == 1) RAISED_W - CORNER else RAISED_W,
                if (row == 0) CORNER else if (row == 1) RAISED_H - CORNER else RAISED_H,
            )
            pieceAt.set(
                if (column == 0) x - RAISED_EDGE else if (column == 1) x - RAISED_EDGE + CORNER else right - CORNER,
                if (row == 0) y - RAISED_EDGE else if (row == 1) y - RAISED_EDGE + CORNER else bottom - CORNER,
                if (column == 0) x - RAISED_EDGE + CORNER else if (column == 1) right - CORNER else right,
                if (row == 0) y - RAISED_EDGE + CORNER else if (row == 1) bottom - CORNER else bottom,
            )
            canvas.drawBitmap(raised, pieceFrom, pieceAt, shadowPaint)
        }
    }

    private fun castShadows(dark: Boolean) {
        val canvas = onMask(shadow)
        for (p in pieces) {
            val part = if (p.slim) 0.7f else 1f
            cast(canvas, p, 14f, 30f, part * if (dark) 0.34f else 0.11f)
            cast(canvas, p, 4f, 8f, part * if (dark) 0.40f else 0.14f)
        }
    }

    private fun cast(canvas: Canvas, p: Piece, dy: Float, blur: Float, alpha: Float) {
        soft.color = Color.argb((alpha * 255).toInt(), 0, 0, 0)
        soft.maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
        canvas.drawRoundRect(p.at.left, p.at.top + dy, p.at.right, p.at.bottom + dy, p.round, p.round, soft)
    }

    /** One even patch per key, soft inside the surface and running on over its edge, which cuts it. */
    private fun paintTints() {
        val canvas = onMask(tint)
        soft.color = Color.BLACK
        soft.maskFilter = BlurMaskFilter(17f, BlurMaskFilter.Blur.NORMAL)
        for (s in surfaces) if (!s.slim) {
            canvas.save()
            canvas.clipRect(s.x - 7f, s.y - 7f, s.right + 7f, s.bottom + 7f)
            for (k in tinted) if (k.centerX in s.x..s.right && k.centerY in s.y..s.bottom) canvas.drawRoundRect(
                if (k.x <= s.x + 1f) k.x - PAST else k.x + 9f,
                if (k.y <= s.y + 1f) k.y - PAST else k.y + 16f,
                if (k.right >= s.right - 1f) k.right + PAST else k.right - 9f,
                if (k.bottom >= s.bottom - 1f) k.bottom + PAST else k.bottom - 16f,
                PATCH, PATCH, soft,
            )
            canvas.restore()
        }
        tintAt = ArrayList<Rect>().also { boxes ->
            for (k in tinted) {
                val box = Rect(maskBox(k.x), maskBox(k.y), maskBox(k.right) + STEP, maskBox(k.bottom) + STEP).apply { inset(-SPREAD, -SPREAD) }
                // Two that overlap become one, or the tint would be there twice.
                while (true) {
                    val other = boxes.firstOrNull { Rect.intersects(it, box) } ?: break
                    boxes -= other
                    box.union(other)
                }
                box.intersect(0, 0, KeyboardLayouts.WIDTH.toInt(), KeyboardLayouts.HEIGHT.toInt())
                boxes += box
            }
        }
        tintFrom = tintAt.map { Rect(it.left / STEP, it.top / STEP, it.right / STEP, it.bottom / STEP) }
    }

    /** The last whole pixel of the mask at or before [at], in keyboard units. */
    private fun maskBox(at: Float) = (at / STEP).toInt() * STEP

    private fun onMask(mask: Bitmap) = Canvas(mask).apply {
        drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        scale(1f / STEP, 1f / STEP)
    }

    companion object {
        /** A slab's corner, and that of the patch under a finger. */
        const val ROUND = 56f
        const val PATCH = 36f
        const val BORDER = 1.5f
        private const val PAST = 80f

        /** A pixel of a mask is this many units wide and high. */
        private const val STEP = 4
        private const val MASK_W = 1240 / STEP
        private const val MASK_H = 1080 / STEP

        /** How far a tint can show beside its key. */
        private const val SPREAD = 6 * STEP

        /** So far inside a surface its own shadow never shows, also at its round corners. */
        private const val HIDDEN = 18f

        private fun gradient(top: Float, bottom: Float, a: Int, b: Int) = LinearGradient(0f, top, 0f, bottom, a, b, Shader.TileMode.CLAMP)

        private fun shade(top: Float, bottom: Float, a: Int, b: Int) =
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply { shader = gradient(top, bottom, a, b) }

        private fun raisedCard(look: KeyboardLook): Bitmap = Bitmap.createBitmap(RAISED_W, RAISED_H, Bitmap.Config.ARGB_8888).also {
            val canvas = Canvas(it)
            val at = RectF(RAISED_EDGE, RAISED_EDGE, RAISED_W - RAISED_EDGE, RAISED_H - RAISED_EDGE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            for ((dy, blur, alpha) in if (look.dark) listOf(Triple(5f, 10f, 0.35f), Triple(2f, 4f, 0.25f)) else listOf(Triple(5f, 10f, 0.13f), Triple(2f, 4f, 0.10f))) {
                paint.color = Color.argb((alpha * 255).toInt(), 0, 0, 0)
                paint.maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
                canvas.drawRoundRect(at.left, at.top + dy, at.right, at.bottom + dy, PATCH, PATCH, paint)
            }
            paint.maskFilter = null
            paint.color = look.popup
            canvas.drawRoundRect(at, PATCH, PATCH, paint)
            val border = look.border ?: return@also
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = BORDER
            paint.color = border
            at.inset(BORDER / 2, BORDER / 2)
            canvas.drawRoundRect(at, PATCH, PATCH, paint)
        }

        const val RAISED_W = 168
        const val RAISED_H = 164

        /** Room for the shadow around that card, and how far its round corners reach with it. */
        private const val RAISED_EDGE = 30f
        private const val CORNER = 70
    }
}
