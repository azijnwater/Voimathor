package fi.voima.thor.panel.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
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

    /** Returns true if a cover tap at [nowMs] should wake both displays out of OLED-off mode. */
    fun shouldWakeOnCoverTap(nowMs: Long, graceMs: Long = WAKE_GRACE_MS): Boolean =
        shouldWakeOnInput(nowMs, graceMs)

    /** On real Android sleep, clear temporary OLED-off mode so waking the device never stays black. */
    fun onSystemScreenOff(): DisplayBlankingState =
        if (displaysOff) copy(displaysOff = false, displaysOffSinceMs = 0L) else this

    /**
     * Expected `sys.temp.disabled.touch` value for this blanking state.
     *
     * During temporary [displaysOff] mode, both displays MUST keep touch enabled (`"0,0"`) so
     * either screen's black cover overlay can receive tap-to-wake (the cover consumes all touches
     * to block accidental taps on underlying apps). Outside [displaysOff], single-screen modes
     * disable touch on the blanked display and Dual mode respects [touchLock].
     */
    fun expectedTouchProperty(touchLock: Boolean = false): String = when {
        displaysOff -> ThorSystemControls.TOUCH_ENABLE_BOTH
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
 * - Fades alpha `0 -> 1` over `200 ms` before setting display brightness to `-1.0f`, and restores
 *   saved brightness before fading `1 -> 0` over `200 ms` and removing the view.
 * - Restores saved brightness on device sleep (`onScreenOff`) and re-asserts single-screen blanking
 *   on wake (`onScreenOn`); temporary dual-display OLED-off mode is cleared on real sleep so waking
 *   the device never leaves both screens black.
 */
class ScreenBlankingHost(
    private val context: Context,
    private val bridge: PanelPrivilegedBridge,
    private val ipcExecutor: Executor = defaultIpcExecutor(),
    private val onDisplaysOffChanged: ((Boolean) -> Unit)? = null,
    private val isTouchLocked: () -> Boolean = { false },
    private val nowElapsedMs: () -> Long = SystemClock::elapsedRealtime,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val displayManager = context.applicationContext.getSystemService(DisplayManager::class.java)

    private var topEntry: BlankWindowEntry? = null
    private var bottomEntry: BlankWindowEntry? = null

    @Volatile private var savedTopBrightness: Float = DEFAULT_RESTORE_BRIGHTNESS
    @Volatile private var savedBottomBrightness: Float = DEFAULT_RESTORE_BRIGHTNESS
    @Volatile private var state: DisplayBlankingState = DisplayBlankingState()

    val isTopBlanked: Boolean get() = topEntry != null
    val isBottomBlanked: Boolean get() = bottomEntry != null
    val isDisplaysOff: Boolean get() = state.displaysOff

    /** Updates the cached restore brightness for a blanked display without waking it. */
    fun updateSavedBrightness(displayId: Int, linear: Float) {
        if (linear > MIN_VALID_BRIGHTNESS) {
            if (displayId == Thor.TOP_DISPLAY) {
                savedTopBrightness = linear
            } else if (displayId == Thor.BOTTOM_DISPLAY) {
                savedBottomBrightness = linear
            }
        }
    }

    /** Applies blanking overlays to match [displayMode] (`0`=Dual, `1`=Top only, `2`=Bottom only). */
    fun applyDisplayMode(displayMode: Int) {
        runOnMain {
            updateState(state.withDisplayMode(displayMode))
            syncBlankingWindows()
        }
    }

    /**
     * Turns both OLED displays off (`off = true`) while keeping Android awake, or restores the
     * previous [DisplayBlankingState.displayMode] (`off = false`).
     */
    fun setDisplaysOff(off: Boolean) {
        runOnMain {
            updateState(state.withDisplaysOff(off, nowElapsedMs()))
            syncBlankingWindows()
        }
    }

    /** On device sleep, clear temporary OLED-off mode and restore saved brightness prior to sleep so displays never stick at `-1.0f`. */
    fun onScreenOff() {
        runOnMain {
            if (state.displaysOff) {
                updateState(state.onSystemScreenOff())
                if (!state.shouldBlankTop) removeEntryImmediate(Thor.TOP_DISPLAY)
                if (!state.shouldBlankBottom) removeEntryImmediate(Thor.BOTTOM_DISPLAY)
            }
            val restoreTop = topEntry != null
            val restoreBottom = bottomEntry != null
            if (!restoreTop && !restoreBottom) return@runOnMain
            val topTarget = safeRestoreBrightness(savedTopBrightness)
            val bottomTarget = safeRestoreBrightness(savedBottomBrightness)
            ipcExecutor.execute {
                if (restoreTop) {
                    bridge.setDisplayBrightness(Thor.TOP_DISPLAY, topTarget)
                }
                if (restoreBottom) {
                    bridge.setDisplayBrightness(Thor.BOTTOM_DISPLAY, bottomTarget)
                }
            }
        }
    }

    /** On device wake, re-assert blanked hardware state and `-1.0f` brightness if in single-screen mode. */
    fun onScreenOn() {
        runOnMain {
            when (state.displayMode) {
                ThorSystemControls.DISPLAY_MODE_TOP_ONLY -> {
                    if (bottomEntry == null) {
                        blankDisplay(Thor.BOTTOM_DISPLAY)
                    } else {
                        ipcExecutor.execute {
                            bridge.setBottomScreenBlanked(blank = true, showCoverWindow = true)
                            bridge.setDisplayBrightness(Thor.BOTTOM_DISPLAY, BRIGHTNESS_OFF)
                        }
                    }
                }
                ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY -> {
                    if (topEntry == null) {
                        blankDisplay(Thor.TOP_DISPLAY)
                    } else {
                        ipcExecutor.execute {
                            bridge.setTopScreenBlanked(blank = true, showCoverWindow = true)
                            bridge.setDisplayBrightness(Thor.TOP_DISPLAY, BRIGHTNESS_OFF)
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
            val touchProp = next.expectedTouchProperty(touchLock = isTouchLocked())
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
            }
        }
    }

    private fun syncBlankingWindows() {
        if (state.shouldBlankTop) {
            blankDisplay(Thor.TOP_DISPLAY)
        } else {
            unblankDisplay(Thor.TOP_DISPLAY)
        }
        if (state.shouldBlankBottom) {
            blankDisplay(Thor.BOTTOM_DISPLAY)
        } else {
            unblankDisplay(Thor.BOTTOM_DISPLAY)
        }
    }

    private fun blankDisplay(displayId: Int) {
        val existing = if (displayId == Thor.TOP_DISPLAY) topEntry else bottomEntry
        if (existing != null) return

        val display = displayManager?.getDisplay(displayId) ?: return
        val displayContext = context.applicationContext.createDisplayContext(display)
        val wm = displayContext.getSystemService(WindowManager::class.java) ?: return

        // Snapshot current brightness off the main thread; serial executor guarantees this
        // completes before the fade-in end callback writes BRIGHTNESS_OFF, and also updates the
        // worker's saved brightness so binder-death recovery restores the exact pre-blank level.
        ipcExecutor.execute {
            val currentBrightness = bridge.getDisplayBrightnessInfo(displayId)?.brightness
            if (currentBrightness != null && currentBrightness > MIN_VALID_BRIGHTNESS) {
                if (displayId == Thor.TOP_DISPLAY) {
                    savedTopBrightness = currentBrightness
                } else {
                    savedBottomBrightness = currentBrightness
                }
                bridge.updateSavedDisplayBrightness(displayId, currentBrightness)
            }
        }

        bridge.installWindowSessionProxy()

        val (w, h) = resolveDisplayRealSize(display, displayId)
        val lp = if (displayId == Thor.TOP_DISPLAY) {
            buildTopBlankingLayoutParams(TYPE_BOOT_PROGRESS)
        } else {
            buildBottomBlankingLayoutParams(w, h, TYPE_BOOT_PROGRESS)
        }

        val view = createBlankingView(displayContext, w, h).apply {
            alpha = 0f
        }

        val attached = attachPreferringPrivilegedType(wm, view, lp, TAG, "Blanking cover (${lp.title})")
        if (!attached) return

        applyImmersiveSystemBars(view)
        val entry = BlankWindowEntry(wm = wm, view = view)
        if (displayId == Thor.TOP_DISPLAY) {
            topEntry = entry
        } else {
            bottomEntry = entry
        }

        view.animate()
            .alpha(1f)
            .setDuration(FADE_DURATION_MS)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    view.animate().setListener(null)
                    if (displayId == Thor.TOP_DISPLAY && topEntry === entry) {
                        ipcExecutor.execute {
                            bridge.setTopScreenBlanked(blank = true, showCoverWindow = true)
                            bridge.setDisplayBrightness(Thor.TOP_DISPLAY, BRIGHTNESS_OFF)
                        }
                    } else if (displayId == Thor.BOTTOM_DISPLAY && bottomEntry === entry) {
                        ipcExecutor.execute {
                            bridge.setBottomScreenBlanked(blank = true, showCoverWindow = true)
                            bridge.setDisplayBrightness(Thor.BOTTOM_DISPLAY, BRIGHTNESS_OFF)
                        }
                    }
                }
            })
            .start()
    }

    private fun unblankDisplay(displayId: Int) {
        val entry = if (displayId == Thor.TOP_DISPLAY) topEntry else bottomEntry
        if (entry == null) return

        if (displayId == Thor.TOP_DISPLAY) {
            topEntry = null
            val restore = safeRestoreBrightness(savedTopBrightness)
            ipcExecutor.execute {
                bridge.setTopScreenBlanked(blank = false, showCoverWindow = false)
                bridge.setDisplayBrightness(Thor.TOP_DISPLAY, restore)
            }
        } else {
            bottomEntry = null
            val restore = safeRestoreBrightness(savedBottomBrightness)
            ipcExecutor.execute {
                bridge.setBottomScreenBlanked(blank = false, showCoverWindow = false)
                bridge.setDisplayBrightness(Thor.BOTTOM_DISPLAY, restore)
            }
        }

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
            bottomEntry.also { bottomEntry = null }
        } ?: return

        entry.view.animate().setListener(null).cancel()
        runCatching { entry.wm.removeViewImmediate(entry.view) }
        if (displayId == Thor.TOP_DISPLAY) {
            val restore = safeRestoreBrightness(savedTopBrightness)
            ipcExecutor.execute {
                bridge.setTopScreenBlanked(blank = false, showCoverWindow = false)
                bridge.setDisplayBrightness(Thor.TOP_DISPLAY, restore)
            }
        } else {
            val restore = safeRestoreBrightness(savedBottomBrightness)
            ipcExecutor.execute {
                bridge.setBottomScreenBlanked(blank = false, showCoverWindow = false)
                bridge.setDisplayBrightness(Thor.BOTTOM_DISPLAY, restore)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun createBlankingView(displayContext: Context, widthPx: Int, heightPx: Int): View {
        return View(displayContext).apply {
            setBackgroundColor(Color.BLACK)
            isFocusable = true
            isFocusableInTouchMode = true
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_UP && state.shouldWakeOnInput(nowElapsedMs())) {
                    setDisplaysOff(false)
                }
                true
            }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN &&
                    keyCode != KeyEvent.KEYCODE_POWER &&
                    state.shouldWakeOnInput(nowElapsedMs())
                ) {
                    setDisplaysOff(false)
                    true
                } else {
                    false
                }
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

    @Suppress("DEPRECATION")
    private fun resolveDisplayRealSize(display: Display, displayId: Int): Pair<Int, Int> {
        val pt = Point()
        val fallback = if (displayId == Thor.TOP_DISPLAY) {
            TOP_WIDTH_PX to TOP_HEIGHT_PX
        } else {
            ThorMetrics.THOR_BOTTOM_WIDTH_PX to ThorMetrics.THOR_BOTTOM_HEIGHT_PX
        }
        return runCatching {
            display.getRealSize(pt)
            if (pt.x > 0 && pt.y > 0) pt.x to pt.y else fallback
        }.getOrDefault(fallback)
    }

    private fun safeRestoreBrightness(saved: Float): Float =
        if (saved > MIN_VALID_BRIGHTNESS) saved.coerceIn(0.01f, 1f) else DEFAULT_RESTORE_BRIGHTNESS

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private data class BlankWindowEntry(
        val wm: WindowManager,
        val view: View,
    )

    companion object {
        private const val TAG = "ScreenBlankingHost"

        private fun defaultIpcExecutor(): Executor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "voima-blanking-ipc").apply { isDaemon = true }
            }
        const val TYPE_BOOT_PROGRESS: Int = 2021
        const val FADE_DURATION_MS: Long = 200L
        const val BRIGHTNESS_OFF: Float = -1.0f
        const val MIN_VALID_BRIGHTNESS: Float = 0.01f
        const val DEFAULT_RESTORE_BRIGHTNESS: Float = 0.4f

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
                    WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS,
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
                    WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS,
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
