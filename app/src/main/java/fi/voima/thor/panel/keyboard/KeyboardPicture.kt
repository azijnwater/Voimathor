package fi.voima.thor.panel.keyboard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import kotlin.math.roundToInt

/** The bottom screen's keyboard as a picture [width] pixels wide. No window, input method or virtual device starts for it. */
fun keyboardPicture(
    context: Context, look: KeyboardLook, width: Int, typeLayout: TypeLayout = TypeLayout.AUTO, place: KeyPlace = KeyPlace.MIDDLE,
): Bitmap {
    val still = Still()
    val typist = Typist(still, TypingLayouts.of(typeLayout, before = TypeLayout.AUTO, lastRussian = null, TypeLayout.systemLocales(context)))
    val view = KeyboardView(context, look, typist, { KeyTouches(typist, still, still) }, TouchpadGestures(still))
    view.place = place
    view.show(KeyboardMode.TYPE, animate = false)
    view.measure(exactly(SCREEN_W), exactly(SCREEN_H))
    view.layout(0, 0, SCREEN_W, SCREEN_H)
    val scale = width / SCREEN_W.toFloat()
    val picture = Bitmap.createBitmap(width, (SCREEN_H * scale).roundToInt(), Bitmap.Config.ARGB_8888)
    view.draw(Canvas(picture).apply { scale(scale, scale) })
    return picture
}

private const val SCREEN_W = 1240
private const val SCREEN_H = 1080

private fun exactly(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)

/** Nobody presses a key on a picture. */
private class Still : TypingSink, KeyActions, KeyTimer, PointerSink {
    override fun commit(text: String) = Unit
    override fun deleteBefore(count: Int) = Unit
    override fun backspace(count: Int) = Unit
    override fun enter(action: EnterAction) = Unit
    override fun key(scan: Int, down: Boolean) = Unit
    override fun mode(mode: KeyboardMode) = Unit
    override fun close() = Unit
    override fun button(button: Int, down: Boolean) = Unit
    override fun cursor(step: Int) = Unit
    override fun after(ms: Long, block: () -> Unit) = KeyTimer.Cancel { }
    override fun move(dx: Int, dy: Int) = Unit
    override fun wheel(horizontal: Boolean, steps: Int) = Unit
}
