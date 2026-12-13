package fi.voima.thor.power.overlay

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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import fi.voima.thor.ui.theme.VoimaTheme

/** A window's layout on display 0, as plain values. */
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

        fun banner(y: Int) = WindowSpec("Voimathor banner", gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL, y = y)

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
}

fun interface WindowFactory {
    fun create(content: @Composable () -> Unit): WindowHost
}

private class WindowOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
    override val viewModelStore = ViewModelStore()

    fun start() {
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun stop() {
        registry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
    }
}

/** A Compose window on display 0 through a window context. Call it on the main thread. */
class ComposeWindowHost(private val context: Context, private val content: @Composable () -> Unit) : WindowHost {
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
        val ctx = windowContext(context) ?: return
        val manager = ctx.getSystemService(WindowManager::class.java)
        val o = WindowOwner().also { it.start() }
        val compose = ComposeView(ctx).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent { VoimaTheme(content) }
        }
        val v = FrameLayout(ctx).apply {
            setViewTreeLifecycleOwner(o)
            setViewTreeSavedStateRegistryOwner(o)
            setViewTreeViewModelStoreOwner(o)
            visibility = View.GONE
            addView(compose, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        val lp = WindowManager.LayoutParams(spec.width, spec.height, WindowSpec.TYPE, spec.flags(false), PixelFormat.TRANSLUCENT)
        fill(lp, spec)
        runCatching { manager.addView(v, lp) }.onSuccess {
            wm = manager; view = v; owner = o; params = lp
        }.onFailure { o.stop() }
    }

    override fun update(spec: WindowSpec) {
        if (spec == this.spec) return
        this.spec = spec
        relayout()
    }

    override fun show() {
        shown = true
        if (view == null) spec?.let(::attach)
        view?.visibility = View.VISIBLE
        relayout()
        if (spec?.focusable == true) view?.let { it.isFocusable = true; it.isFocusableInTouchMode = true; it.requestFocus() }
    }

    override fun hide() {
        shown = false
        view?.visibility = View.GONE
        view?.let { it.isFocusable = false; it.isFocusableInTouchMode = false }
        relayout()
    }

    override fun remove() {
        view?.let { v -> runCatching { wm?.removeViewImmediate(v) } }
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
        fun windowContext(context: Context): Context? {
            val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(WindowSpec.DISPLAY) ?: return null
            return context.createDisplayContext(display).createWindowContext(WindowSpec.TYPE, null)
        }
    }
}
