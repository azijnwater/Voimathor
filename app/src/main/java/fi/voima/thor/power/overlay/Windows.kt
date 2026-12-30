package fi.voima.thor.power.overlay

import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import fi.voima.thor.core.InLanguage
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND
import android.view.WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
import android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
import android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
import android.view.WindowManager.LayoutParams.WRAP_CONTENT
import android.view.WindowManager.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import fi.voima.thor.panel.overlay.ExtraDimHost
import fi.voima.thor.ui.WindowOwner
import fi.voima.thor.ui.Motion
import fi.voima.thor.ui.onFirstPicture
import fi.voima.thor.ui.theme.VoimaTheme

/** A window's layout, as plain values. */
data class WindowSpec(
    val title: String,
    val width: Int = WRAP_CONTENT,
    val height: Int = WRAP_CONTENT,
    val gravity: Int = Gravity.TOP or Gravity.START,
    val x: Int = 0,
    val y: Int = 0,
    val focusable: Boolean = false,
    val touchable: Boolean = false,
    val dimBehind: Boolean = false,
    val noLimits: Boolean = false,
) {
    /** Window flags while shown; hidden, a window never takes focus or touches and dims nothing. */
    fun flags(shown: Boolean): Int {
        var f = FLAG_LAYOUT_IN_SCREEN or FLAG_HARDWARE_ACCELERATED
        if (noLimits) f = f or FLAG_LAYOUT_NO_LIMITS
        if (!shown) return f or FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCHABLE
        if (!focusable) f = f or FLAG_NOT_FOCUSABLE
        if (!touchable) f = f or FLAG_NOT_TOUCHABLE
        if (!focusable && touchable) f = f or FLAG_NOT_TOUCH_MODAL
        if (dimBehind) f = f or FLAG_DIM_BEHIND
        return f
    }

    companion object {
        const val DISPLAY = 0
        const val TYPE = TYPE_APPLICATION_OVERLAY
        const val DIM = 0.5f

        fun overlay(x: Int, y: Int, preview: Boolean) =
            WindowSpec("Voimathor overlay", x = x, y = y, touchable = preview, noLimits = true)

        private const val BANNER = "Voimathor banner"

        fun banner(y: Int) = WindowSpec(BANNER, gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL, y = y)

        /**
         * Whether a window with this title shows in screenshots and replay clips. Notices and Extra Dim
         * don't: the panel's window session relay marks their surfaces skip-screenshot, so they show only on the screen
         * itself.
         */
        fun inCaptures(title: CharSequence?): Boolean = title?.toString().let { it != BANNER && it != ExtraDimHost.TITLE }

        val quickMenu = WindowSpec(
            "Voimathor quick menu", width = MATCH_PARENT, height = MATCH_PARENT,
            focusable = true, touchable = true, dimBehind = true,
        )
    }
}

/** A window that is added once, then shown and hidden; tests use a fake. */
interface WindowHost {
    fun add(spec: WindowSpec)
    fun update(spec: WindowSpec)
    fun show()
    fun hide()
    fun remove()

    /** Whether the window is on screen-capable: false after an add the system refused (no overlay grant). */
    val attached: Boolean get() = true
}

/**
 * Adds a window with a privileged type instead of [WindowSpec.TYPE]; returns whether it was added. The bottom screen's
 * notices use it while the panel service runs, so they draw above the panel's own windows.
 */
fun interface PrivilegedAttach {
    fun attach(wm: WindowManager, view: View, lp: WindowManager.LayoutParams): Boolean

    companion object {
        /** `TYPE_BOOT_PROGRESS`, relayed through the panel's UID 0 worker. */
        const val TYPE = 2021
    }
}

fun interface WindowFactory {
    fun create(display: Int, content: @Composable () -> Unit): WindowHost
}

/**
 * A Compose window on [display] (display 0 unless named) through a window context, or through [privileged] with its
 * type when that is set. With [askForWidth], a wrap-content window gets the width its content asks for instead of the
 * system's dialog width, so text wraps only where the content says. Call it on the main thread.
 */
class ComposeWindowHost(
    private val context: Context,
    private val content: @Composable () -> Unit,
    private val display: Int = WindowSpec.DISPLAY,
    private val privileged: PrivilegedAttach? = null,
    private val askForWidth: Boolean = false,
) : WindowHost {
    private var wm: WindowManager? = null
    private var view: View? = null
    private var owner: WindowOwner? = null
    private var params: WindowManager.LayoutParams? = null
    private var spec: WindowSpec? = null
    private var shown = false

    override fun add(spec: WindowSpec) {
        if (view != null) return update(spec)
        this.spec = spec
        attach(spec)
    }

    /** Adds the view; a failed add (no grant yet) is tried again on the next [show]. */
    private fun attach(spec: WindowSpec) {
        val ctx = (if (privileged != null) displayContext(context, display) else windowContext(context, display)) ?: return
        val manager = ctx.getSystemService(WindowManager::class.java)
        val o = WindowOwner().also { it.start() }
        val compose = ComposeView(ctx).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent { InLanguage { VoimaTheme(content = content) } }
        }
        val v = (if (askForWidth) AskForWidthFrame(ctx) else FrameLayout(ctx)).apply {
            setViewTreeLifecycleOwner(o)
            setViewTreeSavedStateRegistryOwner(o)
            setViewTreeViewModelStoreOwner(o)
            visibility = View.GONE
            addView(compose, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        val type = if (privileged != null) PrivilegedAttach.TYPE else WindowSpec.TYPE
        val lp = WindowManager.LayoutParams(spec.width, spec.height, type, spec.flags(false), PixelFormat.TRANSLUCENT)
        fill(lp, spec)
        val added = privileged?.attach(manager, v, lp) ?: runCatching { manager.addView(v, lp) }.isSuccess
        if (added) {
            wm = manager; view = v; owner = o; params = lp
        } else {
            o.stop()
        }
    }

    override val attached: Boolean get() = view != null

    override fun update(spec: WindowSpec) {
        if (spec == this.spec) return
        this.spec = spec
        relayout()
    }

    override fun show() {
        val was = shown
        shown = true
        if (view == null) spec?.let(::attach)
        if (!was || view?.visibility != View.VISIBLE) view?.let(::comeIn)
        relayout()
        if (spec?.focusable == true) view?.let { it.isFocusable = true; it.isFocusableInTouchMode = true; it.requestFocus() }
    }

    override fun hide() {
        shown = false
        view?.let { it.isFocusable = false; it.isFocusableInTouchMode = false }
        relayout()
        view?.let(::goOut)
    }

    /** From nothing, or from where it is when it was on its way out. */
    private fun comeIn(v: View) {
        fun move() = v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Motion.ENTER_MS.toLong()).setInterpolator(DecelerateInterpolator()).withLayer().start()
        v.removeCallbacks(gone)
        if (v.visibility == View.VISIBLE) return move()
        v.alpha = 0f
        v.scaleX = AWAY
        v.scaleY = AWAY
        v.visibility = View.VISIBLE
        v.onFirstPicture { if (shown) move() }
    }

    private fun goOut(v: View) {
        if (v.visibility != View.VISIBLE) return
        v.animate().alpha(0f).scaleX(AWAY).scaleY(AWAY).setDuration(Motion.EXIT_MS.toLong()).setInterpolator(AccelerateInterpolator()).withLayer().start()
        // Not at the end of the animation: a screen that is off draws no frames, so it would never end.
        v.removeCallbacks(gone)
        v.postDelayed(gone, Motion.EXIT_MS + 20L)
    }

    private val gone = Runnable { if (!shown) view?.visibility = View.GONE }

    override fun remove() {
        view?.let { v -> v.removeCallbacks(gone); v.animate().cancel(); runCatching { wm?.removeViewImmediate(v) } }
        owner?.stop()
        view = null; owner = null; wm = null; params = null; spec = null
    }

    private fun relayout() {
        val v = view ?: return
        val lp = params ?: return
        val s = spec ?: return
        fill(lp, s)
        runCatching { wm?.updateViewLayout(v, lp) }
    }

    private fun fill(lp: WindowManager.LayoutParams, s: WindowSpec) {
        lp.width = s.width
        lp.height = s.height
        lp.gravity = s.gravity
        lp.x = s.x
        lp.y = s.y
        lp.flags = s.flags(shown)
        lp.dimAmount = if (s.dimBehind) WindowSpec.DIM else 0f
        lp.title = s.title
    }

    companion object {
        private const val AWAY = 0.96f

        fun windowContext(context: Context, display: Int = WindowSpec.DISPLAY): Context? =
            displayContext(context, display)?.createWindowContext(WindowSpec.TYPE, null)

        private fun displayContext(context: Context, display: Int): Context? {
            val d = context.getSystemService(DisplayManager::class.java)?.getDisplay(display) ?: return null
            return context.createDisplayContext(d)
        }
    }
}

/**
 * The system first measures a wrap-content window at its dialog width (about 740 px on the Thor) and widens it only
 * when the view says it is too small. Compose never says so, so this frame asks for the width its content wants.
 */
private class AskForWidthFrame(context: Context) : FrameLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val child = getChildAt(0)
        val wanted = if (child != null && MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.AT_MOST) {
            child.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), heightMeasureSpec)
            child.measuredWidth
        } else {
            0
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (wanted > MeasureSpec.getSize(widthMeasureSpec)) {
            setMeasuredDimension(measuredWidthAndState or MEASURED_STATE_TOO_SMALL, measuredHeightAndState)
        }
    }
}
