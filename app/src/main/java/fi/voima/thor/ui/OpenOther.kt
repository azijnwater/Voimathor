package fi.voima.thor.ui

import fi.voima.thor.R
import fi.voima.thor.core.str
import android.content.ActivityNotFoundException
import android.content.Context
import fi.voima.thor.panel.overlay.Toasts

internal val NO_FILE_PICKER: String get() = str(R.string.androids_files_app_is_missing_or_turned_off)
internal val NO_SETTINGS_PAGE: String get() = str(R.string.could_not_open_androids_settings)

/**
 * Runs [open], which shows a screen of another app, and says [missing] when there is none. Android's own Files and
 * Settings pages can be removed or disabled, and opening one then throws.
 */
internal fun Context.openOther(missing: String, open: () -> Unit) {
    try {
        open()
    } catch (_: ActivityNotFoundException) {
        Toasts.show(this, missing)
    } catch (_: SecurityException) {
        Toasts.show(this, missing)
    }
}
