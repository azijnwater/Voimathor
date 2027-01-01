package fi.voima.thor.panel.media

import fi.voima.thor.R
import fi.voima.thor.core.PanelEvents
import fi.voima.thor.core.str
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal const val SPOTIFY = "com.spotify.music"
private const val APPLE_MUSIC = "com.apple.android.music"

internal fun Notification.spotifyDevice(token: MediaSession.Token): String? {
    if (extras.getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token::class.java) != token) return null
    val text = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString() ?: return null
    val prefix = listOf("Listening on ", "Playing on ").firstOrNull { text.startsWith(it) } ?: return null
    return text.removePrefix(prefix).trim().ifEmpty { null }
}

class MediaAccess : NotificationListenerService() {
    /** Android calls this right after the player allows access, and when it starts the listener again. */
    override fun onListenerConnected() = connected()

    /** Access was taken away, or Android is starting the listener again. */
    override fun onListenerDisconnected() = _losses.update { it + 1 }

    companion object {
        private val _losses = MutableStateFlow(0)
        internal val losses: StateFlow<Int> = _losses.asStateFlow()

        private val _connections = MutableStateFlow(0)
        internal val connections: StateFlow<Int> = _connections.asStateFlow()

        internal fun connected() = _connections.update { it + 1 }

        const val ENABLED = "media_island"
        // Legacy "media_island_dpad" pref key is intentionally left unread; the panel is touch-only.

        fun granted(context: Context): Boolean =
            context.getSystemService(NotificationManager::class.java)
                .isNotificationListenerAccessGranted(ComponentName(context, MediaAccess::class.java))
    }
}

data class MediaTrack(
    val title: String,
    val artist: String,
    val art: Bitmap?,
    val durationMs: Long,
    val positionMs: Long,
    val updatedAtMs: Long,
    val speed: Float,
    val playing: Boolean,
    val loadingArt: Boolean = false,
    val playerPackage: String = "",
    val remote: RemotePlayback? = null,
    val sessionToken: MediaSession.Token? = null,
    val canPrevious: Boolean = true,
    val canNext: Boolean = true,
) {
    fun positionAt(now: Long): Long {
        val elapsed = if (playing && updatedAtMs > 0) (now - updatedAtMs).coerceAtLeast(0) else 0
        val position = positionMs + (elapsed * speed).toLong()
        return position.coerceIn(0, durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
    }
}

data class RemotePlayback(val name: String?, val volumePercent: Int?) {
    val label get() = name ?: str(R.string.other_device)
}

/** Which buttons the island offers for what a player says it can do. */
internal data class MediaButtons(val previous: Boolean, val next: Boolean) {
    companion object {
        private const val PLAY_PAUSE = PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE
        private const val SKIPS = PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SKIP_TO_NEXT

        /**
         * A player can name none of these actions and answer them all the same: Android takes the buttons of an app made for Android 12
         * or older from its notification. Such a player gets every button. Play and pause are never off, because what plays can pause.
         */
        fun of(actions: Long): MediaButtons {
            val names = actions and (PLAY_PAUSE or SKIPS) != 0L
            fun skip(action: Long) = !names || actions and action != 0L
            return MediaButtons(skip(PlaybackState.ACTION_SKIP_TO_PREVIOUS), skip(PlaybackState.ACTION_SKIP_TO_NEXT))
        }
    }
}

enum class MediaCommand { PREVIOUS, PLAY_PAUSE, NEXT, VOLUME_DOWN, VOLUME_UP }

/** A button on the island: the action a player names for it, its media key and its player control. */
private enum class PlayerButton(val action: Long, val key: Int, val control: MediaController.TransportControls.() -> Unit) {
    PREVIOUS(PlaybackState.ACTION_SKIP_TO_PREVIOUS, KeyEvent.KEYCODE_MEDIA_PREVIOUS, { skipToPrevious() }),
    PLAY(PlaybackState.ACTION_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY, { play() }),
    PAUSE(PlaybackState.ACTION_PAUSE, KeyEvent.KEYCODE_MEDIA_PAUSE, { pause() }),
    NEXT(PlaybackState.ACTION_SKIP_TO_NEXT, KeyEvent.KEYCODE_MEDIA_NEXT, { skipToNext() }),
}

private fun remotePlayback(
    info: MediaController.PlaybackInfo?,
    metadata: MediaMetadata?,
    playback: PlaybackState,
    extras: Lazy<Bundle?>,
): RemotePlayback? {
    if (info?.playbackType != MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) return null
    val sessionExtras = extras.value
    val playbackExtras = playback.extras
    val name = listOf("android.mediaRemoteDevice", "com.spotify.music.extras.TARGET_DEVICE").firstNotNullOfOrNull { key ->
        (metadata?.getText(key) ?: sessionExtras?.getCharSequence(key) ?: playbackExtras?.getCharSequence(key))?.toString()?.trim()?.ifEmpty { null }
    }
    val volume = if (info.volumeControl != VolumeProvider.VOLUME_CONTROL_FIXED && info.maxVolume > 0) {
        (info.currentVolume * 100f / info.maxVolume).roundToInt().coerceIn(0, 100)
    } else null
    return RemotePlayback(name, volume)
}

/** Owned by one attached panel. Paused sessions can resume without changing the active-session list. */
internal class PanelMedia(
    context: Context,
    /** Throws without notification access. */
    private val listen: MediaSessionManager.(MediaSessionManager.OnActiveSessionsChangedListener, ComponentName) -> Unit =
        { listener, access -> addOnActiveSessionsChangedListener(listener, access) },
) : MediaSessionManager.OnActiveSessionsChangedListener {
    private val manager = context.getSystemService(MediaSessionManager::class.java)
    private val component = ComponentName(context, MediaAccess::class.java)
    private var players = emptyList<Player>()
    private var current: Player? = null
    var track by mutableStateOf<MediaTrack?>(null)
        private set
    private val main = Handler(Looper.getMainLooper())
    private val scope = MainScope()
    private var following: Job? = null
    private val artwork = IslandArt<TrackKey>(
        context.contentResolver, (72 * context.resources.displayMetrics.density).toInt(), MainScope(),
    ) {
        track = track?.copy(art = it, loadingArt = false)
    }
    private val hide = Runnable {
        if (current == null) {
            artwork.clear()
            track = null
        }
    }

    private data class TrackKey(val session: MediaSession.Token, val id: String?, val title: String, val artist: String)

    /**
     * A session and what it said last. Each read asks the system on the main thread, so a value is read once, when it is
     * first needed, and then comes with its change.
     */
    private inner class Player(val controller: MediaController) : MediaController.Callback() {
        var state: PlaybackState? = null
            private set
        var metadata: Lazy<MediaMetadata?> = readMetadata()
            private set
        var info: Lazy<MediaController.PlaybackInfo?> = lazy { controller.playbackInfo }
            private set
        var extras: Lazy<Bundle?> = lazy { controller.extras }
            private set
        /** The next state is the first since a tap. */
        var tapped = false

        private fun readMetadata(): Lazy<MediaMetadata?> = lazy { controller.metadata }

        fun follow() {
            controller.registerCallback(this)
            // After registering, so no change falls in between.
            state = controller.playbackState
        }

        /** Metadata can hold a large cover, so only the player on the island keeps it. */
        fun dropMetadata() {
            if (metadata.isInitialized()) metadata = readMetadata()
        }

        override fun onMetadataChanged(new: MediaMetadata?) {
            metadata = lazyOf(new)
            refresh(newMetadata = this)
        }

        override fun onPlaybackStateChanged(new: PlaybackState?) {
            state = new
            if (tapped) {
                tapped = false
                PanelEvents.record(EVENTS, "first state after the tap: ${new?.state}")
            }
            refresh()
        }

        override fun onAudioInfoChanged(new: MediaController.PlaybackInfo) {
            info = lazyOf(new)
            refresh()
        }

        override fun onExtrasChanged(new: Bundle?) {
            extras = lazyOf(new)
            refresh()
        }

        override fun onSessionDestroyed() = reload()
    }

    fun start() {
        following?.cancel()
        // At once, so an open panel has its island from the first frame.
        following = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            while (true) {
                val connection = MediaAccess.connections.value
                val loss = MediaAccess.losses.value
                if (listenNow()) {
                    // Android drops the registration with the access, and doesn't say so to the listener.
                    MediaAccess.losses.first { it != loss }
                } else {
                    // The switch is on before access is allowed, and the panel can be open meanwhile.
                    MediaAccess.connections.first { it != connection }
                }
            }
        }
    }

    private fun listenNow(): Boolean = try {
        manager.removeOnActiveSessionsChangedListener(this)
        manager.listen(this, component)
        onActiveSessionsChanged(manager.getActiveSessions(component))
        true
    } catch (_: SecurityException) {
        release()
        false
    }

    private fun reload() {
        try {
            onActiveSessionsChanged(manager.getActiveSessions(component))
        } catch (_: SecurityException) {
            release()
        }
    }

    override fun onActiveSessionsChanged(controllers: List<MediaController>?) {
        val before = players
        players = controllers.orEmpty().map { new ->
            before.firstOrNull { it.controller.sessionToken == new.sessionToken } ?: Player(new).also { it.follow() }
        }
        (before - players.toSet()).forEach { it.controller.unregisterCallback(it) }
        refresh()
    }

    private fun refresh(newMetadata: Player? = null) {
        val player = selectSession(
            items = players,
            current = current,
            stateOf = { it.state?.state },
            sameSession = { a, b -> a === b },
        )
        current = player
        players.forEach { if (it !== player) it.dropMetadata() }
        val playback = player?.state
        if (player == null || playback == null) {
            // Some players pass through a stopped or paused state between tracks; hide only if it lasts.
            if (track != null && !main.hasCallbacks(hide)) main.postDelayed(hide, HIDE_DELAY_MS)
            return
        }
        main.removeCallbacks(hide)
        val controller = player.controller
        val metadata = player.metadata.value
        val description = metadata?.description
        val title = description?.title?.toString().orEmpty()
        val artist = description?.subtitle?.toString().orEmpty()
        val playerPackage = controller.packageName.orEmpty()
        val previous = track?.takeIf { it.playerPackage == playerPackage }
        val playing = playback.state == PlaybackState.STATE_PLAYING || playback.state in TRANSITIONS
        val can = MediaButtons.of(playback.actions)
        track = MediaTrack(
            title = title.ifBlank { previous?.title ?: str(R.string.media) },
            artist = if (title.isBlank()) previous?.artist.orEmpty() else artist,
            playerPackage = playerPackage,
            remote = remotePlayback(player.info.value, metadata, playback, player.extras),
            sessionToken = controller.sessionToken,
            art = previous?.art,
            loadingArt = previous?.loadingArt ?: true,
            durationMs = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0,
            positionMs = playback.position.coerceAtLeast(0),
            updatedAtMs = playback.lastPositionUpdateTime,
            speed = playback.playbackSpeed,
            playing = playing,
            canPrevious = can.previous,
            canNext = can.next,
        )
        // An empty callback during a skip does not identify a different track.
        val last = artwork.key?.takeIf { it.session == controller.sessionToken }
        val id = description?.mediaId?.takeIf { it.isNotBlank() }
        val key = when {
            last != null && id == null && title.isBlank() -> last
            last != null && id != null && id == last.id -> last
            last != null && id == null && title == last.title && artist.isBlank() -> last
            else -> TrackKey(controller.sessionToken, id, title, artist)
        }
        if (metadata != null || last == null) {
            artwork.update(key, metadata ?: MediaMetadata.Builder().build(), metadataChanged = newMetadata === player)
        }
    }

    internal companion object {
        const val HIDE_DELAY_MS = 2_000L
        private const val EVENTS = "Music"
        val TRANSITIONS = setOf(
            PlaybackState.STATE_BUFFERING,
            PlaybackState.STATE_CONNECTING,
            PlaybackState.STATE_SKIPPING_TO_NEXT,
            PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
            PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM,
            PlaybackState.STATE_FAST_FORWARDING,
            PlaybackState.STATE_REWINDING,
        )

        /**
         * Picks the active media session: playing first, then current transitioning session, then any
         * transitioning session (e.g. initial buffering), then current paused, then any paused.
         */
        fun <T> selectSession(
            items: List<T>,
            current: T?,
            stateOf: (T) -> Int?,
            sameSession: (T, T) -> Boolean,
        ): T? {
            val active = items.firstOrNull { stateOf(it) == PlaybackState.STATE_PLAYING }
                ?: current?.let { cur -> items.firstOrNull { sameSession(it, cur) && stateOf(it) in TRANSITIONS } }
                ?: items.firstOrNull { stateOf(it) in TRANSITIONS }
            if (active != null) return active
            val paused = items.filter { stateOf(it) == PlaybackState.STATE_PAUSED }
            return current?.let { cur -> paused.firstOrNull { sameSession(it, cur) } } ?: paused.firstOrNull()
        }
    }

    fun command(command: MediaCommand) {
        when (command) {
            MediaCommand.VOLUME_DOWN, MediaCommand.VOLUME_UP -> {
                val controller = current?.controller ?: return
                val info = controller.playbackInfo ?: return
                if (info.playbackType != MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) return
                val direction = if (command == MediaCommand.VOLUME_UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                when (info.volumeControl) {
                    VolumeProvider.VOLUME_CONTROL_ABSOLUTE ->
                        controller.setVolumeTo((info.currentVolume + direction).coerceIn(0, info.maxVolume), 0)
                    VolumeProvider.VOLUME_CONTROL_RELATIVE -> controller.adjustVolume(direction, 0)
                }
            }
            MediaCommand.PREVIOUS -> press(PlayerButton.PREVIOUS)
            MediaCommand.NEXT -> press(PlayerButton.NEXT)
            MediaCommand.PLAY_PAUSE -> press(if (track?.playing == true) PlayerButton.PAUSE else PlayerButton.PLAY)
        }
    }

    /**
     * Android never says whether a player acted, and a skip can take seconds. So a tap goes out by one path and is not
     * tried again by the other, which could skip twice.
     */
    private fun press(button: PlayerButton) {
        val name = button.name.lowercase()
        val player = current ?: return PanelEvents.record(EVENTS, "$name not sent, no session")
        val controller = player.controller
        val actions = player.state?.actions ?: 0
        // Apple Music is reported to ignore the controls. Android drops the key of an action the player doesn't name.
        val byKey = controller.packageName == APPLE_MUSIC && actions and button.action != 0L
        val sessions = players.filter { it.controller.packageName == controller.packageName }
        PanelEvents.record(
            EVENTS,
            "$name sent as ${if (byKey) "media key" else "player control"} to session ${sessions.indexOf(player) + 1} of " +
                "${sessions.size} of this player, state ${player.state?.state}, actions 0x${actions.toString(16)}",
        )
        player.tapped = true
        if (byKey) {
            val now = SystemClock.uptimeMillis()
            controller.dispatchMediaButtonEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, button.key, 0))
            controller.dispatchMediaButtonEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, button.key, 0))
        } else {
            button.control(controller.transportControls)
        }
    }

    fun stop() {
        following?.cancel()
        following = null
        release()
    }

    private fun release() {
        manager.removeOnActiveSessionsChangedListener(this)
        onActiveSessionsChanged(null)
        main.removeCallbacks(hide)
        artwork.clear()
        track = null
    }
}
