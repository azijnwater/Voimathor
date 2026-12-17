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

    private fun prefs(context: Context): SharedPreferences = context.applicationContext
        .createDeviceProtectedStorageContext()
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun wasShowing(context: Context): Boolean = runCatching { prefs(context).getBoolean(KEY_SHOWING, false) }.getOrDefault(false)

    fun set(context: Context, showing: Boolean) {
        runCatching { prefs(context).edit().putBoolean(KEY_SHOWING, showing).apply() }
    }
}
