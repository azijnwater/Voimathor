package fi.voima.thor.panel.ui

import fi.voima.thor.R
import fi.voima.thor.core.str
import android.media.session.MediaSession
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.VolumeDown
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fi.voima.thor.panel.media.MediaCommand
import fi.voima.thor.panel.media.MediaOutput
import fi.voima.thor.panel.media.MediaOutputs
import fi.voima.thor.panel.media.MediaTrack
import fi.voima.thor.panel.media.RemotePlayback
import fi.voima.thor.panel.media.RemoteRoutes
import fi.voima.thor.panel.media.SPOTIFY
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.panel.theme.PanelThemes
import kotlin.random.Random
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

private val ink = PanelThemes.resolve(PanelThemeId.DARK)

/** [pinned] keeps the controls open and never closes them: a picture of the island, as setup shows it. */
internal class IslandState(val pinned: Boolean = false) {
    enum class Page { COMPACT, CONTROLS, OUTPUTS }
    var page by mutableStateOf(if (pinned) Page.CONTROLS else Page.COMPACT)
        private set
    val expanded get() = page != Page.COMPACT
    var interaction by mutableIntStateOf(0)
    var tile: FocusRequester? = null
    var restoreTile = false

    /** Opened with the D-pad, so the focus moves along. */
    var byButtons = false
        private set

    fun open() { page = Page.CONTROLS }

    fun openByButtons() {
        byButtons = true
        open()
    }
    fun outputs() { page = Page.OUTPUTS }

    fun close() {
        restoreTile = byButtons
        byButtons = false
        page = Page.COMPACT
    }

    fun key(event: KeyEvent): Boolean {
        if (!expanded) return false
        interaction++
        if (isBackKey(event.keyCode)) {
            if (event.action == KeyEvent.ACTION_UP) {
                if (page == Page.OUTPUTS) open() else close()
            }
            return true
        }
        return (page == Page.CONTROLS && (event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN)) ||
            event.keyCode == KeyEvent.KEYCODE_BUTTON_L1 || event.keyCode == KeyEvent.KEYCODE_BUTTON_R1
    }
}

@Composable
internal fun IslandState.tileModifier(firstRow: Boolean): Modifier {
    val requester = remember { FocusRequester() }
    DisposableEffect(requester) {
        onDispose { if (tile === requester) tile = null }
    }
    return Modifier.focusRequester(requester).onFocusChanged { if (it.hasFocus) tile = requester }
        .onPreviewKeyEvent {
            val event = it.nativeKeyEvent
            if (firstRow && event.keyCode == KeyEvent.KEYCODE_DPAD_UP && event.action == KeyEvent.ACTION_DOWN) {
                openByButtons()
                true
            } else false
        }
}

@Composable
internal fun BoxScope.MediaIsland(
    state: IslandState,
    track: MediaTrack,
    command: (MediaCommand) -> Unit,
    outputs: suspend (Int?) -> MediaOutputs,
    remoteRoutes: suspend (String, MediaSession.Token?, String?) -> RemoteRoutes?,
    openPlayer: (String) -> Unit = {},
) {
    val expanded = state.expanded
    val picking = state.page == IslandState.Page.OUTPUTS
    var rows by remember { mutableIntStateOf(2) }
    val player = track.playerPackage
    var routes by remember(player, track.sessionToken, expanded, track.remote != null) { mutableStateOf<RemoteRoutes?>(null) }
    LaunchedEffect(player, track.sessionToken, expanded, picking, track.remote != null) {
        if (expanded && track.remote != null) routes = remoteRoutes(player, track.sessionToken, null) ?: RemoteRoutes()
    }
    val remote = track.remote?.let {
        it.copy(name = routes?.name ?: it.name)
    }
    var touching by remember { mutableStateOf(false) }
    LaunchedEffect(expanded) {
        if (!expanded && state.restoreTile) {
            state.restoreTile = false
            state.tile?.requestFocus()
        }
    }
    if (expanded && !state.pinned) {
        LaunchedEffect(state.interaction, picking, touching) {
            if (picking || touching) return@LaunchedEffect
            delay(6_000)
            state.close()
        }
        Box(Modifier.fillMaxSize().pointerInput(state) { detectTapGestures { state.close() } })
    }
    val fraction by animateFloatAsState(
        if (expanded) 1f else 0f, spring(dampingRatio = 0.79f, stiffness = 510f), label = "media island",
    )
    val extra by animateFloatAsState(if (picking) (rows.coerceIn(2, 5) * 64 - 88).toFloat() else 0f, tween(180), label = "Outputs")
    val shape = RoundedCornerShape((20 + 25 * fraction).dp)
    val cover = (29 + 43 * fraction).dp
    val frame = Modifier.align(Alignment.TopCenter)
        .offset(y = 6.dp).testTag("media_island")
        .size((108 + 340 * fraction).dp, (40 + 173 * fraction + extra).dp)
        .shadow((14 * fraction.coerceAtLeast(0f)).dp, shape)
        // The compact pill has no outline so it reads as part of the screen; the open capsule gains one.
        .clip(shape).background(Color.Black)
        .border(1.dp, ink.panelBackgroundSelected.copy(alpha = fraction.coerceIn(0f, 1f)), shape)
    Box(
        when {
            expanded -> frame.pointerInput(state) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        touching = event.changes.any { it.pressed }
                    }
                }
            }
            state.pinned -> frame
            else -> frame.semantics { contentDescription = str(R.string.media_controls_x, track.title) }.panelClick(
                color = ink.primary,
                role = Role.Button, onClickLabel = str(R.string.open_media_controls), onClick = state::open,
            )
        },
    ) {
        val art = Modifier.offset((8 + 19 * fraction).dp, (5.5f + 16.5f * fraction).dp)
            .size(cover).clip(RoundedCornerShape(19))
        Crossfade(track.art, art, animationSpec = tween(220), label = "Album cover") { bitmap ->
            if (bitmap != null && !bitmap.isRecycled) {
                Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else if (!track.loadingArt && track.art == null) {
                Icon(Icons.Rounded.MusicNote, null, Modifier.fillMaxSize().background(ink.fourth).padding(cover * 0.16f), ink.primary)
            }
        }
        if (picking) {
            Control(str(R.string.back_to_controls), Icons.AutoMirrored.Rounded.ArrowBack, Modifier.offset(366.dp, 28.dp), small = true, onClick = state::open)
        } else {
            val end = Modifier.align(Alignment.TopEnd).offset(
                x = (-8 - 19 * fraction).dp, y = (6 + 37 * fraction).dp,
            )
            if (remote != null && !expanded) {
                Icon(Icons.Rounded.Cast, remote.label, end.size(37.dp, 28.dp), LocalPanelPalette.current.accent)
            } else Wave(track.playing, end)
        }
        if (expanded) {
            Column(Modifier.offset(115.dp, if (remote == null || picking) 26.dp else 13.dp).width(241.dp)) {
                Text(track.title, color = ink.primary, fontSize = 25.sp, fontWeight = FontWeight.ExtraBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track.artist, color = ink.secondary, fontSize = 19.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (remote != null && !picking) {
                    val destination = remote.name ?: str(R.string.another_device)
                    val label = if (track.playing) str(R.string.playing_on_x, destination) else str(R.string.paused_on_x, destination)
                    Text(label, color = ink.primary, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (picking) {
                val list = Modifier.padding(top = 108.dp, bottom = 17.dp, start = 22.dp, end = 22.dp)
                if (remote == null) {
                    OutputList(outputs, { rows = it }, list, state.byButtons)
                } else key(player, track.sessionToken) {
                    RemoteOutputs(remote, player, routes, command, { remoteRoutes(player, track.sessionToken, it) },
                        { state.close(); openPlayer(player) }, { rows = it }, list, state.byButtons)
                }
            } else {
                Progress(track, Modifier.offset(27.dp, 106.dp).width(394.dp).height(28.dp))
                Controls(
                    track = track,
                    command = {
                        state.interaction++
                        command(it)
                    },
                    output = {
                        state.interaction++
                        state.outputs()
                    },
                    modifier = Modifier.offset(y = 140.dp),
                    focusable = !state.pinned,
                    byButtons = state.byButtons,
                )
            }
        }
    }
}

@Composable
internal fun Wave(playing: Boolean, modifier: Modifier) {
    val accent = LocalPanelPalette.current.accent
    val start = remember { FloatArray(10) }
    val target = remember { FloatArray(start.size) }
    var progress by remember { mutableFloatStateOf(0f) }
    val amplitude by animateFloatAsState(if (playing) 1f else 0f, tween(220), label = "Wave amplitude")
    LaunchedEffect(playing) {
        if (!playing) return@LaunchedEffect
        while (true) {
            val energy = Random.nextFloat() * 0.65f + 0.35f
            for (i in start.indices) {
                start[i] += (target[i] - start[i]) * progress
                target[i] = 0.08f + energy * Random.nextFloat() * 0.78f
            }
            progress = 0f
            animate(0f, 1f, animationSpec = tween(Random.nextInt(180, 320), easing = FastOutSlowInEasing)) { value, _ ->
                progress = value
            }
        }
    }
    // Its own layer: it moves on every frame while music plays, and the island's cover, text and buttons don't.
    Canvas(modifier.size(37.dp, 28.dp).graphicsLayer()) {
        target.forEachIndexed { index, peak ->
            val x = (index + 0.5f) * size.width / target.size
            val h = center.y * (start[index] + (peak - start[index]) * progress) * amplitude
            drawLine(accent, Offset(x, center.y - h), Offset(x, center.y + h), 2.5.dp.toPx(), StrokeCap.Round)
        }
    }
}

private fun clock(ms: Long): String {
    val seconds = ms / 1000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}

@Composable
private fun Progress(track: MediaTrack, modifier: Modifier) {
    val accent = LocalPanelPalette.current.accent
    var position by remember(track) { mutableLongStateOf(track.positionAt(SystemClock.elapsedRealtime())) }
    LaunchedEffect(track) {
        while (track.playing && (track.durationMs <= 0 || position < track.durationMs)) {
            delay(1_000)
            position = track.positionAt(SystemClock.elapsedRealtime())
        }
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(clock(position), color = ink.secondary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Canvas(Modifier.weight(1f).height(12.dp)) {
            val end = Offset(size.width, center.y)
            val start = Offset(0f, center.y)
            drawLine(ink.panelBackgroundSelected, start, end, 6.dp.toPx(), StrokeCap.Round)
            if (track.durationMs > 0) {
                val point = Offset(size.width * position / track.durationMs, center.y)
                drawLine(accent, start, point, 6.dp.toPx(), StrokeCap.Round)
            }
        }
        Text(if (track.durationMs > 0) "−" + clock(track.durationMs - position) else str(R.string.live_stream),
            color = ink.secondary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun Controls(track: MediaTrack, command: (MediaCommand) -> Unit, output: () -> Unit, modifier: Modifier, focusable: Boolean = true, byButtons: Boolean = false) {
    val play = remember { FocusRequester() }
    // Only for buttons: after a touch the ring looks like something is on.
    LaunchedEffect(Unit) { if (byButtons) play.requestFocus() }
    val buttons = Modifier.focusProperties { canFocus = focusable }
    Box(modifier.width(448.dp).height(60.dp).focusProperties { exit = { FocusRequester.Cancel } }.focusGroup()) {
        Control(str(R.string.previous), Icons.Rounded.SkipPrevious, Modifier.offset(x = 103.dp).then(buttons), enabled = track.canPrevious) {
            command(MediaCommand.PREVIOUS)
        }
        Control(
            if (track.playing) str(R.string.pause) else str(R.string.play),
            if (track.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            Modifier.offset(x = 194.dp).focusRequester(play).then(buttons),
            enabled = track.canPlayPause,
        ) { command(MediaCommand.PLAY_PAUSE) }
        Control(str(R.string.next), Icons.Rounded.SkipNext, Modifier.offset(x = 285.dp).then(buttons), enabled = track.canNext) {
            command(MediaCommand.NEXT)
        }
        Control(str(R.string.audio_output), Icons.Rounded.Headphones, Modifier.offset(x = 364.dp).then(buttons), small = true, onClick = output)
    }
}

@Composable
private fun Control(
    label: String,
    icon: ImageVector,
    modifier: Modifier,
    small: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val border = if (focused && enabled) Modifier.border(2.5.dp, ink.ringGaugeColors.cpuBase, CircleShape) else Modifier
    Box(
        modifier
            .size(60.dp)
            .then(if (enabled) Modifier else Modifier.alpha(0.45f))
            .then(border)
            .onFocusChanged { focused = it.hasFocus }
            .clip(CircleShape)
            .then(if (enabled) Modifier.panelClick(color = ink.primary, onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        val background = if (small) Modifier.size(52.dp, 42.dp).background(ink.fourth, CircleShape) else Modifier
        Box(background, contentAlignment = Alignment.Center) {
            Icon(icon, label, Modifier.size(if (small) 26.dp else 42.dp), ink.primary)
        }
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun OutputList(
    query: suspend (Int?) -> MediaOutputs,
    onRows: (Int) -> Unit,
    modifier: Modifier,
    byButtons: Boolean,
) {
    var snapshot by remember { mutableStateOf<MediaOutputs?>(null) }
    val requests = remember { Channel<Int>(Channel.CONFLATED) }
    var failed by remember { mutableStateOf(false) }
    // The checkmark moves on tap; Android can take a second or two to move the audio.
    var pending by remember { mutableStateOf<Int?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(requests) {
        pending = null
        failed = false
        snapshot = query(null)
        while (true) {
            // Serialize switches with hot-plug refreshes so a stale read cannot undo a new checkmark.
            val target = withTimeoutOrNull(2_000) { requests.receive() }
            var result = query(target)
            if (target != null) {
                for (attempt in 1..5) {
                    if (!result.available || result.confirmed(target)) break
                    delay(200)
                    result = query(null)
                }
                failed = !result.available || !result.confirmed(target)
            }
            snapshot = result
            if (target != null) pending = null
        }
    }
    val result = snapshot
    val devices = result?.devices.orEmpty()
    val first = devices.firstOrNull { it.active } ?: devices.firstOrNull()
    val manual = result?.manual == true
    val unavailable = failed || result?.available == false || result?.devices?.isEmpty() == true
    LaunchedEffect(devices.size, unavailable, manual) {
        onRows(devices.size + (if (unavailable) 1 else 0) + (if (manual) 1 else 0))
    }
    LaunchedEffect(devices.map { it.id }) { if (first != null && byButtons) focus.requestFocus() }
    Column(modifier.focusProperties { exit = { FocusRequester.Cancel } }.focusGroup().verticalScroll(rememberScrollState())) {
        if (result == null) Text(str(R.string.finding_audio_outputs), Modifier.padding(16.dp), color = ink.secondary)
        devices.forEach { device ->
            val icon = when (device.kind) {
                MediaOutput.Kind.SPEAKER -> Icons.Rounded.Speaker
                MediaOutput.Kind.BLUETOOTH -> Icons.Rounded.Bluetooth
                MediaOutput.Kind.WIRED -> Icons.Rounded.Headphones
                MediaOutput.Kind.USB -> Icons.Rounded.Usb
            }
            val active = pending?.let { it == device.id } ?: device.active
            val interactive = result?.available == true
            OutputRow(
                name = device.label,
                icon = icon,
                modifier = if (device == first) Modifier.focusRequester(focus) else Modifier,
                active = active,
                battery = device.battery?.let { "$it%" },
                onClick = if (interactive) {
                    {
                        if (!active && pending == null) {
                            pending = device.id
                            requests.trySend(device.id)
                        }
                    }
                } else {
                    null
                },
            )
        }
        if (manual) {
            val autoEnabled = pending == null && result?.available == true
            OutputRow(
                name = str(R.string.automatic),
                icon = Icons.Rounded.Refresh,
                modifier = if (autoEnabled) Modifier else Modifier.alpha(0.45f),
                onClick = if (autoEnabled) {
                    {
                        pending = MediaOutputs.AUTOMATIC
                        requests.trySend(MediaOutputs.AUTOMATIC)
                    }
                } else {
                    null
                },
            )
        }
        if (unavailable) {
            val msg = if (!failed && result?.available == false) {
                str(R.string.switching_needs_system_access)
            } else {
                str(R.string.couldnt_switch_audio_check_the_connection)
            }
            OutputMessage(msg)
        }
    }
}

@Composable
private fun OutputMessage(message: String) {
    Text(message, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        color = ink.secondary, fontSize = 17.sp, lineHeight = 22.sp)
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun RemoteOutputs(
    remote: RemotePlayback,
    player: String,
    routes: RemoteRoutes?,
    command: (MediaCommand) -> Unit,
    transfer: suspend (String) -> RemoteRoutes?,
    openPlayer: () -> Unit,
    onRows: (Int) -> Unit,
    modifier: Modifier,
    byButtons: Boolean,
) {
    val targets = routes?.targets.orEmpty()
    var pending by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(pending) {
        val id = pending ?: return@LaunchedEffect
        // A successful transfer switches playbackInfo to local and disposes this list.
        if (transfer(id)?.targets?.containsKey(id) == true) delay(4_000)
        failed = true
        pending = null
    }
    val focus = remember { FocusRequester() }
    val adjustable = remote.volumePercent != null
    val stuck = routes != null && (failed || targets.isEmpty())
    LaunchedEffect(adjustable, targets.size, stuck) {
        onRows(1 + (if (adjustable) 1 else 0) + targets.size + (if (stuck) 2 else 0))
    }
    LaunchedEffect(adjustable, targets.isNotEmpty()) {
        if (byButtons && (adjustable || targets.isNotEmpty())) focus.requestFocus()
    }
    Column(modifier.focusProperties { exit = { FocusRequester.Cancel } }.focusGroup().verticalScroll(rememberScrollState())) {
        OutputRow(remote.name ?: if (player == SPOTIFY) "Spotify Connect" else remote.label,
            Icons.Rounded.Cast, Modifier, active = true)
        if (adjustable) {
            Row(Modifier.fillMaxWidth().height(64.dp), horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically) {
                Control(str(R.string.decrease_remote_volume), Icons.Rounded.VolumeDown, Modifier.focusRequester(focus), small = true) {
                    command(MediaCommand.VOLUME_DOWN)
                }
                Text("${remote.volumePercent}%", Modifier.padding(horizontal = 24.dp),
                    color = ink.primary, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Control(str(R.string.increase_remote_volume), Icons.Rounded.VolumeUp, Modifier, small = true) {
                    command(MediaCommand.VOLUME_UP)
                }
            }
        }
        targets.entries.forEachIndexed { index, (id, name) ->
            val enabled = pending == null
            OutputRow(
                name = if (pending == id) str(R.string.switching_to_x, name) else name,
                icon = Icons.Rounded.Speaker,
                modifier = (if (!adjustable && index == 0) Modifier.focusRequester(focus) else Modifier)
                    .then(if (enabled || pending == id) Modifier else Modifier.alpha(0.45f)),
                onClick = if (enabled) {
                    {
                        failed = false
                        pending = id
                    }
                } else {
                    null
                },
            )
        }
        if (routes == null) OutputMessage(str(R.string.finding_audio_outputs))
        else if (stuck) {
            val spotify = player == SPOTIFY
            OutputMessage(
                when {
                    failed && targets.isNotEmpty() -> str(R.string.couldnt_switch_try_again)
                    spotify -> str(R.string.spotify_cant_move_playback_from_here_switch)
                    else -> str(R.string.this_app_cant_move_playback_from_here)
                },
            )
            OutputRow(if (spotify) str(R.string.open_spotify) else str(R.string.open_the_app), Icons.AutoMirrored.Rounded.OpenInNew,
                Modifier, onClick = openPlayer)
        }
    }
}

private fun MediaOutputs.confirmed(id: Int) =
    if (id == MediaOutputs.AUTOMATIC) !manual else devices.any { it.id == id && it.active }

@Composable
private fun OutputRow(
    name: String,
    icon: ImageVector,
    modifier: Modifier,
    active: Boolean = false,
    battery: String? = null,
    onClick: (() -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val accent = LocalPanelPalette.current.accent
    val ring = if (focused) Modifier.border(2.5.dp, accent, CircleShape) else Modifier
    Row(
        modifier.fillMaxWidth().height(64.dp).padding(vertical = 3.dp).clip(CircleShape)
            .background(if (active) accent.copy(alpha = 0.28f) else ink.fourth).then(ring)
            .onFocusChanged { focused = it.hasFocus }
            .then(if (onClick != null) Modifier.panelClick(color = ink.primary, onClick = onClick) else Modifier.semantics(mergeDescendants = true) {})
            .padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(26.dp), ink.primary)
        Text(name, Modifier.weight(1f), color = ink.primary, fontSize = 19.sp, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (battery != null) Text(battery, color = ink.secondary, fontSize = 16.sp)
        if (active) Icon(Icons.Rounded.Check, str(R.string.active_output), Modifier.size(26.dp), accent)
    }
}
