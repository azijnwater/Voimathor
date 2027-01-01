package fi.voima.thor.panel.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/** The last stretch of a swipe, on a layer of its own over the keys. Drawn only as the finger gets farther. */
internal class SwipeTrail(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private var path: SwipePath? = null
    private var length = 0f

    fun follow(path: SwipePath, color: Int) {
        if (this.path != null && path.length == length) return
        this.path = path
        length = path.length
        paint.color = color
        invalidate()
    }

    fun clear() {
        if (path == null) return
        path = null
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val p = path ?: return
        val unit = width / KeyboardLayouts.WIDTH
        canvas.scale(unit, unit)
        val from = maxOf(1, p.size - SHOWN)
        for (i in from until p.size) {
            paint.strokeWidth = THIN + (THICK - THIN) * (i - from + 1) / (p.size - from)
            canvas.drawLine(p.x[i - 1], p.y[i - 1], p.x[i], p.y[i], paint)
        }
    }

    private companion object {
        const val SHOWN = 48
        const val THIN = 2f
        const val THICK = 14f
    }
}
