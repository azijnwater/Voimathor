package fi.voima.thor.panel.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.ActivityOptions
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import fi.voima.thor.core.InLanguage
import fi.voima.thor.core.Thor
import fi.voima.thor.core.Words
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.media.PanelMedia
import fi.voima.thor.panel.root.PanelPrivilegedBridge
import fi.voima.thor.panel.theme.ThorMetrics
import fi.voima.thor.panel.ui.ThorPanelCallbacks
import fi.voima.thor.panel.ui.ThorPanelScreen
import fi.voima.thor.panel.ui.ThorPanelUiState
import fi.voima.thor.ui.onFirstPicture
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.StateFlow

/**
 * Display 4 (`1240×1080`) `WindowManager` host for the Voimathor bottom-screen Compose panel.
 *
 * Uses privileged window type `2021` (`TYPE_BOOT_PROGRESS`) via `WindowSessionProxy` with
 * automatic fallback to `TYPE_APPLICATION_OVERLAY` (`2038`), exact Display 4 pixel dimensions
 * (never `FLAG_LAYOUT_NO_LIMITS`), SurfaceFlinger blur + `0.004f` dim keep-alive, `200 ms`
 * slide + fade + blur transitions with hardware layers, and temporary touch-lock bypass while
 * open.
 */
class PanelOverlayHost(
    private val context: Context,
    private val bridge: PanelPrivilegedBridge,
    private val uiState: StateFlow<ThorPanelUiState>,
    private val callbacks: ThorPanelCallbacks,
    private val onVisibilityChanged: (visible: Boolean) -> Unit = {},
    private val onTouchLockBypassChanged: (bypassed: Boolean) -> Unit = {},
    private val ipcExecutor: Executor = defaultIpcExecutor(),
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val displayManager = context.applicationContext.getSystemService(DisplayManager::class.java)

    private var windowManager: WindowManager? = null
    private var rootView: ComposeView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var lifecycleOwner: OverlayLifecycleOwner? = null

    private var blurAnimator: ValueAnimator? = null
    private var currentBlurPx: Int = 0
    private var displayWidthPx: Int = ThorMetrics.THOR_BOTTOM_WIDTH_PX
    private var displayHeightPx: Int = ThorMetrics.THOR_BOTTOM_HEIGHT_PX
    private var touchLockBypassed: Boolean = false
    private val sizeWatch = DisplaySizeWatch(displayManager, Thor.BOTTOM_DISPLAY, THOR_SIZE, onSize = ::onDisplaySize)
    @Volatile
    private var isHiding: Boolean = false

    /** [ExtraDim] of the bottom screen, whose layer is under this window. */
    var extraDim: Float = 0f
        set(value) {
            field = value
            rootView?.let { ExtraDim.cover(it, value) }
        }

    @Volatile
    var isShowing: Boolean = false
        private set

    /** Open, and not on its way out: what the next press of the button closes. */
    val staysOpen: Boolean get() = isShowing && !isHiding

    fun show(
        blurPercent: Int,
        backgroundTransparencyPercent: Int,
        dualModeTouchLocked: Boolean,
        immediate: Boolean = false,
        onFailed: (() -> Unit)? = null,
    ) {
        runOnMain {
            if (isShowing && !isHiding) {
                updateBackdropBlur(blurPercent, backgroundTransparencyPercent)
                return@runOnMain
            }
            val leaving = rootView.takeIf { isHiding && !immediate }
            if (leaving != null) {
                turnAround(leaving, blurPercent, backgroundTransparencyPercent, dualModeTouchLocked)
                return@runOnMain
            }
            Words.recheck()
            if (isHiding) {
                cancelAnimations()
                detachImmediatelyInternal(restoreTouchLock = false)
            }

            // First, because the keyboard leaves a lock it lifted to the panel: every way out below puts it back.
            bypassTouchLock(dualModeTouchLocked)

            val display4 = resolveBottomDisplay() ?: run {
                Log.w(TAG, "Display ${Thor.BOTTOM_DISPLAY} unavailable; cannot show panel overlay")
                restoreTouchLockIfBypassed(dualModeTouchLocked)
                onFailed?.invoke()
                return@runOnMain
            }
            val size = realSize(display4, THOR_SIZE)
            displayWidthPx = size.first
            displayHeightPx = size.second

            val displayContext = context.applicationContext.createDisplayContext(display4)
            val wm = displayContext.getSystemService(WindowManager::class.java) ?: run {
                restoreTouchLockIfBypassed(dualModeTouchLocked)
                onFailed?.invoke()
                return@runOnMain
            }
            windowManager = wm

            // Ensure privileged window session proxy is installed before attaching type 2021.
            bridge.installWindowSessionProxy()

            val normalizedDensity = ThorMetrics.normalizedDensity(displayWidthPx, displayHeightPx)
            val targetBlurPx = ThorMetrics.effectiveBlurRadiusPx(
                blurPercent = blurPercent,
                backgroundTransparencyPercent = backgroundTransparencyPercent,
                normalizedDensity = normalizedDensity,
            )

            val initialBlurPx = if (immediate) targetBlurPx else 0
            val lp = buildOverlayLayoutParams(
                widthPx = displayWidthPx,
                heightPx = displayHeightPx,
                windowType = TYPE_BOOT_PROGRESS,
                blurRadiusPx = initialBlurPx,
                animatingBlurIn = !immediate && targetBlurPx > 0,
            )

            val owner = OverlayLifecycleOwner()
            owner.onCreate()
            val composeView = ComposeView(displayContext).apply {
                isFocusable = false
                isFocusableInTouchMode = false
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                setViewTreeLifecycleOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setViewTreeViewModelStoreOwner(owner)
                setContent {
                    val state by uiState.collectAsState()
                    val media = if (state.mediaEnabled && !state.setupPreviewActive && !state.edit.active) {
                        val sessions = remember { PanelMedia(displayContext) }
                        DisposableEffect(sessions) {
                            sessions.start()
                            onDispose { sessions.stop() }
                        }
                        sessions
                    } else null
                    val track = media?.track
                    InLanguage {
                        ThorPanelScreen(
                            media = track,
                            onMediaCommand = { media?.command(it) },
                            state = state,
                            callbacks = callbacks,
                        )
                    }
                }
            }

            ExtraDim.cover(composeView, extraDim)

            val attached = attachPreferringPrivilegedType(wm, composeView, lp, TAG, "Panel overlay")
            if (!attached) {
                owner.onDestroy()
                restoreTouchLockIfBypassed(dualModeTouchLocked)
                onFailed?.invoke()
                return@runOnMain
            }

            owner.onResume()

            rootView = composeView
            layoutParams = lp
            lifecycleOwner = owner
            currentBlurPx = initialBlurPx
            isHiding = false
            isShowing = true
            sizeWatch.start(size)
            onVisibilityChanged(true)

            if (immediate) {
                composeView.translationY = 0f
                composeView.alpha = 1f
                currentBlurPx = targetBlurPx
            } else {
                val startTranslationY = displayHeightPx * SLIDE_FRACTION
                composeView.translationY = startTranslationY
                composeView.alpha = 0f
                composeView.onFirstPicture {
                    // It can be on its way out again by now.
                    if (rootView === composeView && !isHiding) slideIn(composeView, targetBlurPx)
                }
            }
        }
    }

    private fun slideIn(view: View, targetBlurPx: Int) {
        view.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(TRANSITION_DURATION_MS)
            .setInterpolator(DecelerateInterpolator())
            .withLayer()
            .start()
        if (targetBlurPx != currentBlurPx) animateBlur(fromPx = currentBlurPx, toPx = targetBlurPx, opening = true)
    }

    /** Asked for again on its way out: it comes back from where it is, as it was. */
    private fun turnAround(view: View, blurPercent: Int, backgroundTransparencyPercent: Int, dualModeTouchLocked: Boolean) {
        cancelAnimations()
        isHiding = false
        if (dualModeTouchLocked != touchLockBypassed) bypassTouchLock(dualModeTouchLocked)
        slideIn(
            view,
            ThorMetrics.effectiveBlurRadiusPx(
                blurPercent = blurPercent,
                backgroundTransparencyPercent = backgroundTransparencyPercent,
                normalizedDensity = ThorMetrics.normalizedDensity(displayWidthPx, displayHeightPx),
            ),
        )
    }

    /** While the panel is open the bottom screen takes touches, also with the touch lock on. */
    private fun bypassTouchLock(locked: Boolean) {
        touchLockBypassed = locked
        onTouchLockBypassChanged(locked)
        if (!locked) return
        ipcExecutor.execute {
            bridge.setSystemProperty(
                ThorSystemControls.PROP_TEMP_DISABLED_TOUCH,
                ThorSystemControls.TOUCH_ENABLE_BOTH,
            )
        }
    }

    fun hide(
        immediate: Boolean = false,
        shouldRestoreTouchLock: () -> Boolean = { true },
    ) {
        runOnMain {
            val view = rootView ?: return@runOnMain
            if (!isShowing && !isHiding) return@runOnMain
            // A repeated animated hide leaves the running exit animation alone: its end listener detaches.
            if (!immediate && isHiding) return@runOnMain

            cancelAnimations()

            if (immediate) {
                detachImmediatelyInternal(restoreTouchLock = shouldRestoreTouchLock())
                return@runOnMain
            }

            isHiding = true

            val endTranslationY = displayHeightPx * SLIDE_FRACTION
            if (currentBlurPx > 0) {
                animateBlur(fromPx = currentBlurPx, toPx = 0, opening = false)
            }

            view.animate()
                .translationY(endTranslationY)
                .alpha(0f)
                .setDuration(TRANSITION_DURATION_MS)
                .setInterpolator(AccelerateInterpolator())
                .withLayer()
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        view.animate().setListener(null)
                        detachImmediatelyInternal(restoreTouchLock = shouldRestoreTouchLock())
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        view.animate().setListener(null)
                    }
                })
                .start()
        }
    }

    fun updateBackdropBlur(blurPercent: Int, backgroundTransparencyPercent: Int) {
        runOnMain {
            val wm = windowManager ?: return@runOnMain
            val view = rootView ?: return@runOnMain
            val lp = layoutParams ?: return@runOnMain
            if (!isShowing || isHiding) return@runOnMain

            blurAnimator?.cancel()
            blurAnimator = null

            val normalizedDensity = ThorMetrics.normalizedDensity(displayWidthPx, displayHeightPx)
            val targetBlurPx = ThorMetrics.effectiveBlurRadiusPx(
                blurPercent = blurPercent,
                backgroundTransparencyPercent = backgroundTransparencyPercent,
                normalizedDensity = normalizedDensity,
            )
            if (targetBlurPx == currentBlurPx && lp.dimAmount == 0f) return@runOnMain
            applyBlurToLayoutParams(lp, targetBlurPx, animatingBlurIn = false)
            currentBlurPx = targetBlurPx
            runCatching { wm.updateViewLayout(view, lp) }
        }
    }

    fun onScreenOff(shouldRestoreTouchLock: () -> Boolean = { true }) {
        hide(immediate = true, shouldRestoreTouchLock = shouldRestoreTouchLock)
    }

    /** Frees graphics memory while the panel is closed. An open panel stays: a heavy game brings memory low all the time. */
    fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && !isShowing) trimHwuiMemory()
    }

    private fun animateBlur(fromPx: Int, toPx: Int, opening: Boolean) {
        blurAnimator?.cancel()
        val animator = ValueAnimator.ofInt(fromPx, toPx).apply {
            duration = TRANSITION_DURATION_MS
            interpolator = if (opening) DecelerateInterpolator() else AccelerateInterpolator()
            addUpdateListener { anim ->
                val value = anim.animatedValue as Int
                if (value == currentBlurPx) return@addUpdateListener
                // Quantize intermediate blur steps (<=5 steps over 200 ms) to avoid WMS relayout IPC stalls during open/close.
                val minStep = maxOf(6, kotlin.math.abs(toPx - fromPx) / 5)
                if (value != toPx && kotlin.math.abs(value - currentBlurPx) < minStep) return@addUpdateListener
                val wm = windowManager ?: return@addUpdateListener
                val view = rootView ?: return@addUpdateListener
                val lp = layoutParams ?: return@addUpdateListener
                applyBlurToLayoutParams(lp, value, animatingBlurIn = opening)
                currentBlurPx = value
                runCatching { wm.updateViewLayout(view, lp) }
            }
        }
        blurAnimator = animator
        animator.start()
    }

    private fun cancelAnimations() {
        rootView?.animate()?.setListener(null)?.cancel()
        blurAnimator?.cancel()
        blurAnimator = null
    }

    private fun detachImmediatelyInternal(restoreTouchLock: Boolean) {
        val wm = windowManager
        val view = rootView
        val owner = lifecycleOwner
        sizeWatch.stop()

        rootView = null
        layoutParams = null
        lifecycleOwner = null
        windowManager = null
        currentBlurPx = 0
        isHiding = false
        val wasShowing = isShowing
        isShowing = false

        if (wm != null && view != null) {
            runCatching { wm.removeViewImmediate(view) }
        }
        owner?.onDestroy()

        if (restoreTouchLock) {
            restoreTouchLockIfBypassed(stillTouchLocked = true)
        } else {
            touchLockBypassed = false
            onTouchLockBypassChanged(false)
        }

        if (wasShowing) {
            onVisibilityChanged(false)
            trimHwuiMemory()
        }
    }

    private fun onDisplaySize(width: Int, height: Int) {
        displayWidthPx = width
        displayHeightPx = height
        val lp = layoutParams ?: return
        lp.width = width
        lp.height = height
        runCatching { windowManager?.updateViewLayout(rootView, lp) }
    }

    private fun restoreTouchLockIfBypassed(stillTouchLocked: Boolean) {
        if (touchLockBypassed) {
            touchLockBypassed = false
            onTouchLockBypassChanged(false)
            if (stillTouchLocked) {
                ipcExecutor.execute {
                    bridge.setSystemProperty(
                        ThorSystemControls.PROP_TEMP_DISABLED_TOUCH,
                        ThorSystemControls.TOUCH_DISABLE_BOTTOM,
                    )
                }
            }
        }
    }

    private fun resolveBottomDisplay(): Display? {
        return displayManager?.getDisplay(Thor.BOTTOM_DISPLAY)
            ?: displayManager?.displays?.firstOrNull { it.displayId == Thor.BOTTOM_DISPLAY }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private class OverlayLifecycleOwner :
        LifecycleOwner,
        SavedStateRegistryOwner,
        ViewModelStoreOwner {
        private val lifecycleRegistry = LifecycleRegistry(this)
        private val savedStateController = SavedStateRegistryController.create(this)
        override val viewModelStore: ViewModelStore = ViewModelStore()

        override val lifecycle: Lifecycle get() = lifecycleRegistry
        override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

        fun onCreate() {
            savedStateController.performRestore(null)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        }

        fun onResume() {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        fun onDestroy() {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            viewModelStore.clear()
        }
    }

    companion object {
        private const val TAG = "PanelOverlayHost"
        private val THOR_SIZE = ThorMetrics.THOR_BOTTOM_WIDTH_PX to ThorMetrics.THOR_BOTTOM_HEIGHT_PX

        private fun defaultIpcExecutor(): Executor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "voima-overlay-ipc").apply { isDaemon = true }
            }

        const val TYPE_BOOT_PROGRESS: Int = 2021
        const val BLUR_DIM_KEEP_ALIVE: Float = 0.004f
        const val SLIDE_FRACTION: Float = 0.90f
        const val TRANSITION_DURATION_MS: Long = 200L

        const val EXTRA_OPEN_ASSISTANT_SETTINGS: String = "fi.voima.thor.extra.OPEN_ASSISTANT_SETTINGS"
        const val EXTRA_OPEN_APPEARANCE: String = "fi.voima.thor.extra.OPEN_APPEARANCE"
        const val EXTRA_OPEN_LIGHTS: String = "fi.voima.thor.extra.OPEN_LIGHTS"
        const val EXTRA_OPEN_POWER: String = "fi.voima.thor.extra.OPEN_POWER"
        const val EXTRA_OPEN_POWER_TUNE: String = "fi.voima.thor.extra.OPEN_POWER_TUNE"
        const val EXTRA_OPEN_FAN: String = "fi.voima.thor.extra.OPEN_FAN"
        const val EXTRA_OPEN_OVERLAY: String = "fi.voima.thor.extra.OPEN_OVERLAY"
        const val EXTRA_OPEN_SLEEP: String = "fi.voima.thor.extra.OPEN_SLEEP"
        const val EXTRA_OPEN_SWAP_SCREENS: String = "fi.voima.thor.extra.OPEN_SWAP_SCREENS"
        const val EXTRA_OPEN_PROBLEM_REPORT: String = "fi.voima.thor.extra.OPEN_PROBLEM_REPORT"

        @Suppress("DEPRECATION")
        const val BASE_OVERLAY_FLAGS: Int =
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_FULLSCREEN or
                WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE

        /**
         * Builds the Display 4 overlay [WindowManager.LayoutParams]:
         * - Exact Display 4 pixel dimensions (`1240×1080` default), NEVER `FLAG_LAYOUT_NO_LIMITS`.
         * - Includes `FLAG_NOT_FOCUSABLE` so opening the touch panel never steals gamepad focus
         *   from the top screen, plus `FLAG_ALT_FOCUSABLE_IM`.
         * - Sets `FLAG_BLUR_BEHIND | FLAG_DIM_BEHIND` with `dimAmount = 0.004f` when blur > 0 or
         *   animating blur in; clears both flags and sets `blurBehindRadius = 0`, `dimAmount = 0f`
         *   otherwise.
         */
        fun buildOverlayLayoutParams(
            widthPx: Int = ThorMetrics.THOR_BOTTOM_WIDTH_PX,
            heightPx: Int = ThorMetrics.THOR_BOTTOM_HEIGHT_PX,
            windowType: Int = TYPE_BOOT_PROGRESS,
            blurRadiusPx: Int = 0,
            animatingBlurIn: Boolean = false,
        ): WindowManager.LayoutParams {
            val lp = WindowManager.LayoutParams(
                widthPx,
                heightPx,
                windowType,
                BASE_OVERLAY_FLAGS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.CENTER
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                title = "VoimathorPanelOverlay"
            }
            applyBlurToLayoutParams(lp, blurRadiusPx, animatingBlurIn)
            return lp
        }

        fun applyBlurToLayoutParams(
            lp: WindowManager.LayoutParams,
            blurRadiusPx: Int,
            animatingBlurIn: Boolean,
        ) {
            val clampedRadius = blurRadiusPx.coerceAtLeast(0)
            if (clampedRadius > 0 || animatingBlurIn) {
                lp.flags = lp.flags or
                    WindowManager.LayoutParams.FLAG_BLUR_BEHIND or
                    WindowManager.LayoutParams.FLAG_DIM_BEHIND
                lp.blurBehindRadius = clampedRadius
                lp.dimAmount = BLUR_DIM_KEEP_ALIVE
            } else {
                lp.flags = lp.flags and
                    (WindowManager.LayoutParams.FLAG_BLUR_BEHIND or
                        WindowManager.LayoutParams.FLAG_DIM_BEHIND).inv()
                lp.blurBehindRadius = 0
                lp.dimAmount = 0f
            }
        }

        /**
         * Launches Voimathor's launcher activity onto Display 0 (top screen) with the supplied
         * boolean extra (default [EXTRA_OPEN_ASSISTANT_SETTINGS]), falling back to root
         * `am start --display 0` if direct `startActivity` fails.
         */
        fun launchActivityOnTopDisplay(
            context: Context,
            bridge: PanelPrivilegedBridge,
            booleanExtraKey: String = EXTRA_OPEN_ASSISTANT_SETTINGS,
        ): Boolean {
            val app = context.applicationContext
            val launchIntent = app.packageManager.getLaunchIntentForPackage(app.packageName)
                ?: Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    setPackage(app.packageName)
                }
            launchIntent.apply {
                putExtra(booleanExtraKey, true)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
                )
            }
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(Thor.TOP_DISPLAY).toBundle()
            val directOk = runCatching {
                app.startActivity(launchIntent, options)
                true
            }.getOrDefault(false)
            if (directOk) return true

            val component = launchIntent.component?.flattenToShortString()
                ?: "${app.packageName}/.ui.MainActivity"
            val cmd = "am start --display ${Thor.TOP_DISPLAY} " +
                "--activity-single-top --activity-exclude-from-recents " +
                "-n $component --ez $booleanExtraKey true"
            return bridge.runShellCommand(cmd).isSuccess
        }
    }
}

/** Gives back the graphics memory of windows that are gone. */
internal fun trimHwuiMemory() {
    runCatching {
        val wmg = Class.forName("android.view.WindowManagerGlobal")
        val instance = wmg.getMethod("getInstance").invoke(null)
        wmg.getMethod("trimMemory", Int::class.javaPrimitiveType)
            .invoke(instance, ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
    }
}
