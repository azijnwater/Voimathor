package fi.voima.thor.ui

import fi.voima.thor.R
import fi.voima.thor.core.str
import android.content.ActivityNotFoundException
import android.content.Context
import android.os.Build
import fi.voima.thor.core.priv.Privileges
import fi.voima.thor.panel.overlay.Toasts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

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

/** Android versions whose restricted settings hold back an access: notification access, then also usage access and overlays. */
internal const val NOTIFICATION_ACCESS_GUARDED = Build.VERSION_CODES.TIRAMISU
internal const val OTHER_ACCESS_GUARDED = Build.VERSION_CODES.VANILLA_ICE_CREAM

private const val LIFT_WAIT_MS = 1_500L
private val accessScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
private var opening: Job? = null

/**
 * Opens Android's page for an access the player just asked for, after root lifted the block that greys its switch out
 * ([Privileges.liftRestrictedSettings]). Without root the page opens as well, with a line that says where the block is.
 */
internal fun Context.openAccessPage(guardedSince: Int, open: () -> Unit) {
    if (Build.VERSION.SDK_INT < guardedSince) return openOther(NO_SETTINGS_PAGE, open)
    if (opening?.isActive == true) return
    val context = this
    opening = accessScope.launch {
        // A hung root call can't be cancelled, so it is only waited for this long.
        val lift = accessScope.async(Dispatchers.IO) { Privileges.liftRestrictedSettings(context) }
        val lifted = withTimeoutOrNull(LIFT_WAIT_MS) { lift.await() } == true
        openOther(NO_SETTINGS_PAGE, open)
        if (!lifted) Toasts.show(context, str(R.string.greyed_out_allow_restricted_settings))
    }
}
