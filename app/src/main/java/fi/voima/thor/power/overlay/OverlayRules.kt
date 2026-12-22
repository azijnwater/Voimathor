package fi.voima.thor.power.overlay

import fi.voima.thor.power.facade.PowerState
import fi.voima.thor.power.store.OverlayPosition

/** When the overlay, quick menu and banner windows show. */
object OverlayRules {
    /**
     * The overlay shows with "Display over other apps" granted, and then either as the Overlay tab's preview, or with
     * a game in front whose own Overlay field (while per-game settings are on) says Show, or isn't set and the switch
     * is on. A game is only ever in front while the screen is on.
     */
    fun overlayVisible(state: PowerState, preview: Boolean): Boolean {
        if (!state.grants.overlay) return false
        if (preview) return true
        val game = state.game ?: return false
        val s = state.settings
        val own = if (s.perGame) s.games[game]?.overlay else null
        return own ?: s.overlay
    }

    fun quickMenuAllowed(state: PowerState): Boolean =
        state.settings.quickMenu && state.game != null && state.grants.overlay

    /** The buttons the helper should watch: the shortcut while the quick menu is on and a game is in front. */
    fun shortcutToWatch(state: PowerState): Set<Int> =
        if (state.settings.quickMenu && state.game != null) state.settings.shortcut.toSet() else emptySet()

    /** [p] moved so a [w] x [h] overlay stays inside a [screenW] x [screenH] screen. */
    fun keepOnScreen(p: OverlayPosition, w: Int, h: Int, screenW: Int, screenH: Int) = OverlayPosition(
        p.x.coerceIn(0, (screenW - w).coerceAtLeast(0)),
        p.y.coerceIn(0, (screenH - h).coerceAtLeast(0)),
    )
}

/** The app ignores a second shortcut fire within 500 ms. */
class ComboGate(private val windowMs: Long = WINDOW_MS) {
    private var last: Long? = null

    fun accept(now: Long): Boolean {
        val l = last
        if (l != null && now - l < windowMs) return false
        last = now
        return true
    }

    companion object {
        const val WINDOW_MS = 500L
    }
}
