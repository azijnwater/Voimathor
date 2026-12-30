package fi.voima.thor.panel.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import fi.voima.thor.panel.controls.ThorSystemControls

/** Hears every change of either screen's volume, also with the panel closed. Listens only while the volumes are linked. */
internal class LinkedVolumeListener(private val context: Context, private val changed: () -> Unit) {
    private var listening = false

    private val bottom = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = changed()
    }

    private val top = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val stream = intent.getIntExtra(OutsideChanges.EXTRA_VOLUME_STREAM, AudioManager.STREAM_MUSIC)
            if (stream == AudioManager.STREAM_MUSIC) changed()
        }
    }

    @Synchronized fun listen(on: Boolean) {
        if (on == listening) return
        listening = on
        if (!on) {
            context.unregisterReceiver(top)
            context.contentResolver.unregisterContentObserver(bottom)
            return
        }
        val actions = IntentFilter().apply { listOf(OutsideChanges.VOLUME_CHANGED, OutsideChanges.OUTPUT_CHANGED, MUTE_CHANGED).forEach(::addAction) }
        context.registerReceiver(top, actions, Context.RECEIVER_NOT_EXPORTED)
        context.contentResolver.registerContentObserver(Settings.System.getUriFor(ThorSystemControls.KEY_SECONDARY_SCREEN_VOLUME_LEVEL), false, bottom)
    }

    private companion object {
        /** `AudioManager.STREAM_MUTE_CHANGED_ACTION`, which the SDK leaves out. */
        const val MUTE_CHANGED = "android.media.STREAM_MUTE_CHANGED_ACTION"
    }
}
