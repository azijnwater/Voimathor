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
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.root.PanelPrivilegedBridge
import fi.voima.thor.panel.theme.ThorMetrics

/**
 * Manages the solid `#FF000000` screen-blanking cover overlays on Display 0 (Top screen, Mode 2)
 * and Display 4 (Bottom screen, Mode 1), coordinated with [PanelPrivilegedBridge].
 *
 * - Top blanking window (Display 0): `MATCH_PARENT × MATCH_PARENT`, includes `FLAG_LAYOUT_NO_LIMITS`,
 *   title `"primaryScreenTopLayout"`.
 * - Bottom blanking window (Display 4): exact `1240×1080` px, **never** `FLAG_LAYOUT_NO_LIMITS`,
 *   title `"secondaryScreenBottomLayout"`.
 * - Fades alpha `0 -> 1` over `200 ms` before setting display brightness to `-1.0f`, and restores
 *   saved brightness before fading `1 -> 0` over `200 ms` and removing the view.
 * - Restores saved brightness on device sleep (`onScreenOff`) and re-asserts blanking on wake
 *   (`onScreenOn`).
 */
class ScreenBlankingHost(
    private val context: Context,
    private val bridge: PanelPrivilegedBridge,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val displayManager = context.applicationContext.getSystemService(DisplayManager::class.java)

    private var topEntry: BlankWindowEntry? = null
    private var bottomEntry: BlankWindowEntry? = null

    private var savedTopBrightness: Float = DEFAULT_RESTORE_BRIGHTNESS
    private var savedBottomBrightness: Float = DEFAULT_RESTORE_BRIGHTNESS
    private var currentDisplayMode: Int = ThorSystemControls.DISPLAY_MODE_DUAL

    val isTopBlanked: Boolean get() = topEntry != null
    val isBottomBlanked: Boolean get() = bottomEntry != null

    /** Applies blanking overlays to match [displayMode] (`0`=Dual, `1`=Top only, `2`=Bottom only). */
    fun applyDisplayMode(displayMode: Int) {
        runOnMain {
            currentDisplayMode = displayMode
            when (displayMode) {
                ThorSystemControls.DISPLAY_MODE_TOP_ONLY -> {
                    unblankDisplay(Thor.TOP_DISPLAY)
                    blankDisplay(Thor.BOTTOM_DISPLAY)
                }
                ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY -> {
                    unblankDisplay(Thor.BOTTOM_DISPLAY)
                    blankDisplay(Thor.TOP_DISPLAY)
                }
                else -> {
                    unblankDisplay(Thor.TOP_DISPLAY)
                    unblankDisplay(Thor.BOTTOM_DISPLAY)
                }
            }
        }
    }

    /** On device sleep, restore saved brightness prior to sleep so displays never stick at `-1.0f`. */
    fun onScreenOff() {
        runOnMain {
            if (topEntry != null) {
                bridge.setDisplayBrightness(Thor.TOP_DISPLAY, safeRestoreBrightness(savedTopBrightness))
            }
            if (bottomEntry != null) {
                bridge.setDisplayBrightness(Thor.BOTTOM_DISPLAY, safeRestoreBrightness(savedBottomBrightness))
            }
        }
    }

    /** On device wake, re-assert blanked hardware state and `-1.0f` brightness if in single-screen mode. */
    fun onScreenOn() {
        runOnMain {
            when (currentDisplayMode) {
                ThorSystemControls.DISPLAY_MODE_TOP_ONLY -> {
                    if (bottomEntry == null) {
                        blankDisplay(Thor.BOTTOM_DISPLAY)
                    } else {
                        bridge.setBottomScreenBlanked(blank = true, showCoverWindow = true)
                        bridge.setDisplayBrightness(Thor.BOTTOM_DISPLAY, BRIGHTNESS_OFF)
                    }
                }
                ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY -> {
                    if (topEntry == null) {
                        blankDisplay(Thor.TOP_DISPLAY)
                    } else {
                        bridge.setTopScreenBlanked(blank = true, showCoverWindow = true)
                        bridge.setDisplayBrightness(Thor.TOP_DISPLAY, BRIGHTNESS_OFF)
                    }
                }
            }
        }
    }

    /** Immediately removes any active blanking overlays without animation (e.g. service teardown). */
    fun releaseAll() {
        runOnMain {
            removeEntryImmediate(Thor.TOP_DISPLAY)
            removeEntryImmediate(Thor.BOTTOM_DISPLAY)
        }
    }

    private fun blankDisplay(displayId: Int) {
        val existing = if (displayId == Thor.TOP_DISPLAY) topEntry else bottomEntry
        if (existing != null) return

        val display = displayManager?.getDisplay(displayId) ?: return
        val displayContext = context.applicationContext.createDisplayContext(display)
        val wm = displayContext.getSystemService(WindowManager::class.java) ?: return

        // Snapshot current brightness before turning it off.
        val currentBrightness = bridge.getDisplayBrightnessInfo(displayId)?.brightness
        if (currentBrightness != null && currentBrightness > MIN_VALID_BRIGHTNESS) {
            if (displayId == Thor.TOP_DISPLAY) {
                savedTopBrightness = currentBrightness
            } else {
                savedBottomBrightness = currentBrightness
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
                        bridge.setTopScreenBlanked(blank = true, showCoverWindow = true)
                        bridge.setDisplayBrightness(Thor.TOP_DISPLAY, BRIGHTNESS_OFF)
                    } else if (displayId == Thor.BOTTOM_DISPLAY && bottomEntry === entry) {
                        bridge.setBottomScreenBlanked(blank = true, showCoverWindow = true)
                        bridge.setDisplayBrightness(Thor.BOTTOM_DISPLAY, BRIGHTNESS_OFF)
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
            bridge.setTopScreenBlanked(blank = false, showCoverWindow = false)
            bridge.setDisplayBrightness(Thor.TOP_DISPLAY, safeRestoreBrightness(savedTopBrightness))
        } else {
            bottomEntry = null
            bridge.setBottomScreenBlanked(blank = false, showCoverWindow = false)
            bridge.setDisplayBrightness(Thor.BOTTOM_DISPLAY, safeRestoreBrightness(savedBottomBrightness))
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
            bridge.setTopScreenBlanked(blank = false, showCoverWindow = false)
        } else {
            bridge.setBottomScreenBlanked(blank = false, showCoverWindow = false)
        }
    }

    @Suppress("DEPRECATION")
    private fun createBlankingView(displayContext: Context, widthPx: Int, heightPx: Int): View {
        return View(displayContext).apply {
            setBackgroundColor(Color.BLACK)
            isFocusable = true
            isFocusableInTouchMode = true
            setOnTouchListener { _, _ -> true }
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
