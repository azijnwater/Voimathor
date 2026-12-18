package fi.voima.thor.panel.overlay

import android.util.Log
import android.view.View
import android.view.WindowManager

/**
 * Adds [view] with its privileged type (2021, relayed through the UID 0 worker by `WindowSessionProxy`),
 * falling back to `TYPE_APPLICATION_OVERLAY` (2038). The fallback is always logged with its cause: a 2038
 * window is hidden over apps that hide non-system overlays, so it is a visible degradation, not a detail.
 */
internal fun attachPreferringPrivilegedType(
    wm: WindowManager,
    view: View,
    lp: WindowManager.LayoutParams,
    tag: String,
    what: String,
): Boolean {
    val privileged = runCatching { wm.addView(view, lp) }
    if (privileged.isSuccess) {
        Log.i(tag, "$what attached as type ${lp.type}")
        return true
    }
    val cause = privileged.exceptionOrNull()
    Log.w(
        tag,
        "$what: type ${lp.type} refused (${cause?.javaClass?.simpleName}: ${cause?.message}); falling back to " +
            "TYPE_APPLICATION_OVERLAY (2038), which apps that hide non-system overlays will hide",
    )
    lp.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    return runCatching { wm.addView(view, lp) }
        .onFailure { Log.e(tag, "$what: fallback attach failed", it) }
        .isSuccess
}
