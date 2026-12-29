package fi.voima.thor.dual

import android.app.Application
import android.media.AudioManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.panel.host.HostTileId
import fi.voima.thor.panel.host.HostTilesContract
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.waitUntil
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Which volumes it changes is in ThorSystemControlsTest. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MuteShortcutTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val runtime = PanelRuntime.get(app)

    /** AYN's settings app sets the volume to 0 right after a mute. */
    @Test fun theMediaMuteTileGivesTheVolumeBackWhenAynsAppWipedIt() {
        val audio = app.getSystemService(AudioManager::class.java)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 6, 0)
        HostTilesContract.delegate = null
        HostPanelTiles.install(app)
        try {
            val tiles = HostTilesContract.delegate!!
            tiles.press(HostTileId.MUTE)
            assertTrue(tiles.tiles.value.getValue(HostTileId.MUTE).active || audio.isStreamMute(AudioManager.STREAM_MUSIC))
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
            tiles.press(HostTileId.MUTE)
            assertEquals(6, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        } finally {
            HostTilesContract.delegate = null
        }
    }

    @Test fun everyPressSaysOnceWhatHappened() {
        app.getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
        runtime.controls.setSecondaryVolume(80)
        val said = CopyOnWriteArrayList<String>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        scope.launch(start = CoroutineStart.UNDISPATCHED) { runtime.toasts.collect { said += it } }
        fun press(count: Int) {
            ShortcutActions.run(app, ShortcutPick(ShortcutAction.MUTE))
            waitUntil("message $count", between = { shadowOf(Looper.getMainLooper()).idle() }) { said.size >= count }
        }
        press(1)
        press(2)
        press(3)
        assertEquals(listOf("Sound off", "Sound on", "Sound off"), said.toList())
        scope.cancel()
    }
}
