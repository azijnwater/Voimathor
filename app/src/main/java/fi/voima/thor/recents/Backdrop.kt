package fi.voima.thor.recents

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/** What is behind the row. */
internal sealed interface Backdrop {
    /** The home screen itself, dimmed: Android takes no pictures of it. */
    data object Home : Backdrop
    data object Plain : Backdrop
    class Blurred(val image: ImageBitmap) : Backdrop
}

internal object Blur {
    private const val W = 240
    private const val H = 135
    private const val RADIUS = 5
    private const val PASSES = 3

    /** A small dark blurred copy, made once: blurring the picture itself would cost the GPU in every frame. */
    fun of(picture: Bitmap): Backdrop {
        val soft = if (picture.config == Bitmap.Config.HARDWARE) picture.copy(Bitmap.Config.ARGB_8888, false) else picture
        soft ?: return Backdrop.Plain
        val small = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val dark = ColorMatrix().apply {
            setSaturation(1.1f)
            postConcat(ColorMatrix().apply { setScale(.3f, .3f, .3f, 1f) })
        }
        Canvas(small).drawBitmap(soft, crop(soft.width, soft.height), Rect(0, 0, W, H), Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(dark) })
        if (soft !== picture) soft.recycle()
        val px = IntArray(W * H)
        small.getPixels(px, 0, W, 0, 0, W, H)
        val other = IntArray(W * H)
        repeat(PASSES) {
            pass(px, other, W, H, 1, W)
            pass(other, px, H, W, W, 1)
        }
        small.setPixels(px, 0, W, 0, 0, W, H)
        return Backdrop.Blurred(small.asImageBitmap())
    }

    /**
     * Whether [picture] shows next to nothing: black, see-through, or not to be read at all, as a protected one. Android gives
     * such a picture for some games, and their icon says more.
     */
    fun blank(picture: Bitmap): Boolean {
        val soft = (if (picture.config == Bitmap.Config.HARDWARE) picture.copy(Bitmap.Config.ARGB_8888, false) else picture) ?: return true
        var lit = 0
        for (row in 0 until LOOK_H) for (column in 0 until LOOK_W) {
            val c = soft.getPixel((column * 2 + 1) * soft.width / (LOOK_W * 2), (row * 2 + 1) * soft.height / (LOOK_H * 2))
            if (c ushr 24 > 0 && maxOf(c shr 16 and 255, c shr 8 and 255, c and 255) > BLACK) lit++
        }
        if (soft !== picture) soft.recycle()
        return lit * 200 < LOOK_W * LOOK_H
    }

    private const val LOOK_W = 64
    private const val LOOK_H = 36
    private const val BLACK = 12

    /** The part of a picture that fills a card of [aspect] (width / height). Matching pictures stay uncropped. */
    fun crop(width: Int, height: Int, aspect: Float = 16f / 9f): Rect {
        if (width <= 0 || height <= 0 || aspect <= 0f) return Rect(0, 0, width, height)
        val pictureAspect = width.toFloat() / height
        if (kotlin.math.abs(pictureAspect - aspect) < 0.01f) return Rect(0, 0, width, height)
        val tall = (width / aspect).toInt()
        if (tall <= height) return Rect(0, 0, width, tall)
        val wide = (height * aspect).toInt()
        return Rect((width - wide) / 2, 0, (width - wide) / 2 + wide, height)
    }

    /** The mean of each pixel's neighbours along lines of [length], which are [line] apart and have a pixel every [next]. */
    private fun pass(from: IntArray, to: IntArray, length: Int, lines: Int, next: Int, line: Int) {
        val n = 2 * RADIUS + 1
        for (l in 0 until lines) {
            val at = l * line
            fun px(i: Int) = from[at + i.coerceIn(0, length - 1) * next]
            var r = 0; var g = 0; var b = 0
            for (i in -RADIUS..RADIUS) px(i).let { r += it shr 16 and 255; g += it shr 8 and 255; b += it and 255 }
            for (i in 0 until length) {
                to[at + i * next] = (255 shl 24) or (r / n shl 16) or (g / n shl 8) or b / n
                val come = px(i + RADIUS + 1)
                val go = px(i - RADIUS)
                r += (come shr 16 and 255) - (go shr 16 and 255)
                g += (come shr 8 and 255) - (go shr 8 and 255)
                b += (come and 255) - (go and 255)
            }
        }
    }
}
