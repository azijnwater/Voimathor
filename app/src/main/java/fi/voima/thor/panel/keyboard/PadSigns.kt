package fi.voima.thor.panel.keyboard

import android.graphics.Canvas
import android.graphics.Paint
import androidx.core.graphics.ColorUtils
import kotlin.math.max
import kotlin.math.min

/** The names of the controller's buttons at the keys they press: a round piece under the key's own sign. The low keys have smaller ones. */
internal object PadSigns {
    private const val HEIGHT = 36f
    private const val TEXT = 25f

    /** So far the key's own sign goes up and its button is under that, which puts the two in the middle of the key. */
    private const val LIFT = 22f
    private const val DROP = 50f

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { textAlign = Paint.Align.CENTER }

    private fun scale(k: Key) = min(1f, k.h / KeyboardLayouts.ROW_HEIGHT)

    fun lift(k: Key) = LIFT * scale(k)

    /** The lower edge of the button on [k], from the middle of the key. */
    fun end(k: Key) = (DROP - LIFT + HEIGHT / 2) * scale(k)

    /** [on]: the key is lit. */
    fun draw(canvas: Canvas, name: String, k: Key, look: KeyboardLook, on: Boolean) {
        val s = scale(k)
        val confirms = k.role == KeyRole.ENTER
        val ink = if (confirms) look.onAccent else if (on) look.onLit else look.text
        text.typeface = look.bold
        text.textSize = TEXT * s
        val half = HEIGHT * s / 2
        val wide = max(half, text.measureText(name) / 2 + 11f * s)
        val x = k.centerX
        val middle = k.centerY + (DROP - LIFT) * s
        fill.color = ColorUtils.setAlphaComponent(ink, if (confirms) 0x38 else if (look.dark) 0x21 else 0x17)
        canvas.drawRoundRect(x - wide, middle - half, x + wide, middle + half, half, half, fill)
        text.color = ColorUtils.setAlphaComponent(ink, if (confirms) 0xF2 else if (look.dark) 0xE0 else 0xBD)
        canvas.drawText(name, x, middle + text.textSize * 0.33f, text)
    }
}
