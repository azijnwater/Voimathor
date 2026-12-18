package fi.voima.thor.ui.assistant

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
    context.startActivity(
        if (detail.resolveActivity(context.packageManager) != null) detail
        else Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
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

    Section("Media island", Modifier.changeTarget("media")) {
        ToggleRow(
            "Show playback controls", enabled,
            when {
                !enabled -> "Off. Turn on to control music from the bottom screen."
                granted -> "On. Shows while music plays. Only Spotify’s playback notice is read, for the device it plays on."
                else -> "Waiting for notification access. Only Spotify’s playback notice is read."
            },
        ) { checked ->
            prefs.putBoolean(MediaAccess.ENABLED, checked)
            if (checked && !MediaAccess.granted(context)) openAccess()
        }
        if (enabled) {
            SettingRow("Notification access", onClick = ::openAccess) { ActionPill(if (granted) "Granted" else "Grant access") }
            ToggleRow(
                "D-pad control", prefs.getBoolean(MediaAccess.DPAD, false),
                "Takes input from the game. Press Up from the top tile row.",
            ) { prefs.putBoolean(MediaAccess.DPAD, it) }
        }
    }
}
