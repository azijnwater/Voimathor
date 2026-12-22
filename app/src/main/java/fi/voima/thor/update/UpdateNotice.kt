package fi.voima.thor.update

import fi.voima.thor.core.str
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import fi.voima.thor.R

/** The "ready" notification: a downloaded update (or a way back to Stable) with Install and Later. */
object UpdateNotice {
    const val CHANNEL_ID = "voima_updates"
    private const val ID = 4201
    internal const val ACTION_INSTALL = "fi.voima.thor.update.INSTALL"
    internal const val ACTION_LATER = "fi.voima.thor.update.LATER"

    /** The title the notification and the window's prompt share. */
    fun title(release: Release): String =
        if (release.toStable) str(R.string.stable_x_is_ready, release.version) else str(R.string.voimathor_x_is_ready, release.version)

    fun post(context: Context, release: Release) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (!nm.areNotificationsEnabled()) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, str(R.string.updates), NotificationManager.IMPORTANCE_DEFAULT).apply { setShowBadge(false) },
        )
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.let { PendingIntent.getActivity(context, ID, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_voima)
            .setContentTitle(title(release))
            .setContentText(str(R.string.voimathor_closes_and_opens_again_in_a_few))
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            // Swiping it away is a Later.
            .setDeleteIntent(action(context, ACTION_LATER, release))
            .addAction(0, if (release.toStable) str(R.string.t_switch) else str(R.string.install), action(context, ACTION_INSTALL, release))
            .addAction(0, str(R.string.later), action(context, ACTION_LATER, release))
            .build()
        nm.notify(ID, notification)
    }

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(ID)
    }

    private fun action(context: Context, action: String, release: Release): PendingIntent = PendingIntent.getBroadcast(
        context, action.hashCode(),
        // Extras alone do not distinguish pending intents. An old action must keep its original release.
        Intent(context, UpdateNoticeReceiver::class.java).setAction(action).setIdentifier(release.key),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

/** The notification's Install and Later. */
class UpdateNoticeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val key = intent.identifier ?: return
        val updater = Updater.get(context)
        when (intent.action) {
            UpdateNotice.ACTION_INSTALL -> updater.install(key)
            UpdateNotice.ACTION_LATER -> updater.later(key)
        }
    }
}
