package fi.voima.thor.ui.assistant

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Notifications
import fi.voima.thor.R
import fi.voima.thor.core.str
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.Modifier
import fi.voima.thor.panel.media.MediaAccess
import fi.voima.thor.ui.NOTIFICATION_ACCESS_GUARDED
import fi.voima.thor.ui.openAccessPage
import fi.voima.thor.ui.screens.changeTarget
import fi.voima.thor.ui.components.ActionPill
import fi.voima.thor.ui.components.Section
import fi.voima.thor.ui.components.SettingRow
import fi.voima.thor.ui.components.ToggleRow

/** Android's notification access page for the media island, on Voimathor's own entry when the system has one. */
internal fun openMediaAccess(context: Context) {
    val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
        Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
        ComponentName(context, MediaAccess::class.java).flattenToString(),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    // Already given, the page is only opened to take it back.
    context.openAccessPage(if (MediaAccess.granted(context)) Int.MAX_VALUE else NOTIFICATION_ACCESS_GUARDED) {
        context.startActivity(
            if (detail.resolveActivity(context.packageManager) != null) detail
            else Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

@Composable
internal fun MediaSettings(panel: PanelSettings, revision: Long) {
    val context = LocalContext.current
    val prefs = panel.runtime.prefs
    val enabled = remember(revision) { prefs.getBoolean(MediaAccess.ENABLED, false) }
    var granted by remember { mutableStateOf(false) }
    LifecycleResumeEffect(enabled) {
        granted = enabled && MediaAccess.granted(context)
        onPauseOrDispose { }
    }
    fun openAccess() = openMediaAccess(context)

    Section(str(R.string.media_island), Modifier.changeTarget("media")) {
        ToggleRow(
            str(R.string.show_playback_controls), enabled,
            when {
                !enabled -> null
                granted -> str(R.string.on_shows_while_music_plays_only_spotifys)
                else -> str(R.string.waiting_for_notification_access_only)
            },
            icon = Icons.Rounded.MusicNote,
        ) { checked ->
            prefs.putBoolean(MediaAccess.ENABLED, checked)
            if (checked && !MediaAccess.granted(context)) openAccess()
        }
        if (enabled) {
            SettingRow(str(R.string.notification_access), onClick = ::openAccess, icon = Icons.Rounded.Notifications) { ActionPill(if (granted) str(R.string.granted) else str(R.string.grant_access)) }
        }
    }
}
