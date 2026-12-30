package fi.voima.thor.recents

import fi.voima.thor.panel.root.WatchdogPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Quietly dims Android's wallpaper to black once and keeps it dimmed while Voimathor replaces
 * Android's recent apps AND the top-screen home app covers its own wallpaper (no `FLAG_SHOW_WALLPAPER`).
 *
 * Because AYN's `RecentsActivity.onDestroy()` crashes whenever `WallpaperColors` changes while
 * `RecentsActivity` exists, [writeQuiet] ends `com.android.launcher3` via SIGKILL first (at most once
 * per change, never during a touch/animation) and sets the dim amount before `RecentsActivity` exists
 * again. Kept across Voimathor updates/restarts; quietly restored when replace-recents is turned off,
 * when switching to a wallpaper-showing home app, or on uninstall (`voima_panel_daemon`).
 */
internal class WallpaperDim(
    private val scope: CoroutineScope,
    private val readLive: () -> Float?,
    private val writeQuiet: (Float) -> Boolean,
    private val homeShowsWallpaper: () -> Boolean?,
    private val readSaved: () -> Float,
    private val writeSaved: (Float) -> Unit,
    private val setProp: (String, String) -> Unit,
    private val isTouchOrAnimating: () -> Boolean = { false },
) {
    private val lock = Any()
    private var enabled = false
    private var homeShows: Boolean? = null

    fun setEnabled(on: Boolean) {
        synchronized(lock) {
            if (enabled == on && (on || readSaved() < 0f)) return
            enabled = on
        }
        reconcileAsync()
    }

    /** Re-checks the home app's window flags when the home app is visible or changed. */
    fun onHomeVisible() {
        reconcileAsync(refreshHome = true)
    }

    /** Called on startup: if replace-recents is off, restore any dim left over from before. */
    fun restorePending() {
        reconcileAsync()
    }

    private fun reconcileAsync(refreshHome: Boolean = false) {
        scope.launch(Dispatchers.IO) { reconcileBlocking(refreshHome) }
    }

    internal fun reconcileBlocking(refreshHome: Boolean = false) = synchronized(lock) {
        if (isTouchOrAnimating()) return
        if (refreshHome || (enabled && homeShows == null)) {
            homeShowsWallpaper()?.let { homeShows = it }
        }
        val saved = readSaved()
        val holding = saved >= 0f
        val want = enabled && homeShows == false

        if (want) {
            val live = readLive() ?: return
            if (holding) {
                // Already holding across an update/restart: ensure daemon prop is synced and dim stays 1.0.
                setProp(WatchdogPolicy.WALLPAPER_DIM_PROP, formatDim(saved))
                if (live < DIM_THRESHOLD) writeQuiet(DIM_BLACK)
                return
            }
            if (live >= DIM_THRESHOLD) return
            writeSaved(live)
            setProp(WatchdogPolicy.WALLPAPER_DIM_PROP, formatDim(live))
            if (!writeQuiet(DIM_BLACK)) {
                writeSaved(NONE)
                setProp(WatchdogPolicy.WALLPAPER_DIM_PROP, "")
            }
        } else if (holding && (!enabled || homeShows == true)) {
            val live = readLive() ?: return
            val ok = if (live >= DIM_THRESHOLD) writeQuiet(saved) else true
            if (ok) {
                writeSaved(NONE)
                setProp(WatchdogPolicy.WALLPAPER_DIM_PROP, "")
            }
        }
    }

    companion object {
        const val NONE = -1f
        const val DIM_BLACK = 1.0f
        const val DIM_THRESHOLD = 0.99f

        fun formatDim(v: Float): String = String.format(Locale.US, "%.3f", v.coerceIn(0f, 0.98f))
    }
}
