package fi.voima.thor.update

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
        if (release.toStable) "Stable ${release.version} is ready" else "Voimathor ${release.version} is ready"

    fun post(context: Context, release: Release) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (!nm.areNotificationsEnabled()) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Updates", NotificationManager.IMPORTANCE_DEFAULT).apply { setShowBadge(false) },
        )
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.let { PendingIntent.getActivity(context, ID, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_voima)
            .setContentTitle(title(release))
            .setContentText("Voimathor closes and opens again in a few seconds. Your settings stay.")
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            // Swiping it away is a Later.
            .setDeleteIntent(action(context, ACTION_LATER))
            .addAction(0, if (release.toStable) "Switch" else "Install", action(context, ACTION_INSTALL))
            .addAction(0, "Later", action(context, ACTION_LATER))
            .build()
        nm.notify(ID, notification)
    }

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(ID)
    }

    private fun action(context: Context, action: String): PendingIntent = PendingIntent.getBroadcast(
        context, action.hashCode(), Intent(context, UpdateNoticeReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

/** The notification's Install and Later. */
class UpdateNoticeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        UpdateNotice.cancel(context)
        val updater = Updater.get(context)
        when (intent.action) {
            UpdateNotice.ACTION_INSTALL -> updater.install()
            UpdateNotice.ACTION_LATER -> updater.later()
        }
    }
}
