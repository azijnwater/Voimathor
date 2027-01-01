package fi.voima.thor.panel.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
import android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.overlay.DisplaySizeWatch
import fi.voima.thor.panel.overlay.physicalSize

/**
 * Touch mode's arrow on the top screen, because Android shows a pointer of its own only for a mouse. It takes no touches.
 * Main thread only.
 *
 * Android keeps a touch from an app when another app's window over that spot is too solid. So this window starts just
 * beside the arrow's tip, and its alpha is one that touches pass, for when it is a frame behind the finger. At the right and lower
 * edge the arrow turns round and stands on the other side of its tip, so it is always on the screen.
 */
internal class PointerWindow private constructor(
    private val display: Display,
    private val wm: WindowManager,
    private val view: PointerArrow,
    private val lp: WindowManager.LayoutParams,
    displays: DisplayManager,
) {
    private var x = 0.5f
    private var y = 0.5f
    private var moving = false
    private val place = Runnable {
        moving = false
        position()
        runCatching { wm.updateViewLayout(view, lp) }
    }

    /** A game that turns the screen moves the arrow with it. */
    private val sizeWatch = DisplaySizeWatch(displays, Thor.TOP_DISPLAY, TOP_SIZE, ::physicalSize) { _, _ -> moveTo(x, y) }

    fun screen(): TouchPointer.Screen {
        val (w, h) = physicalSize(display, TOP_SIZE)
        return TouchPointer.Screen(w, h, display.rotation)
    }

    /** Puts the tip at these shares of the screen, once per frame. */
    fun moveTo(x: Float, y: Float) {
        this.x = x
        this.y = y
        if (moving) return
        moving = true
        view.postOnAnimation(place)
    }

    fun close() {
        sizeWatch.stop()
        view.removeCallbacks(place)
        runCatching { wm.removeViewImmediate(view) }
    }

    private fun position() {
        val s = screen()
        lp.x = beside((x * s.width).toInt(), lp.width, s.width)
        lp.y = beside((y * s.height).toInt(), lp.height, s.height)
        view.scaleX = if (lp.x < x * s.width) -1f else 1f
        view.scaleY = if (lp.y < y * s.height) -1f else 1f
    }

    private fun show(): Boolean {
        position()
        runCatching { wm.addView(view, lp) }.onFailure {
            Log.w(TAG, "No pointer", it)
            return false
        }
        sizeWatch.start(physicalSize(display, TOP_SIZE))
        return true
    }

    companion object {
        private const val TAG = "PointerWindow"
        private const val WIDTH = 14f
        private const val HEIGHT = 21f
        private const val BESIDE_TIP = 2
        private const val PASSES_TOUCHES = 0.8f
        private const val PRIVATE_FLAG_NO_MOVE_ANIMATION = 0x40
        private val TOP_SIZE = 1920 to 1080

        /** Where an arrow of [size] starts for a tip at [tip]: just past it, or before it where the screen ends. */
        fun beside(tip: Int, size: Int, screen: Int): Int =
            if (tip + BESIDE_TIP + size <= screen) tip + BESIDE_TIP else tip - BESIDE_TIP - size

        /** In the middle of the screen; null when Android doesn't allow the window. */
        fun open(context: Context): PointerWindow? {
            val displays = context.getSystemService(DisplayManager::class.java) ?: return null
            val display = displays.getDisplay(Thor.TOP_DISPLAY) ?: return null
            val on = context.createDisplayContext(display)
            val wm = on.getSystemService(WindowManager::class.java) ?: return null
            val (w, h) = physicalSize(display, TOP_SIZE)
            val unit = minOf(w, h) / 480f
            val passes = runCatching { context.getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch }.getOrDefault(PASSES_TOUCHES)
            val lp = WindowManager.LayoutParams(
                (WIDTH * unit).toInt(),
                (HEIGHT * unit).toInt(),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCHABLE or FLAG_LAYOUT_IN_SCREEN or FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                alpha = minOf(PASSES_TOUCHES, passes)
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                title = "Voimathor pointer"
                // Android slides a window to its new place, and the arrow would trail behind the finger.
                runCatching {
                    val flags = javaClass.getField("privateFlags")
                    flags.setInt(this, flags.getInt(this) or PRIVATE_FLAG_NO_MOVE_ANIMATION)
                }
            }
            return PointerWindow(display, wm, PointerArrow(on, unit), lp, displays).takeIf { it.show() }
        }
    }
}

@SuppressLint("ViewConstructor")
internal class PointerArrow(context: Context, private val unit: Float) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.6f; strokeJoin = Paint.Join.ROUND }
    private val shape = Path().apply {
        moveTo(0.8f, 0.8f); lineTo(0.8f, 17.2f); lineTo(4.8f, 13.6f); lineTo(7.6f, 19.8f)
        lineTo(10.4f, 18.6f); lineTo(7.7f, 12.5f); lineTo(13f, 12.5f); close()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.scale(unit, unit)
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        canvas.drawPath(shape, paint)
        paint.style = Paint.Style.STROKE
        paint.color = Color.WHITE
        canvas.drawPath(shape, paint)
    }
}
