package fi.voima.thor.replay

import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.games.AndroidAppFacts
import fi.voima.thor.ui.seconds
import android.content.ComponentCallbacks2
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/** Where replay is. [Failed] stays until replay is turned off, on again, or pressed. */
sealed interface ReplayState {
    data object Off : ReplayState
    data object Starting : ReplayState
    /** On, but the top screen is off: nothing is recorded and the buffer is gone. */
    data object Paused : ReplayState
    /** On in [ReplayMode.GAMES_ONLY], waiting for a game on the top screen: capture is stopped (0 CPU / 0 RAM). */
    data object WaitingForGame : ReplayState
    data object Recording : ReplayState
    data class Failed(val problem: ReplayProblem) : ReplayState
}

data class ReplayStatus(val state: ReplayState = ReplayState.Off, val saving: Boolean = false)

/**
 * Instant replay. While [ReplayPrefs.enabled] is on and the top screen is on, a [ReplaySession] keeps the last
 * [ReplayPrefs.length] of the top screen buffered (in RAM when within budget, or on disk for very large buffers);
 * [save] writes the end of it to the gallery.
 *
 * The UI and the panel only call [setEnabled], [press] and [save], and show [status] and [messages]; they hold no
 * replay state of their own. Every start and stop goes through one serial [reconcile], so taps, settings changes and
 * screen changes in any order end in the state the settings and the screen ask for.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Replay private constructor(private val app: Context) {
    val settings = ReplaySettings.get(app)
    private val _status = MutableStateFlow(ReplayStatus())
    val status: StateFlow<ReplayStatus> = _status.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** One-line feedback for whoever shows it (the panel toasts it): saved, failed and how to fix it. */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val control = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val saver = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private class PendingStart(val handle: SessionHandle) {
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        fun cancel() {
            cancelled.set(true)
            handle.stop()
        }
    }

    @Volatile private var ring: SegmentRing? = null
    private var session: SessionHandle? = null
    @Volatile private var startingSession: PendingStart? = null
    private var sessionPrefs: ReplayPrefs? = null
    @Volatile private var topScreenOn = true
    @androidx.annotation.VisibleForTesting
    internal var sessionFactory: (ReplayPrefs, SegmentRing, (ReplayProblem) -> Unit) -> SessionHandle = { p, r, onEnd ->
        ReplaySession(app, p, r, onEnd)
    }
    private val foregroundLock = Any()
    @Volatile private var foregroundPkg: String? = null
    @Volatile private var foregroundKnown = false
    @Volatile private var userGames: Set<String> = emptySet()
    @Volatile private var started = false
    private val appFacts by lazy { AndroidAppFacts(app) }
    private val saveInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Starts following the settings and the top screen. Called once the app's services run; safe to call again. */
    fun start() {
        if (started) return
        started = true
        val dm = app.getSystemService(DisplayManager::class.java)
        topScreenOn = dm.getDisplay(Display.DEFAULT_DISPLAY)?.state.isOn()
        dm.registerDisplayListener(object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(id: Int) {
                if (id != Display.DEFAULT_DISPLAY) return
                val on = dm.getDisplay(id)?.state.isOn()
                if (on != topScreenOn) {
                    setTopScreenOn(on)
                }
            }
            override fun onDisplayAdded(id: Int) = Unit
            override fun onDisplayRemoved(id: Int) = Unit
        }, Handler(Looper.getMainLooper()))
        control.launch {
            cleanStaleDiskRings(File(app.cacheDir, "replay"), exclude = ring?.storageDir)
            settings.state.collect { reconcile() }
        }
        // Not on control: a start blocks that thread, and a game taken off the list has to reach it meanwhile.
        control.launch(Dispatchers.Default) {
            runCatching {
                val powerState = VoimaPower.state(app)
                // Seed the current foreground game in case VoimaPower detected it before Replay.start() ran.
                seedForegroundApp(powerState.value.game)
                powerState
                    .map { it.settings.games.keys }
                    .distinctUntilChanged()
                    .collect { games ->
                        userGames = games
                        if (settings.value.enabled && settings.value.mode == ReplayMode.GAMES_ONLY) {
                            if (!isForegroundGame(foregroundPkg)) startingSession?.cancel()
                            reconcile()
                        }
                    }
            }
        }
    }

    /** Seeds [foregroundPkg] from VoimaPower's snapshot only if no live [setForegroundApp] event has arrived yet. */
    @androidx.annotation.VisibleForTesting
    internal fun seedForegroundApp(pkg: String?) {
        if (pkg == null) return
        val seeded = synchronized(foregroundLock) {
            if (foregroundKnown || foregroundPkg != null) return@synchronized false
            foregroundPkg = pkg
            true
        }
        if (seeded && settings.value.enabled && settings.value.mode == ReplayMode.GAMES_ONLY) {
            reconcile()
        }
    }

    /** Updates the foreground top-screen package from [VoimaPower]'s existing detector (no extra polling). */
    fun setForegroundApp(pkg: String?) {
        val changed = synchronized(foregroundLock) {
            val prev = foregroundPkg
            foregroundKnown = true
            foregroundPkg = pkg
            prev != pkg
        }
        if (changed && settings.value.enabled && settings.value.mode == ReplayMode.GAMES_ONLY) {
            if (pkg == null || !isForegroundGame(pkg)) startingSession?.cancel()
            reconcile()
        }
    }

    @androidx.annotation.VisibleForTesting
    internal fun currentForegroundAppForTest(): String? = foregroundPkg

    fun setEnabled(on: Boolean) {
        if (!on) startingSession?.cancel()
        settings.update { it.copy(enabled = on) }
    }

    @androidx.annotation.VisibleForTesting
    internal fun setTopScreenOn(on: Boolean) {
        topScreenOn = on
        if (!on) startingSession?.cancel()
        reconcile()
    }

    /** The panel tile's press: turns replay on when off, retries after a failure, saves while recording. */
    fun press() {
        val s = _status.value
        when (s.state) {
            ReplayState.Off -> setEnabled(true)
            is ReplayState.Failed -> retry()
            ReplayState.Recording -> save(settings.value.length)
            ReplayState.Starting -> say(str(R.string.replay_is_starting_try_again_in_a_moment))
            ReplayState.Paused -> say(str(R.string.replay_is_paused_while_the_top_screen_is_off))
            ReplayState.WaitingForGame -> say(str(R.string.replay_starts_when_you_open_a_game))
        }
    }

    /** A controller hold: saves while recording, and only explains otherwise (it never turns replay on or restarts). */
    fun saveFromShortcut() {
        when (val s = _status.value.state) {
            ReplayState.Recording -> save(settings.value.length)
            ReplayState.Off -> say(str(R.string.instant_replay_is_off_turn_it_on_under))
            is ReplayState.Failed -> say(s.problem.message)
            else -> press()
        }
    }

    /** Writes the last [length] (or all of the buffer, if less) to the clip folder. */
    fun save(length: ClipLength) {
        if (!saveInFlight.compareAndSet(false, true)) return say(str(R.string.still_saving_the_last_clip))
        val currentRing = ring
        if (currentRing == null) {
            saveInFlight.set(false)
            return say(str(R.string.replay_is_off_press_it_to_turn_it_on))
        }
        val plan = currentRing.plan(length.us, flush = false)
        if (plan == null) {
            saveInFlight.set(false)
            return say(str(R.string.replay_just_started_nothing_to_save_yet))
        }
        _status.update { it.copy(saving = true) }
        // Said before the write, which takes seconds: the press is answered at once.
        say(savingMessage(plan.durationUs, length))
        saver.launch {
            try {
                currentRing.flush()
                val tree = settings.value.clipTree
                val opened = System.nanoTime()
                val output = CaptureFolders.open(app, CaptureKind.CLIP, tree, ClipWriter.fileName())
                // Access to the picked folder is gone for good: back to the default, as the page then shows.
                if (output.lost) settings.update { if (it.clipTree == tree) it.copy(clipTree = null) else it }
                Log.i(TAG, "clip file opened in ${(System.nanoTime() - opened) / 1_000_000} ms")
                val result = ClipWriter.save(app, plan, output)
                notifyClipSaved(app)
                val base = savedMessage(plan.durationUs, length) + if (result.audioOmitted) str(R.string.without_sound) else ""
                say(base + if (output.missing) str(R.string.your_clip_folder_isnt_available_so_it_went, output.folder) else "")
            } catch (t: Throwable) {
                Log.w(TAG, "save failed", t)
                say(str(R.string.couldnt_save_the_clip_free_up_some_space))
            } finally {
                try {
                    currentRing.release(plan)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to release replay segments after saving", e)
                } finally {
                    _status.update { it.copy(saving = false) }
                    saveInFlight.set(false)
                }
            }
        }
    }

    /** For the debug driver: how much is buffered and what it takes in RAM or on disk. */
    internal fun bufferSummary(): String = ring?.let {
        val storage = if (it.inMemory) "ram=${it.bytesBuffered / 1_000_000}MB" else "disk=${it.bytesOnDisk / 1_000_000}MB"
        "buffered=${it.bufferedUs / 1_000_000}s $storage"
    } ?: "no buffer"

    /** Test seam: records into [testRing] as if a session ran, without starting capture. */
    @androidx.annotation.VisibleForTesting
    internal fun recordIntoForTest(testRing: SegmentRing) {
        ring = testRing
        setState(ReplayState.Recording)
    }

    private fun retry() {
        control.launch {
            stopSession()
            closeRing()
            sessionPrefs = null
            setState(ReplayState.Off)
            reconcile()
        }
    }

    private fun reconcile() {
        control.launch {
            val prefs = settings.value
            val prevPrefs = sessionPrefs
            val shouldRecord = prefs.mode != ReplayMode.GAMES_ONLY || isForegroundGame(foregroundPkg)
            when {
                !prefs.enabled -> {
                    stopSession()
                    closeRing()
                    sessionPrefs = null
                    setState(ReplayState.Off)
                }
                !topScreenOn -> {
                    stopSession()
                    closeRing()
                    sessionPrefs = null
                    setState(ReplayState.Paused)
                }
                !shouldRecord -> {
                    stopSession()
                    closeRing()
                    sessionPrefs = null
                    setState(ReplayState.WaitingForGame)
                }
                // Running with these settings, or failed with them: a failure waits for a press or a change.
                prevPrefs == prefs && (session != null || _status.value.state is ReplayState.Failed) -> Unit
                // Only the clip length or mode changed and storage mode is unchanged: update the ring window in place.
                session != null && prevPrefs != null && prefs.sameCaptureAs(prevPrefs) && ring?.inMemory == shouldUseInMemory(prefs) -> {
                    ring?.setWindowUs(prefs.length.us)
                    sessionPrefs = prefs
                }
                else -> {
                    // Sound the player just switched off must not end up in the next clip: what is buffered has it.
                    if (prevPrefs != null && prefs.audio < prevPrefs.audio) {
                        stopSession()
                        closeRing()
                    }
                    startSession(prefs)
                }
            }
        }
    }

    private fun isForegroundGame(pkg: String?): Boolean = ReplayGameClassifier.isGame(
        pkg = pkg,
        selfPackage = appFacts.self,
        homePackages = appFacts.homes(),
        userGames = userGames,
    )

    private fun startSession(prefs: ReplayPrefs) {
        stopSession()
        sessionPrefs = prefs
        val wantInMemory = shouldUseInMemory(prefs)
        val existingRing = ring
        val activeRing = if (existingRing != null && existingRing.inMemory == wantInMemory) {
            existingRing.setWindowUs(prefs.length.us)
            existingRing.beginSession()
            if (existingRing.bufferedUs <= 0L) setState(ReplayState.Starting)
            existingRing
        } else {
            closeRing()
            setState(ReplayState.Starting)
            val created = if (wantInMemory) {
                SegmentRing.inMemory(prefs.length.us)
            } else {
                SegmentRing(newDiskRingDir(File(app.cacheDir, "replay")), prefs.length.us, deleteDirOnClose = true)
            }
            created.also { ring = it }
        }
        lateinit var s: SessionHandle
        s = sessionFactory(prefs, activeRing) { problem ->
            control.launch {
                if (session !== s) return@launch
                stopSession()
                closeRing()
                fail(problem)
            }
        }
        val pending = PendingStart(s)
        startingSession = pending
        val problem = try {
            s.start()
        } finally {
            if (startingSession === pending) startingSession = null
        }
        val cancelled = pending.cancelled.get()
        val cur = settings.value
        val stillWanted = cur.enabled && topScreenOn && (cur.mode != ReplayMode.GAMES_ONLY || isForegroundGame(foregroundPkg))
        if (cancelled) {
            s.stop()
            closeRing()
            sessionPrefs = null
            if (stillWanted) {
                setState(ReplayState.Starting)
                reconcile()
            } else {
                setState(
                    when {
                        !cur.enabled -> ReplayState.Off
                        !topScreenOn -> ReplayState.Paused
                        else -> ReplayState.WaitingForGame
                    },
                )
            }
            return
        }
        if (problem != null) {
            s.stop()
            closeRing()
            if (stillWanted) fail(problem) else sessionPrefs = null
            return
        }
        if (!stillWanted) {
            s.stop()
            closeRing()
            sessionPrefs = null
            setState(
                when {
                    !cur.enabled -> ReplayState.Off
                    !topScreenOn -> ReplayState.Paused
                    else -> ReplayState.WaitingForGame
                },
            )
            return
        }
        session = s
        setState(ReplayState.Recording)
    }

    private fun stopSession() {
        session?.stop()
        session = null
    }

    private fun closeRing() {
        ring?.close()
        ring = null
    }

    private fun fail(problem: ReplayProblem) {
        setState(ReplayState.Failed(problem))
        say(problem.message)
    }

    private fun setState(state: ReplayState) = _status.update { it.copy(state = state) }

    private fun say(message: String) {
        _messages.tryEmit(message)
    }

    private fun Int?.isOn() = this == Display.STATE_ON || this == Display.STATE_VR

    companion object {
        private const val TAG = "VoimaReplay"
        /** Optional hook notified after a clip is successfully saved (e.g. for stick light confirmation flash). */
        @Volatile var onClipSaved: ((Context) -> Unit)? = null
        /** Max ring size kept in RAM slabs (256 MiB); larger buffers fall back to disk-backed segments. */
        const val MAX_IN_MEMORY_BYTES = 256L shl 20
        private val ringSeq = java.util.concurrent.atomic.AtomicLong(0L)
        @Volatile private var instance: Replay? = null
        @Volatile private var instanceApp: Context? = null

        /** Allocates an isolated directory for one disk-backed [SegmentRing] so overlapping saves never collide. */
        internal fun newDiskRingDir(baseDir: File): File {
            val id = ringSeq.incrementAndGet()
            return File(baseDir, "ring-${System.nanoTime()}-$id")
        }

        /** Removes leftover replay buffer files/directories from a previous process, preserving [exclude] if active. */
        internal fun cleanStaleDiskRings(baseDir: File, exclude: File? = null) {
            // The ring and these children use the same parent. Comparing paths needs no filesystem lookup.
            baseDir.listFiles()?.forEach { child ->
                if (child != exclude) child.deleteRecursively()
            }
        }

        internal fun notifyClipSaved(context: Context) {
            runCatching { onClipSaved?.invoke(context) }.onFailure { Log.w(TAG, "onClipSaved hook failed", it) }
        }

        fun get(context: Context): Replay {
            val app = context.applicationContext
            instance?.takeIf { instanceApp === app }?.let { return it }
            return synchronized(this) {
                instance?.takeIf { instanceApp === app } ?: Replay(app).also {
                    instance = it
                    instanceApp = app
                }
            }
        }

        /** Notifies Replay when the top-screen foreground package changes (from `VoimaPower`). */
        fun onForegroundAppChanged(context: Context, pkg: String?) {
            instance?.takeIf { instanceApp === context.applicationContext }?.setForegroundApp(pkg)
        }

        /** Releases unused pooled RAM slabs under memory pressure. */
        fun onTrimMemory(context: Context, level: Int) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
            ) {
                instance?.takeIf { instanceApp === context.applicationContext }?.ring?.trimPool(0)
            }
        }

        /** Stops any active capture session, clears `voima_replay`, and emits default replay settings. */
        fun reset(context: Context) {
            val app = context.applicationContext
            ReplaySettings.get(app).reset()
            instance?.takeIf { instanceApp === app }?.reconcile()
        }

        /** True when the configured ring fits safely within the RAM cap (0 steady-state flash writes). */
        fun shouldUseInMemory(
            prefs: ReplayPrefs,
            maxHeapBytes: Long = Runtime.getRuntime().maxMemory(),
        ): Boolean {
            val estimatedBytes = SegmentRing.ringBudgetBytes(prefs.length.us, prefs.bitsPerSecond)
            val heapCap = if (maxHeapBytes > 0L) (maxHeapBytes * 60L) / 100L else MAX_IN_MEMORY_BYTES
            return estimatedBytes <= minOf(MAX_IN_MEMORY_BYTES, heapCap)
        }

        /** "Saving last 1 min…", or how much there is when less was buffered, as [savedMessage]. */
        fun savingMessage(durationUs: Long, asked: ClipLength): String = str(R.string.saving_last_x, clipLabel(durationUs, asked))

        /** "Saved last 1 min" when the clip covers what was asked; otherwise how much there was, e.g. "Saved last 42 s". */
        fun savedMessage(durationUs: Long, asked: ClipLength): String = str(R.string.saved_last_x, clipLabel(durationUs, asked))

        private fun clipLabel(durationUs: Long, asked: ClipLength): String {
            if (durationUs >= asked.us) return asked.label
            return seconds(((durationUs + 500_000) / 1_000_000).coerceAtLeast(1))
        }
    }
}
