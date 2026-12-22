package fi.voima.thor.panel.service

import android.content.Context
import android.content.SharedPreferences

/**
 * Whether the bottom-screen overlay was showing, in device-protected storage so the Direct Boot panel can read it.
 * An app update kills the process without hiding the overlay, so the flag still says showing when the service
 * starts again and [ThorPanelService] shows it back. Screen off and every hide clear it.
 */
object OverlayMemory {
    private const val PREFS_NAME = "voima_panel_overlay"
    private const val KEY_SHOWING = "showing"
    private const val KEY_RESTORED = "restored"

    /** How long a panel that was opened again has to stay up before it counts as working. */
    const val PROVEN_AFTER_MS = 10_000L

    private fun prefs(context: Context): SharedPreferences = context.applicationContext
        .createDeviceProtectedStorageContext()
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * True when the process died with the panel up, once: a panel that took the process down is not opened again by
     * itself, or it would do so at every restart and keep the player out of the app as well.
     */
    fun takeRestore(context: Context): Boolean = runCatching {
        val prefs = prefs(context)
        if (prefs.getBoolean(KEY_RESTORED, false)) {
            set(context, false)
            return@runCatching false
        }
        if (!prefs.getBoolean(KEY_SHOWING, false)) return@runCatching false
        // Only reopen after the marker reaches disk. A crash could lose an asynchronous write.
        prefs.edit().putBoolean(KEY_SHOWING, false).putBoolean(KEY_RESTORED, true).commit()
    }.getOrDefault(false)

    /** The panel that was opened again has been up for [PROVEN_AFTER_MS]. */
    fun proven(context: Context) {
        runCatching { prefs(context).edit().remove(KEY_RESTORED).apply() }
    }

    fun set(context: Context, showing: Boolean) {
        runCatching {
            val edit = prefs(context).edit().putBoolean(KEY_SHOWING, showing)
            if (!showing) edit.remove(KEY_RESTORED)
            edit.apply()
        }
    }
}
