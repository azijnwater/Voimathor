package fi.voima.thor.panel.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import fi.voima.thor.core.PanelEvents
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.root.PanelPrivilegedBridge
import fi.voima.thor.panel.theme.ThorMetrics
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Pure state machine governing which displays should be OLED-blanked given the current
 * [displayMode] (`0`=Dual, `1`=Top-only, `2`=Bottom-only) and temporary [displaysOff] OLED
 * protection toggle (both displays off while Android stays awake).
 */
data class DisplayBlankingState(
    val displayMode: Int = ThorSystemControls.DISPLAY_MODE_DUAL,
    val displaysOff: Boolean = false,
    val displaysOffSinceMs: Long = 0L,
) {
    val shouldBlankTop: Boolean
        get() = displaysOff || displayMode == ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY

    val shouldBlankBottom: Boolean
        get() = displaysOff || displayMode == ThorSystemControls.DISPLAY_MODE_TOP_ONLY

    fun withDisplayMode(mode: Int): DisplayBlankingState =
        copy(displayMode = mode, displaysOff = false, displaysOffSinceMs = 0L)

    fun withDisplaysOff(off: Boolean, nowMs: Long): DisplayBlankingState =
        if (off) {
            if (displaysOff) this else copy(displaysOff = true, displaysOffSinceMs = nowMs)
        } else {
            copy(displaysOff = false, displaysOffSinceMs = 0L)
        }

    /** Returns true if a cover tap or hardware/gamepad button press at [nowMs] should wake both displays out of OLED-off mode. */
    fun shouldWakeOnInput(nowMs: Long, graceMs: Long = WAKE_GRACE_MS): Boolean =
        displaysOff && (nowMs - displaysOffSinceMs >= graceMs)

    /** On real Android sleep, clear temporary OLED-off mode so waking the device never stays black. */
    fun onSystemScreenOff(): DisplayBlankingState =
        if (displaysOff) copy(displaysOff = false, displaysOffSinceMs = 0L) else this

    /**
     * Expected `sys.temp.disabled.touch` value for this blanking state.
     *
     * During temporary [displaysOff] mode, both displays MUST keep touch enabled (`"0,0"`) so
     * either screen's black cover overlay can receive tap-to-wake (the cover consumes all touches
     * to block accidental taps on underlying apps). Outside [displaysOff], single-screen modes
     * disable touch on the blanked display and Dual mode respects [touchLock]. A bottom screen that went off
     * because it was [bottomUnused] still feels a touch, unless the touch lock is on.
     */
    fun expectedTouchProperty(touchLock: Boolean = false, bottomUnused: Boolean = false): String = when {
        displaysOff || bottomUnused -> ThorSystemControls.TOUCH_ENABLE_BOTH
        displayMode == ThorSystemControls.DISPLAY_MODE_TOP_ONLY -> ThorSystemControls.TOUCH_DISABLE_BOTTOM
        displayMode == ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY -> ThorSystemControls.TOUCH_DISABLE_TOP
        touchLock -> ThorSystemControls.TOUCH_DISABLE_BOTTOM
        else -> ThorSystemControls.TOUCH_ENABLE_BOTH
    }

    companion object {
        /** Grace period after activating "Turn off displays" so the activating tap cannot wake immediately. */
        const val WAKE_GRACE_MS: Long = 400L
    }
}

/**
 * Manages the solid `#FF000000` screen-blanking cover overlays on Display 0 (Top screen, Mode 2)
 * and Display 4 (Bottom screen, Mode 1), plus temporary dual-display OLED protection ("Turn off
 * displays", both Display 0 and Display 4 off while Android stays awake), coordinated with
 * [PanelPrivilegedBridge].
 *
 * - Top blanking window (Display 0): `MATCH_PARENT × MATCH_PARENT`, includes `FLAG_LAYOUT_NO_LIMITS`,
 *   title `"primaryScreenTopLayout"`.
 * - Bottom blanking window (Display 4): exact `1240×1080` px, **never** `FLAG_LAYOUT_NO_LIMITS`,
 *   title `"secondaryScreenBottomLayout"`.
 * - Fades alpha `0 -> 1` over `200 ms`, then marks the screen blanked through the bridge; unblanking
 *   clears that mark and fades `1 -> 0` over `200 ms` before removing the view. Display brightness is
 *   left alone: Android rejects a negative brightness, so only the black cover hides the screen.
 * - Re-asserts single-screen blanking on wake (`onScreenOn`); temporary dual-display OLED-off mode is
 *   cleared on real sleep (`onScreenOff`) so waking the device never leaves both screens black.
 */
class ScreenBlankingHost(
    private val context: Context,
    private val bridge: PanelPrivilegedBridge,
    private val ipcExecutor: Executor = defaultIpcExecutor(),
    private val onDisplaysOffChanged: ((Boolean) -> Unit)? = null,
    private val isTouchLocked: () -> Boolean = { false },
    private val isBottomUnused: () -> Boolean = { false },
    /** A tap on the cover of one screen that is off. Only a screen that still feels touches gets one. */
    private val onCoverTapped: () -> Unit = {},
    private val onWokenByKey: () -> Unit = {},
    private val nowElapsedMs: () -> Long = SystemClock::elapsedRealtime,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val displayManager = context.applicationContext.getSystemService(DisplayManager::class.java)

    private var topEntry: BlankWindowEntry? = null
    private var bottomEntry: BlankWindowEntry? = null

    // The top cover fills its screen by itself.
    private val bottomSize = DisplaySizeWatch(displayManager, Thor.BOTTOM_DISPLAY, BOTTOM_SIZE) { w, h ->
        bottomEntry?.let { e ->
            val lp = e.view.layoutParams as? WindowManager.LayoutParams ?: return@let
            lp.width = w
            lp.height = h
            runCatching { e.wm.updateViewLayout(e.view, lp) }
        }
    }

    @Volatile private var state: DisplayBlankingState = DisplayBlankingState()

    val isTopBlanked: Boolean get() = topEntry != null
    val isBottomBlanked: Boolean get() = bottomEntry != null
    val isDisplaysOff: Boolean get() = state.displaysOff

    /** Applies blanking overlays to match [displayMode] (`0`=Dual, `1`=Top only, `2`=Bottom only). */
    fun applyDisplayMode(displayMode: Int, onAttachFailed: ((Int) -> Unit)? = null) {
        runOnMain {
            updateState(state.withDisplayMode(displayMode))
            val ok = syncBlankingWindows()
            if (!ok) {
                onAttachFailed?.invoke(displayMode)
            }
        }
    }

    /**
     * Turns both OLED displays off (`off = true`) while keeping Android awake, or restores the
     * previous [DisplayBlankingState.displayMode] (`off = false`).
     */
    fun setDisplaysOff(off: Boolean, onResult: ((Boolean) -> Unit)? = null) {
        runOnMain {
            if (!off) {
                updateState(state.withDisplaysOff(false, nowElapsedMs()))
                syncBlankingWindows()
                onResult?.invoke(true)
                return@runOnMain
            }
            val prevState = state
            val hadTop = topEntry != null
            val hadBottom = bottomEntry != null
            updateState(state.withDisplaysOff(true, nowElapsedMs()))
            val topOk = blankDisplay(Thor.TOP_DISPLAY)
            val bottomOk = if (topOk) blankDisplay(Thor.BOTTOM_DISPLAY) else false
            if (!topOk || !bottomOk) {
                if (!hadTop) removeEntryImmediate(Thor.TOP_DISPLAY)
                if (!hadBottom) removeEntryImmediate(Thor.BOTTOM_DISPLAY)
                updateState(prevState)
                onResult?.invoke(false)
            } else {
                onResult?.invoke(true)
            }
        }
    }

    /** On device sleep, clear temporary OLED-off mode so waking the device never stays black. */
    fun onScreenOff() {
        runOnMain {
            if (state.displaysOff) {
                updateState(state.onSystemScreenOff())
                if (!state.shouldBlankTop) removeEntryImmediate(Thor.TOP_DISPLAY)
                if (!state.shouldBlankBottom) removeEntryImmediate(Thor.BOTTOM_DISPLAY)
            }
        }
    }

    /** On device wake, re-assert the blanked hardware state if in single-screen mode. */
    fun onScreenOn() {
        runOnMain {
            when (state.displayMode) {
                ThorSystemControls.DISPLAY_MODE_TOP_ONLY -> {
                    val entry = bottomEntry
                    if (entry == null) {
                        blankDisplay(Thor.BOTTOM_DISPLAY)
                    } else {
                        ipcExecutor.execute {
                            bridge.setBottomScreenBlanked(blank = true, showCoverWindow = !entry.privileged)
                        }
                    }
                }
                ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY -> {
                    val entry = topEntry
                    if (entry == null) {
                        blankDisplay(Thor.TOP_DISPLAY)
                    } else {
                        ipcExecutor.execute {
                            bridge.setTopScreenBlanked(blank = true, showCoverWindow = !entry.privileged)
                        }
                    }
                }
            }
        }
    }

    /** Immediately removes any active blanking overlays without animation (e.g. service teardown). */
    fun releaseAll() {
        runOnMain {
            updateState(state.withDisplaysOff(false, 0L))
            removeEntryImmediate(Thor.TOP_DISPLAY)
            removeEntryImmediate(Thor.BOTTOM_DISPLAY)
        }
    }

    private fun updateState(next: DisplayBlankingState) {
        val prevOff = state.displaysOff
        state = next
        if (prevOff != next.displaysOff) {
            PanelEvents.record("Displays", if (next.displaysOff) "off" else "on")
            val touchProp = next.expectedTouchProperty(touchLock = isTouchLocked(), bottomUnused = isBottomUnused())
            val wakeOnKey = next.displaysOff
            ipcExecutor.execute {
                bridge.setSystemProperty(ThorSystemControls.PROP_TEMP_DISABLED_TOUCH, touchProp)
                bridge.setDisplayWakeOnKey(wakeOnKey, if (wakeOnKey) ::onHardwareKeyWake else null)
            }
            onDisplaysOffChanged?.invoke(next.displaysOff)
        }
    }

    private fun onHardwareKeyWake() {
        runOnMain {
            if (state.shouldWakeOnInput(nowElapsedMs())) {
                setDisplaysOff(false)
                onWokenByKey()
            }
        }
    }

    private fun syncBlankingWindows(): Boolean {
        var ok = true
        if (state.shouldBlankTop) {
            if (!blankDisplay(Thor.TOP_DISPLAY)) ok = false
        } else {
            unblankDisplay(Thor.TOP_DISPLAY)
        }
        if (state.shouldBlankBottom) {
            if (!blankDisplay(Thor.BOTTOM_DISPLAY)) ok = false
        } else {
            unblankDisplay(Thor.BOTTOM_DISPLAY)
        }
        return ok
    }

    private fun blankDisplay(displayId: Int): Boolean {
        val existing = if (displayId == Thor.TOP_DISPLAY) topEntry else bottomEntry
        if (existing != null) return true

        val display = displayManager?.getDisplay(displayId) ?: return false
        val displayContext = context.applicationContext.createDisplayContext(display)
        val wm = displayContext.getSystemService(WindowManager::class.java) ?: return false

        bridge.installWindowSessionProxy()
        // The worker adds its own cover once this one has faded in.
        bridge.worker.startAhead()

        val size = realSize(display, if (displayId == Thor.TOP_DISPLAY) TOP_WIDTH_PX to TOP_HEIGHT_PX else BOTTOM_SIZE)
        val (w, h) = size
        val lp = if (displayId == Thor.TOP_DISPLAY) {
            buildTopBlankingLayoutParams(TYPE_BOOT_PROGRESS)
        } else {
            buildBottomBlankingLayoutParams(w, h, TYPE_BOOT_PROGRESS)
        }

        // Only a window context always has its own screen's bounds, and the top cover takes its size from those. Android makes none
        // for the privileged type.
        val windowContext = displayContext.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        val view = createBlankingView(windowContext, w, h).apply {
            alpha = 0f
        }

        val attached = attachPreferringPrivilegedType(wm, view, lp, TAG, "Blanking cover (${lp.title})")
        if (!attached) return false

        applyImmersiveSystemBars(view)
        val entry = BlankWindowEntry(wm = wm, view = view, privileged = lp.type == TYPE_BOOT_PROGRESS)
        if (displayId == Thor.TOP_DISPLAY) {
            topEntry = entry
        } else {
            bottomEntry = entry
            bottomSize.start(size)
        }

        view.animate()
            .alpha(1f)
            .setDuration(FADE_DURATION_MS)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    view.animate().setListener(null)
                    // Switch to OPAQUE once fully faded in so SurfaceFlinger culls everything beneath in HWC (DEVICE)
                    // without blending, and skip the worker's redundant software cover when our own window is type 2021.
                    if ((displayId == Thor.TOP_DISPLAY && topEntry === entry) ||
                        (displayId == Thor.BOTTOM_DISPLAY && bottomEntry === entry)
                    ) {
                        setWindowFormat(entry, PixelFormat.OPAQUE)
                    }
                    if (displayId == Thor.TOP_DISPLAY && topEntry === entry) {
                        ipcExecutor.execute {
                            bridge.setTopScreenBlanked(blank = true, showCoverWindow = !entry.privileged)
                        }
                    } else if (displayId == Thor.BOTTOM_DISPLAY && bottomEntry === entry) {
                        ipcExecutor.execute {
                            bridge.setBottomScreenBlanked(blank = true, showCoverWindow = !entry.privileged)
                        }
                    }
                }
            })
            .start()
        return true
    }

    private fun unblankDisplay(displayId: Int) {
        val entry = if (displayId == Thor.TOP_DISPLAY) topEntry else bottomEntry
        if (entry == null) return

        if (displayId == Thor.TOP_DISPLAY) {
            topEntry = null
        } else {
            bottomEntry = null
            bottomSize.stop()
        }
        clearBlankedMark(displayId)
        setWindowFormat(entry, PixelFormat.TRANSLUCENT)

        entry.view.animate().setListener(null).cancel()
        entry.view.animate()
            .alpha(0f)
            .setDuration(FADE_DURATION_MS)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    entry.view.animate().setListener(null)
                    runCatching { entry.wm.removeViewImmediate(entry.view) }
                }
            })
            .start()
    }

    private fun removeEntryImmediate(displayId: Int) {
        val entry = if (displayId == Thor.TOP_DISPLAY) {
            topEntry.also { topEntry = null }
        } else {
            bottomEntry.also {
                bottomEntry = null
                bottomSize.stop()
            }
        } ?: return

        entry.view.animate().setListener(null).cancel()
        runCatching { entry.wm.removeViewImmediate(entry.view) }
        clearBlankedMark(displayId)
    }

    private fun clearBlankedMark(displayId: Int) {
        ipcExecutor.execute {
            if (displayId == Thor.TOP_DISPLAY) {
                bridge.setTopScreenBlanked(blank = false, showCoverWindow = false)
            } else {
                bridge.setBottomScreenBlanked(blank = false, showCoverWindow = false)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun createBlankingView(displayContext: Context, widthPx: Int, heightPx: Int): View {
        return View(displayContext).apply {
            setBackgroundColor(Color.BLACK)
            isFocusable = false
            isFocusableInTouchMode = false
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    if (!state.displaysOff) onCoverTapped() else if (state.shouldWakeOnInput(nowElapsedMs())) setDisplaysOff(false)
                }
                true
            }
            systemUiVisibility =
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            systemGestureExclusionRects = listOf(Rect(-widthPx, -heightPx, widthPx, heightPx))
        }
    }

    private fun applyImmersiveSystemBars(view: View) {
        runCatching {
            view.windowInsetsController?.apply {
                hide(
                    WindowInsets.Type.statusBars() or
                        WindowInsets.Type.navigationBars() or
                        WindowInsets.Type.systemBars(),
                )
                systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun setWindowFormat(entry: BlankWindowEntry, format: Int) {
        val lp = entry.view.layoutParams as? WindowManager.LayoutParams ?: return
        if (lp.format == format) return
        lp.format = format
        runCatching { entry.wm.updateViewLayout(entry.view, lp) }
    }

    private data class BlankWindowEntry(
        val wm: WindowManager,
        val view: View,
        val privileged: Boolean,
    )

    companion object {
        private const val TAG = "ScreenBlankingHost"
        private val BOTTOM_SIZE = ThorMetrics.THOR_BOTTOM_WIDTH_PX to ThorMetrics.THOR_BOTTOM_HEIGHT_PX

        private fun defaultIpcExecutor(): Executor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "voima-blanking-ipc").apply { isDaemon = true }
            }
        const val TYPE_BOOT_PROGRESS: Int = 2021
        const val FADE_DURATION_MS: Long = 200L

        const val TOP_WIDTH_PX: Int = 1920
        const val TOP_HEIGHT_PX: Int = 1080
        const val TITLE_TOP_BLANK: String = "primaryScreenTopLayout"
        const val TITLE_BOTTOM_BLANK: String = "secondaryScreenBottomLayout"

        @Suppress("DEPRECATION")
        fun buildTopBlankingLayoutParams(
            windowType: Int = TYPE_BOOT_PROGRESS,
        ): WindowManager.LayoutParams {
            return WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                windowType,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_FULLSCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.CENTER
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                title = TITLE_TOP_BLANK
            }
        }

        @Suppress("DEPRECATION")
        fun buildBottomBlankingLayoutParams(
            widthPx: Int = ThorMetrics.THOR_BOTTOM_WIDTH_PX,
            heightPx: Int = ThorMetrics.THOR_BOTTOM_HEIGHT_PX,
            windowType: Int = TYPE_BOOT_PROGRESS,
        ): WindowManager.LayoutParams {
            return WindowManager.LayoutParams(
                widthPx,
                heightPx,
                windowType,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_FULLSCREEN or
                    WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.CENTER
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                title = TITLE_BOTTOM_BLANK
            }
        }
    }
}
