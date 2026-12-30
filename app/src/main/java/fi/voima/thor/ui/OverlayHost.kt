package fi.voima.thor.ui

import fi.voima.thor.core.InLanguage
import fi.voima.thor.panel.overlay.PanelOverlayHost
import fi.voima.thor.panel.overlay.attachPreferringPrivilegedType
import fi.voima.thor.panel.overlay.physicalSize
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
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

/** Lifecycle for a ComposeView that lives in a WindowManager window instead of an Activity. */
internal class WindowOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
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

/**
 * A Compose window on a given display. [focusable] windows take key input (the bottom panel); others are
 * touch-through or touch-only. [onKey] sees every key the window receives before Compose does.
 */
class OverlayHost(
    private val base: Context,
    private val displayId: Int,
    private val takesFocus: Boolean,
    private val touchable: Boolean = true,
    private val gravity: Int = Gravity.TOP or Gravity.START,
    private val adjust: WindowManager.LayoutParams.() -> Unit = {},
    private val onKey: ((KeyEvent) -> Boolean)? = null,
    /** When non-null and returns true, attaches as privileged type 2021 (immune to HIDE_NON_SYSTEM_OVERLAY_WINDOWS) with 2038 fallback. */
    private val installSession: (() -> Boolean)? = null,
) {
    private var view: FrameLayout? = null
    private var owner: WindowOwner? = null
    private var wm: WindowManager? = null
    private var params: WindowManager.LayoutParams? = null
    val isShowing: Boolean get() = view != null
    val rootView: View? get() = view
    val attachedType: Int get() = params?.type ?: 0

    fun show(width: Int, height: Int, x: Int = 0, y: Int = 0, content: @Composable () -> Unit): Boolean {
        if (view != null) return true
        val display = base.getSystemService(DisplayManager::class.java).getDisplay(displayId) ?: return false
        val wantPrivileged = installSession?.invoke() == true
        val ctx = if (wantPrivileged) {
            contextOf(display)
        } else {
            base.createDisplayContext(display)
                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        }
        val manager = ctx.getSystemService(WindowManager::class.java)
        var flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        if (!takesFocus) flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (!takesFocus && touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        val initialType = if (wantPrivileged) PanelOverlayHost.TYPE_BOOT_PROGRESS else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        val lp = WindowManager.LayoutParams(width, height, initialType, flags, PixelFormat.TRANSLUCENT).apply {
            this.gravity = this@OverlayHost.gravity
            this.x = x
            this.y = y
            title = "Voimathor overlay $displayId"
            adjust()
        }
        val o = WindowOwner().also { it.start() }
        val compose = ComposeView(ctx).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent { InLanguage(content) }
        }
        // ComposeView is final, so a thin frame sees keys first (B/Back handling for the panel).
        val v = object : FrameLayout(ctx) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean =
                onKey?.invoke(event) == true || super.dispatchKeyEvent(event)
        }.apply {
            setViewTreeLifecycleOwner(o)
            setViewTreeSavedStateRegistryOwner(o)
            setViewTreeViewModelStoreOwner(o)
            isFocusable = takesFocus
            isFocusableInTouchMode = takesFocus
            addView(compose, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        val ok = if (wantPrivileged) {
            attachPreferringPrivilegedType(manager, v, lp, "OverlayHost", lp.title.toString())
        } else {
            runCatching { manager.addView(v, lp) }.isSuccess
        }
        return if (ok) {
            view = v; owner = o; wm = manager; params = lp
            if (takesFocus) compose.requestFocus()
            true
        } else {
            o.stop()
            false
        }
    }

    /** Android makes no window context for the privileged type, and a plain one for the top screen can say the bottom screen's size. */
    private fun contextOf(display: Display): Context {
        val plain = base.createDisplayContext(display)
        val (w, h) = physicalSize(display, 0 to 0)
        @Suppress("DEPRECATION")
        val dpi = DisplayMetrics().also(display::getRealMetrics).densityDpi
        if (w <= 0 || h <= 0 || dpi <= 0) return plain
        return plain.createConfigurationContext(Configuration().apply {
            densityDpi = dpi
            screenWidthDp = w * DisplayMetrics.DENSITY_DEFAULT / dpi
            screenHeightDp = h * DisplayMetrics.DENSITY_DEFAULT / dpi
            smallestScreenWidthDp = minOf(screenWidthDp, screenHeightDp)
            orientation = if (w > h) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
        })
    }

    fun move(x: Int, y: Int, width: Int? = null, height: Int? = null) {
        val v = view ?: return
        val lp = params ?: return
        lp.x = x; lp.y = y
        width?.let { lp.width = it }
        height?.let { lp.height = it }
        runCatching { wm?.updateViewLayout(v, lp) }
    }

    fun change(edit: WindowManager.LayoutParams.() -> Unit) {
        val v = view ?: return
        val lp = params?.apply(edit) ?: return
        runCatching { wm?.updateViewLayout(v, lp) }
    }

    fun hide() {
        view?.let { v -> runCatching { wm?.removeViewImmediate(v) } }
        owner?.stop()
        view = null; owner = null; wm = null; params = null
    }
}
