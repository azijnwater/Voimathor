package fi.voima.thor.panel.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import fi.voima.thor.core.Thor

/**
 * Static `DUMP`-guarded, Direct-Boot-aware [BroadcastReceiver] for the Thor physical AYN button
 * (`action.tcc.button.key.event`).
 *
 * - Ignores events until [DirectBootOnboarding.isDone] is `true`.
 * - Exits early when [ThorPanelService.isRunning] is `true` so the service's dynamically
 *   registered receiver handles the event directly without double-handling.
 * - Otherwise forwards the hardware key extras via `startForegroundService`.
 */
class AynKeyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ThorPanelService.ACTION_AYN_BUTTON_KEY_EVENT) return
        if (!Thor.supported() || !DirectBootOnboarding.isDone(context)) return
        if (ThorPanelService.isRunning) return

        val actionDown = intent.getBooleanExtra(ThorPanelService.EXTRA_KEY_ACTION_DOWN, false)
        val isLongPress = intent.getBooleanExtra(ThorPanelService.EXTRA_KEY_IS_LONG_PRESS, false) ||
            intent.getBooleanExtra(ThorPanelService.EXTRA_ALT_IS_LONG_PRESS, false)

        val serviceIntent = Intent(context, ThorPanelService::class.java).apply {
            action = ThorPanelService.ACTION_HARDWARE_KEY
            putExtra(ThorPanelService.EXTRA_KEY_ACTION_DOWN, actionDown)
            putExtra(ThorPanelService.EXTRA_KEY_IS_LONG_PRESS, isLongPress)
        }
        context.startForegroundService(serviceIntent)
    }
}
