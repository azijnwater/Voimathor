package fi.voima.thor.recents

import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
import android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND
import android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN
import android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import fi.voima.thor.R
import fi.voima.thor.core.Thor
import fi.voima.thor.core.str
import fi.voima.thor.dual.HomeApps
import fi.voima.thor.panel.controls.FocusLock
import fi.voima.thor.panel.controls.FocusLockHold
import fi.voima.thor.panel.controls.FocusLockOutcome
import fi.voima.thor.panel.controls.OverviewProxyBinder
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.overlay.DisplaySizeWatch
import fi.voima.thor.panel.overlay.PanelOverlayHost
import fi.voima.thor.panel.overlay.ScreenBlankingHost
import fi.voima.thor.panel.overlay.physicalSize
import fi.voima.thor.panel.overlay.realSize
import fi.voima.thor.panel.root.OpenTask
import fi.voima.thor.panel.root.RecentTasks
import fi.voima.thor.ui.OverlayHost
import fi.voima.thor.ui.components.FaceButtons
import fi.voima.thor.ui.components.faceButtons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.abs

/** Manages the Thor's focus lock while recent apps is open. */
internal interface RecentsFocusLock {
    fun acquire(): FocusLockHold
    fun release(hold: FocusLockHold): FocusLockOutcome

    companion object {
        val UNLOCKED = object : RecentsFocusLock {
            private val auto = FocusLock(ThorSystemControls.FOCUS_LOCK_AUTO, 0)
            override fun acquire() = FocusLockHold(auto, auto, overridden = false)
            override fun release(hold: FocusLockHold) = FocusLockOutcome(auto, "unchanged")
        }
    }
}

/**
 * The recent apps screen over the top screen. A window and not an activity, so the game under it stays as it is. Nothing of it
 * exists while it is closed: no window, thread, listener or picture.
 */
internal class RecentApps(
    private val app: Context,
    private val root: RecentsRoot,
    /** An app on the bottom screen was opened, which the panel would cover. */
    private val onBottomApp: () -> Unit,
    private val say: (String) -> Unit,
    private val bottomScreenOn: () -> Boolean = { true },
    /** The player gave the buttons to the bottom screen for good, with Focus Mode. */
    private val buttonsStayBelow: () -> Boolean = { false },
    /** The app the player picked for Home on each screen. */
    private val homeApp: (Int) -> String? = { null },
    private val focusLock: RecentsFocusLock = RecentsFocusLock.UNLOCKED,
    private val swapStayApps: () -> Set<String> = { emptySet() },
    private val swapScreens: () -> Int = { -1 },
    /** Installs WindowSessionProxy so recent apps attaches as privileged type 2021 (immune to HIDE_NON_SYSTEM_OVERLAY_WINDOWS). */
    private val installSession: (() -> Boolean)? = null,
    /** Root closed a card of this app. */
    private val onClosed: (String) -> Unit = {},
    private val buttons: @Composable () -> FaceButtons = { faceButtons() },
) {
    @Volatile private var session: Session? = null
    private var pendingRelease: Job? = null
    private val _isOpen = MutableStateFlow(false)
    val isOpen: StateFlow<Boolean> = _isOpen.asStateFlow()

    /** Opens it, or closes it when it is open. [instead] runs when it can't open, for any reason. Main thread. */
    fun toggle(eager: Boolean = false, instead: () -> Unit) {
        val open = session
        if (open != null && open.called) return open.out()
        if (open != null && open.buttonPrewarm && !open.called) return open.appearButton(instead, eager)
        open?.end(null)
        if (!android.provider.Settings.canDrawOverlays(app) || !inUse()) return instead()
        _isOpen.value = true
        session = Session(instead, eagerOpened = eager).also { it.start() }
    }

    /** A button that opens recent apps went down: prepare the list, front picture and invisible window while the finger is down. */
    fun buttonDown() {
        MAIN.launch {
            if (session != null || !android.provider.Settings.canDrawOverlays(app) || !inUse()) return@launch
            session = Session({}, buttonPrewarm = true).also { it.start() }
        }
    }

    /** Disposes an unshown button-down prewarm (the press became a hold or combination). */
    fun cancelPrewarm() {
        MAIN.launch {
            session?.takeIf { it.buttonPrewarm && !it.called }?.end(null)
        }
    }

    /** Closes an eagerly opened or prewarmed screen at once without a trace when a second press wins within TWICE_MS. */
    fun cancelEager() {
        MAIN.launch {
            session?.takeIf { it.eagerOpened || (it.buttonPrewarm && !it.called) }?.end("second press")
        }
    }

    /**
     * Android follows a swipe up. It may end in recent apps, so everything is made ready behind the scenes: at the pause ours has to
     * be there before Android's slides in. [overHome]: Android shows its recent apps from the first move there, so its swipe ends at
     * once, and what it would have done is done here. [instead] opens Android's own when that has ended and ours can't open. Main thread.
     */
    fun swipeTaken(overHome: Boolean, selfTaken: Boolean = false, instead: () -> Unit) {
        val open = session
        // A swipe up while recent apps is already open closes it (returns home) instead of closing and re-opening it.
        if (open != null && open.called) {
            swipedClosedAt = SystemClock.elapsedRealtime()
            open.goHome("swiped home")
            return
        }
        if (swipedClosedAt >= 0 && SystemClock.elapsedRealtime() - swipedClosedAt < SWIPE_CLOSE_GUARD_MS) return
        open?.end("swiped away")
        if (!android.provider.Settings.canDrawOverlays(app) || !inUse()) return
        session = Session(instead, swipe = true, overHome = overHome, selfTaken = selfTaken).also { it.start() }
    }

    /** The same moment, on the thread that hears it first: Android's may not slide in while ours is still being drawn. */
    fun swipePausing() { session?.endIfNotReady() }

    /** The pause that brings up Android's recent apps. Ours comes in its place. */
    fun swipePaused() {
        session?.appear()
    }

    /** The finger is [up] above where it began, on a screen 1080 high. */
    fun swipeMoved(up: Float) { session?.follow(up) }

    /** The app the last swipe began over, [RecentTasks.HOME], or null when that isn't known. */
    var swipedFrom: Int? = null
        private set
    /** Android was told that the last swipe can't end in its own recent apps. */
    @Volatile var menuHeld = false
        private set

    /** The swipe is over, and it should have opened this. */
    fun openAfterAll() { if (session == null) toggle {} }

    /** The swipe ended without a pause, or after one in something else than recent apps. */
    fun swipeEnded(home: Boolean, sideways: Boolean = false) {
        val open = session?.takeIf { it.swipe } ?: return
        if (!open.called) return open.retreat(animate = !home && !sideways).also { if (home && open.overHome) goHome() }
        if (home) open.goHome("swiped home") else open.out()
    }

    /** A swipe up over this screen, which hides Android's bars, so Android leaves the swipe to it. Main thread. */
    fun swipedOver() {
        val open = session?.takeIf { isOpen.value } ?: return
        open.goHome("swiped home")
    }

    /** Opens it over Android's recents, which has [under] behind it: a task, or [RecentTasks.HOME]. When it can't, Android's stays. */
    fun takeOver(under: Int) {
        if (session != null || !android.provider.Settings.canDrawOverlays(app) || !inUse()) return
        _isOpen.value = true
        session = Session({}, under).also { it.start() }
    }

    /** Puts Android's recents away again. */
    fun backTo(under: Int) {
        if (under == RecentTasks.HOME) {
            goHome()
            val lane = Lane("recents")
            MAIN.launch {
                lane.ask(ACT_MS) { root.dismissOverview() }
                lane.end()
            }
            return
        }
        val lane = Lane("recents")
        MAIN.launch {
            lane.ask(ACT_MS) { root.act(RecentTasks.OPEN, under) }
            lane.end()
        }
    }

    /**
     * A close left [screen] with nothing or Android's recents in front, -1 for none. With one home app on both screens Android throws away
     * the one that is covered, so there may be no home to come back to. Looks once more when that has settled, and opens home if it is still so.
     */
    fun homeIfBare(screen: Int) {
        if (screen < 0) return
        MAIN.launch {
            delay(SETTLED_MS)
            if (!inUse() || screen == Thor.BOTTOM_DISPLAY && !bottomScreenOn()) return@launch
            val lane = Lane("recents-home")
            if (lane.ask(ACT_MS) { root.bare(screen) } == true) {
                RecentsLog.add("nothing in front on screen $screen after a close, opens home")
                if (screen == Thor.TOP_DISPLAY) {
                    session?.ignoreHomeKeyUntil = SystemClock.elapsedRealtime() + IGNORE_HOME_KEY_MS
                    backTo(RecentTasks.HOME)
                } else {
                    goHome(screen)
                    lane.ask(ACT_MS) { root.act(RecentTasks.FOCUS_TOP, -1) }
                }
            }
            lane.end()
        }
    }

    private var closedByAndroidAt = -1L
    private var swipedClosedAt = -1L
    /** Its receiver and that of who asks hear the same message, in either order. */
    val closedByAndroidJustNow: Boolean
        get() = session != null || closedByAndroidAt >= 0 && SystemClock.elapsedRealtime() - closedByAndroidAt < SAME_MESSAGE_MS

    /** The app the player picked for Home on [display], or Android's own. */
    private fun goHome(display: Int = Thor.TOP_DISPLAY) =
        home(HomeApps.startOf(app, homeApp(display), display) ?: HomeApps.androidsOwn(app, display), display)

    /** Root knows Android's home app, but not a launcher that the player picked for Home here. */
    private fun openApps(): List<OpenTask>? {
        val homes = listOfNotNull(homeApp(Thor.TOP_DISPLAY), homeApp(Thor.BOTTOM_DISPLAY)).filter { HomeApps.hasHomeScreen(app, it) }
        return root.list()?.filter { it.app !in homes }
    }

    /** The picture of the app that was last on the top screen. Never starts a root process for it. */
    fun lastTopPicture(): Bitmap? {
        if (!root.ready) return null
        val task = openApps()?.firstOrNull { (it.display == Thor.TOP_DISPLAY || it.display == -1) && it.app != app.packageName } ?: return null
        return root.picture(task.id)?.bitmap
    }

    private fun home(start: Intent, display: Int = Thor.TOP_DISPLAY) {
        runCatching {
            app.startActivity(
                start.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                ActivityOptions.makeBasic().setLaunchDisplayId(display).toBundle(),
            )
        }.onFailure { Log.w(TAG, "home", it) }
    }

    /** The player goes home, on the top screen when [top]. From any thread. */
    fun dismiss(top: Boolean = true) {
        // Asked for every press of Home, open or not.
        if (isOpen.value) MAIN.launch { session?.let { if (!top || !it.fadeOverHome("Home")) it.end("Home", goesHome = top) } }
    }

    private fun bottomAspect(): Float {
        val display = app.getSystemService(DisplayManager::class.java)?.getDisplay(Thor.BOTTOM_DISPLAY) ?: return Stage.BOTTOM_ASPECT
        val (w, h) = realSize(display, 1240 to 1080)
        val longSide = maxOf(w, h)
        val shortSide = minOf(w, h)
        return if (shortSide > 0) longSide.toFloat() / shortSide else Stage.BOTTOM_ASPECT
    }

    /** On the lock screen and with the screens off, Android decides what may open. */
    private fun inUse() = app.getSystemService(PowerManager::class.java).isInteractive &&
        !app.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    /** [under]: what is behind Android's recents, when it opens over that. */
    private inner class Session(
        private var instead: () -> Unit,
        private var under: Int? = null,
        val swipe: Boolean = false,
        val overHome: Boolean = false,
        val selfTaken: Boolean = false,
        val buttonPrewarm: Boolean = false,
        var eagerOpened: Boolean = false,
    ) : RowActions {
        private val prewarmed get() = swipe || buttonPrewarm
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private val lane = Lane("recents")
        private val pictures = Lane("recents-pictures")
        private val requests = Channel<suspend () -> RootAnswer?>(Channel.UNLIMITED)
        private var waiting = 0
        /** Those of [waiting] that can bring another app in front. */
        private var changes = 0
        private var openDone: CompletableDeferred<Unit>? = null
        private var host: OverlayHost? = null
        private val displays = app.getSystemService(DisplayManager::class.java)
        private val sizeWatch = DisplaySizeWatch(displays, Thor.TOP_DISPLAY, TOP_SIZE, ::physicalSize) { w, h ->
            RecentsLog.add("the screen turned to ${w}x$h")
            host?.change { width = w; height = h }
        }
        private var backdrop by mutableStateOf<Backdrop>(if (under != null || swipe && !overHome) Backdrop.Plain else Backdrop.Home)
        private var androidsGone = (under == null && !swipe) || selfTaken
        /** The player paused or let go of the button, so it has to show. Before that it only prepares behind the scenes. */
        var called = !prewarmed
            private set
        private var appeared = !prewarmed
        private var openedAt = 0L
        private val startedAt = SystemClock.elapsedRealtime()
        var ignoreHomeKeyUntil = 0L
        private val held = mutableListOf<ImageBitmap>()
        private var carryOut: Job? = null
        /** Asks for the buttons while they are elsewhere. */
        private var watch: Job? = null
        private var lostAt = 0L
        private var leaving = false
        private var focusHold: FocusLockHold? = null
        /** Goes on after the end: what it writes has to be put back. */
        private var taking: Job? = null
        /** Apps go by their place in the list in [RecentsLog]. */
        private var numbers = emptyMap<Int, Int>()
        var row: RecentsRow? = null
            private set

        private val swipeEnd = CompletableDeferred<Boolean>()
        private val swipeEnds = AtomicBoolean()

        @Volatile private var cantOpen = false

        /** Android may open its own after all. */
        private fun letAndroid() {
            if (!menuHeld) return
            menuHeld = false
            val lane = Lane("recents-hold")
            OFF_MAIN.launch { lane.ask(ACT_MS) { root.holdOverview(false) }; lane.end() }
        }

        private fun giveUp() {
            letAndroid()
            end("it couldn't open, so Android's own does")
            if (swipeEnds.get()) instead()
        }

        /** From any thread. */
        fun endIfNotReady() { if (swipe && !selfTaken && !(drawn && pictured) && !cantOpen) endAndroidsSwipe() }

        private fun endAndroidsSwipe() {
            if (!swipeEnds.compareAndSet(false, true)) return
            val lane = Lane("recents-swipe")
            OFF_MAIN.launch {
                val asked = SystemClock.elapsedRealtime()
                val done = lane.ask(ACT_MS) { root.endSwipe() } == true
                RecentsLog.add(if (done) "Android's swipe ended in ${since(asked)}" else "Android's swipe was over already")
                swipeEnd.complete(done)
                lane.end()
            }
        }

        fun start() {
            if (swipe) {
                swipedFrom = null
                menuHeld = false
                if (!selfTaken) {
                    val lane = Lane("recents-hold")
                    OFF_MAIN.launch {
                        val done = lane.ask(ACT_MS) { root.holdOverview(true) } == true
                        // It may be known by now that ours can't open.
                        if (done && cantOpen) lane.ask(ACT_MS) { root.holdOverview(false) } else menuHeld = done
                        lane.end()
                    }
                }
                // The end of a swipe comes from the helper, and that can be gone.
                scope.launch { delay(SWIPE_MOST_MS); if (!called) end(null) }
            }
            if (selfTaken) {
                swipeEnd.complete(true)
            } else if (overHome) {
                endAndroidsSwipe()
            }
            scope.launch {
                val opened = runCatching { open() }.onFailure {
                    // The player went on before it was ready.
                    if (it is CancellationException) throw it
                    Log.w(TAG, "open", it)
                }.getOrDefault(false)
                if (!opened && swipe) {
                    cantOpen = true
                    letAndroid()
                    if (called) giveUp()
                    return@launch
                }
                if (!opened && buttonPrewarm) {
                    cantOpen = true
                    if (called) {
                        end("it couldn't open, so Android's own does")
                        instead()
                    } else {
                        end(null)
                    }
                    return@launch
                }
                if (!opened) {
                    end(if (under == null) "it couldn't open, so Android's own does" else "it couldn't open, so Android's own stays")
                    instead()
                }
            }
        }

        private suspend fun open(): Boolean {
            // A swipe can't wait for what the last one still does. It only takes the focus lock once it shows.
            if (!swipe) pendingRelease?.join()
            val asked = SystemClock.elapsedRealtime()
            val tasks = lane.ask(if (root.ready) LIST_MS else START_MS) { openApps() }
            if (tasks == null) {
                RecentsLog.add("root gave no list in ${since(asked)}")
                return false
            }
            numbers = tasks.withIndex().associate { (i, task) -> task.id to i + 1 }
            val row = RecentsRow(scope, this, bottomAspect())
            if (swipe) under = tasks.firstOrNull { it.visible && it.display == Thor.TOP_DISPLAY }?.id ?: RecentTasks.HOME
            val front = under ?: tasks.firstOrNull { it.visible && it.display == Thor.TOP_DISPLAY }?.id ?: -1
            if (swipe) swipedFrom = under
            // Without privileged type 2021, non-system overlays are hidden over Settings/PermissionController.
            if (installSession == null && under != null && tasks.firstOrNull { it.id == under }?.app in HIDE_OVERLAY_APPS) {
                RecentsLog.add("left Android's recents alone over a system screen that hides overlays")
                return false
            }
            // Run labels, Home card, focus lock, and (on a button press) the front app's picture in parallel so the first frame comes faster.
            val (cards, home, frontPic) = coroutineScope {
                val cardsDef = async { cards(tasks) }
                val homeDef = async { homeCard() }
                val focusDef = if (!prewarmed) async { takeFocusLock() } else null
                val picDef = if (under == null && front > 0) async { fetchPicture(front) } else null
                focusDef?.await()
                Triple(cardsDef.await(), homeDef.await(), picDef?.await())
            }
            val bottomFront = tasks.firstOrNull { it.visible && it.display == Thor.BOTTOM_DISPLAY }?.id ?: -1
            // Android's recents has the app small already, so the row comes up as it is.
            // Over the home screen Android's swipe has ended by then, so there it can come up from below.
            val rises = (overHome && under == RecentTasks.HOME) || (buttonPrewarm && front < 0)
            if (!rises && under != null) backdrop = Backdrop.Plain
            val follows = swipe && !rises
            row.fill(
                home, cards, front,
                inPlace = under != null && !rises && !follows,
                bottomFrontId = bottomFront,
                rises = rises,
                follows = follows,
                waits = buttonPrewarm && !rises,
            )
            // On a button press the front picture was fetched in parallel above; blur crossfades in via followFront() after show().
            if (under == null) row.front?.let {
                if (frontPic != null) held += frontPic
                it.picture = frontPic?.let(Picture::Shot) ?: Picture.None
            }
            // Under a finger every millisecond counts, so the window and the picture come at the same time.
            if (swipe) scope.launch {
                row.front?.let { load(it) }
                pictured = true
                row.front?.let { backdropFor(it) }
            }
            if (buttonPrewarm) {
                pictured = true
                row.front?.let { scope.launch { backdropFor(it) } }
            }
            if (follows && !swipeEnds.get()) row.follow(up)
            if (!show(row)) return false
            if (host?.attachedType != PanelOverlayHost.TYPE_BOOT_PROGRESS &&
                under != null && tasks.firstOrNull { it.id == under }?.app in HIDE_OVERLAY_APPS
            ) {
                RecentsLog.add("fallback type ${host?.attachedType} would be hidden over system screen; leaving Android's alone")
                return false
            }
            this.row = row
            scope.launch {
                snapshotFlow { row.calm && row.shown }.first { it }
                if (!leaving) RecentsLog.add("settled after ${since(if (prewarmed) openedAt else asked)}")
            }
            if (buttonPrewarm) {
                listed = tasks
                if (rises) scope.launch { restButtonWhenDrawn(row) }
                scope.launch { loadIcons(row) }
                scope.launch { loadNearby(row) }
                scope.launch {
                    delay(BUTTON_PREWARM_TIMEOUT_MS)
                    if (!called && !leaving) end(null)
                }
                if (called) revealButton(row)
                return true
            }
            if (swipe) {
                listed = tasks
                host?.rootView?.viewTreeObserver?.registerFrameCommitCallback { drawn = true }
                if (rises) scope.launch { restWhenDrawn(row) } else scope.launch { previewOverApp(row) }
                scope.launch { loadIcons(row) }
                scope.launch { loadNearby(row) }
                // Never leave an invisible pre-warmed window behind if the swipe's end event was lost.
                scope.launch {
                    delay(PREWARM_TIMEOUT_MS)
                    if (!called && !leaving) {
                        RecentsLog.add("swipe prewarm timed out, cleaning up invisible window")
                        end(null)
                    }
                }
                if (called) reveal(row)
                return true
            }
            RecentsLog.add("open after ${since(asked)}, ${tasks.size} apps, in front ${number(front)}, on the bottom screen ${tasks.count { it.display == Thor.BOTTOM_DISPLAY }}")
            carryOut = MAIN.launch { for (request in requests) request() }
            if (under == null) {
                OFF_MAIN.launch { lane.ask(ACT_MS) { root.act(RecentTasks.FOCUS_TOP, -1) } }
            } else scope.launch { putAndroidsAway(row) }
            scope.launch { loadNearby(row) }
            scope.launch { loadIcons(row) }
            scope.launch { followFront(row) }
            if (under == null && host?.rootView?.hasWindowFocus() != true) buttons(row, here = false)
            // Nothing can be pressed before the first frame.
            scope.launch { delay(FIRST_FRAME_MS); if (!row.shown && !leaving) end("no frame came") }
            return true
        }

        /** It stands where the movement starts, and that is what its last frame shows. */
        private var resting = false

        private suspend fun restWhenDrawn(row: RecentsRow) {
            frame()
            if (appeared || leaving) return
            row.rest()
            frame()
            resting = true
            if (appeared || leaving) return
            // Rise with the finger right away over the home screen, without waiting for neighbour bitmaps.
            val ended = if (selfTaken) true else (withTimeoutOrNull(HOME_SWIPE_END_MS) { swipeEnd.await() } == true)
            if (!ended || appeared || leaving) return
            previews = true
            host?.change { showing() }
            row.follow(up)
        }

        private suspend fun restButtonWhenDrawn(row: RecentsRow) {
            repeat(2) { frame() }
            if (appeared || leaving) return
            row.rest()
            repeat(2) { frame() }
            resting = true
        }

        /** Covers Android's wallpaper over an app only once the front snapshot is actually drawn and committed to the GPU buffer. */
        private suspend fun previewOverApp(row: RecentsRow) {
            snapshotFlow { (row.front?.picture != Picture.Loading && up >= PREVIEW_UP_PX) || appeared || leaving }.first { it }
            if (appeared || leaving || swipeEnds.get()) return
            row.follow(up)
            // Let Compose recompose and commit the front bitmap to SurfaceFlinger while alpha is still 0, so no empty grey card ever shows.
            repeat(2) { frame() }
            if (appeared || leaving || swipeEnds.get()) return
            previews = true
            host?.change { showing() }
            row.follow(up)
        }

        /** Android makes a window that lets touches through 20 % see-through at once, so while it shows it takes them. */
        private fun WindowManager.LayoutParams.showing() {
            alpha = 1f
            flags = flags and FLAG_NOT_TOUCHABLE.inv()
        }

        private var up by mutableStateOf(0f)
        /** The row shows already, before the pause. */
        private var previews = false

        fun follow(up: Float) {
            if (!swipe || called) return
            this.up = up
            // Once Android's swipe has ended the app fills the screen again, and the row begins from there.
            if (previews || !overHome && !swipeEnds.get()) row?.follow(up)
        }

        /** The swipe ended before a pause. */
        fun retreat(animate: Boolean = true) {
            val row = row
            if (!animate || !previews || row == null) return end(null)
            row.retreat()
            scope.launch { delay(LEAVE_MS); end(null) }
        }

        /** Its first frame is ready, out of sight. */
        @Volatile private var drawn = false
        /** The app in front has its picture, or won't get one. */
        @Volatile private var pictured = false
        private var listed = emptyList<OpenTask>()

        private suspend fun takeFocusLock() = MAIN.async {
            val hold = withContext(Dispatchers.IO) { focusLock.acquire() }
            focusHold = hold
            RecentsLog.add(
                "focus lock before: ${hold.before.label}, during: ${hold.during.label} (${if (hold.overridden) "temporary" else "unchanged"})",
            )
        }.also { taking = it }.await()

        /** Now it shows, or as soon as it is ready. */
        fun appear() {
            if (!swipe || called) return
            called = true
            if (cantOpen) return giveUp()
            openedAt = SystemClock.elapsedRealtime()
            _isOpen.value = true
            row?.let(::reveal)
        }

        /** Button released: show the prewarmed window immediately. */
        fun appearButton(newInstead: () -> Unit, eager: Boolean) {
            if (!buttonPrewarm || called) return
            instead = newInstead
            eagerOpened = eager
            called = true
            if (cantOpen) {
                end("it couldn't open, so Android's own does")
                instead()
                return
            }
            openedAt = SystemClock.elapsedRealtime()
            _isOpen.value = true
            row?.let(::revealButton)
        }

        private fun revealButton(row: RecentsRow) {
            if (appeared) return
            if (!inUse()) return end("the screen is locked")
            appeared = true
            if (row.front == null && !resting) row.rest()
            host?.change {
                showing()
                flags = flags and FLAG_NOT_FOCUSABLE.inv()
            }
            host?.rootView?.windowInsetsController?.hide(WindowInsets.Type.systemBars())
            row.begin()
            OFF_MAIN.launch { lane.ask(ACT_MS) { root.act(RecentTasks.FOCUS_TOP, -1) } }
            RecentsLog.add("shows after ${since(openedAt)}, ${listed.size} apps, in front ${number(row.front?.id ?: -1)}, on the bottom screen ${listed.count { it.display == Thor.BOTTOM_DISPLAY }}")
            carryOut = MAIN.launch { for (request in requests) request() }
            scope.launch { pendingRelease?.join(); takeFocusLock() }
            scope.launch { followFront(row) }
            if (host?.rootView?.hasWindowFocus() != true) buttons(row, here = false)
            scope.launch { delay(FIRST_FRAME_MS); if (!row.shown && !leaving) end("no frame came") }
        }

        private fun reveal(row: RecentsRow) {
            if (appeared) return
            appeared = true
            if (!overHome || under != RecentTasks.HOME) {
                if (previews) { row.begin(); return showNow(row) }
                // Wait for the front bitmap AND 2 Compose frames while alpha is still 0, so cold start never flashes an empty grey card.
                scope.launch {
                    if (!pictured) withTimeoutOrNull(PICTURE_LATE_MS) { while (!pictured) frame() }
                    if (swipeEnds.get()) row.follow(0f)
                    repeat(2) { frame() }
                    if (leaving) return@launch
                    row.begin()
                    showNow(row)
                }
                return
            }
            if (previews) { androidsGone = true; row.begin(); return showNow(row) }
            scope.launch {
                // With Android's swipe still there it has to cover that; if endSwipe() is still spinning after 120 ms
                // (e.g. 0 apps open, so Android's recents never started), check overview() instead of stalling 400 ms.
                androidsGone = if (selfTaken) {
                    true
                } else {
                    when (withTimeoutOrNull(HOME_SWIPE_END_MS) { swipeEnd.await() }) {
                        true -> true
                        false -> false
                        null -> lane.ask(OVERVIEW_CHECK_MS) { root.overview() }?.showing == false
                    }
                }
                if (!androidsGone) {
                    backdrop = Backdrop.Plain
                    row.begin(covers = true)
                } else if (!resting) {
                    // The frame out of sight has the row nearly in place, and that would flash.
                    row.rest()
                    frame()
                }
                showNow(row)
                row.begin()
            }
        }

        private fun showNow(row: RecentsRow) {
            if (!inUse()) return end("the screen is locked")
            host?.change {
                showing()
                flags = flags and FLAG_NOT_FOCUSABLE.inv()
            }
            // Re-hide system bars once focusable so Android never insets our backdrop below the status bar.
            host?.rootView?.windowInsetsController?.hide(WindowInsets.Type.systemBars())
            OFF_MAIN.launch { lane.ask(ACT_MS) { root.act(RecentTasks.FOCUS_TOP, -1) } }
            RecentsLog.add("shows after ${since(openedAt)}, ${listed.size} apps, in front ${number(under ?: -1)}, on the bottom screen ${listed.count { it.display == Thor.BOTTOM_DISPLAY }}")
            carryOut = MAIN.launch { for (request in requests) request() }
            scope.launch {
                // Android's swipe ends behind this screen, never in sight.
                if (!overHome) {
                    repeat(COVERED_FRAMES) { frame() }
                    endAndroidsSwipe()
                }
                val ended = swipeEnd.await()
                if (!ended && menuHeld) {
                    // It ends by itself then, and not in its menu.
                    for (i in 0 until HELD_TRIES) {
                        if (lane.ask(OVERVIEW_CHECK_MS) { root.overview() }?.showing != true) break
                        delay(HELD_STEP_MS)
                    }
                }
                if (ended || menuHeld) {
                    androidsGone = true
                    backdropFor(row.front)
                    if (host?.rootView?.hasWindowFocus() != true) buttons(row, here = false)
                } else {
                    putAndroidsAway(row)
                }
            }
            scope.launch { pendingRelease?.join(); takeFocusLock() }
            scope.launch { followFront(row) }
            scope.launch { delay(FIRST_FRAME_MS); if (!row.shown && !leaving) end("no frame came") }
        }

        /** Dismisses Android's recents immediately behind our opaque window so it never shows through or flashes on close. */
        private suspend fun putAndroidsAway(row: RecentsRow) {
            val front = row.front
            if (front != null) {
                request(RecentTasks.OPEN, front)
                androidsGone = true
            } else if (under == RecentTasks.HOME) {
                home()
                ignoreHomeKeyUntil = SystemClock.elapsedRealtime() + IGNORE_HOME_KEY_MS
                lane.ask(ACT_MS) { root.dismissOverview() }
                var gone = false
                for (i in 0 until OVERVIEW_CHECK_TRIES) {
                    if (lane.ask(OVERVIEW_CHECK_MS) { root.overview() }?.showing == false) {
                        gone = true
                        break
                    }
                    delay(OVERVIEW_CHECK_STEP_MS)
                }
                androidsGone = gone
                if (gone && homeApp(Thor.TOP_DISPLAY) != null) home()
            }
            backdropFor(row.front)
            if (host?.rootView?.hasWindowFocus() != true) buttons(row, here = false)
        }

        private suspend fun cards(tasks: List<OpenTask>): List<AppCard> = withContext(Dispatchers.IO) {
            val pm = app.packageManager
            tasks.map { task ->
                val name = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(task.app, 0)).toString() }.getOrDefault(task.app)
                // An app that doesn't run opens on the top screen.
                AppCard(task.id, task.app, name, if (task.display == Thor.BOTTOM_DISPLAY) Thor.BOTTOM_DISPLAY else Thor.TOP_DISPLAY)
            }
        }

        private suspend fun homeCard(): AppCard = withContext(Dispatchers.IO) {
            val home = homeApp(Thor.TOP_DISPLAY)?.takeIf { HomeApps.startOf(app, it, Thor.TOP_DISPLAY) != null } ?: OverviewProxyBinder.resolveHomePackage(app)
            // Android has no pictures of the home screen; show "Home" with our Home icon instead of the launcher's name/icon.
            AppCard(HOME_ID, home, str(R.string.home_screen), Thor.TOP_DISPLAY, home = true).apply { picture = Picture.None }
        }

        private fun show(row: RecentsRow): Boolean {
            // Type 2021 sits above the lock screen, so re-check interactivity/keyguard right before attaching.
            if (!inUse()) return false
            val size = displays?.getDisplay(Thor.TOP_DISPLAY)?.let { physicalSize(it, TOP_SIZE) } ?: return false
            val window = OverlayHost(app, Thor.TOP_DISPLAY, takesFocus = true, adjust = {
                title = TITLE
                flags = flags or FLAG_FULLSCREEN or FLAG_ALT_FOCUSABLE_IM
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                if (!appeared) {
                    alpha = 0f
                    flags = flags or FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCHABLE
                }
            }, onKey = { event ->
                if (!row.shown && padButton(event) == PadButton.B && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) out()
                key(row, event)
            }, installSession = installSession)
            if (!window.show(size.first, size.second) { RecentsScreen(row, buttons(), solid = swipe) { backdrop } }) return false
            val fellBack = installSession != null && window.attachedType != PanelOverlayHost.TYPE_BOOT_PROGRESS
            RecentsLog.add(
                "attached ${size.first}x${size.second} as type ${window.attachedType}" +
                    if (fellBack) ", the fallback (may be hidden by permission popups)" else "",
            )
            host = window
            sizeWatch.start(size)
            val view = window.rootView as FrameLayout
            RecentsLog.add("configuration ${view.resources.configuration}")
            // While a view group has the focus, Android can take the first press of the D-pad to leave touch mode.
            val focus = View(view.context).apply { isFocusable = true; isFocusableInTouchMode = true }
            view.addView(focus, FrameLayout.LayoutParams(1, 1))
            focus.requestFocus()
            view.viewTreeObserver.addOnWindowFocusChangeListener { buttons(row, it) }
            // The window with the focus decides about the bars, and a game's are hidden.
            view.windowInsetsController?.hide(WindowInsets.Type.systemBars())
            app.registerReceiver(closes, IntentFilter().apply {
                addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }, Context.RECEIVER_NOT_EXPORTED)
            if (!inUse()) {
                end("the screen is locked")
                return false
            }
            scope.launch { snapshotFlow { backdrop is Backdrop.Home && row.shown }.collect(::blurBehind) }
            return true
        }

        private val closes = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_ON) {
                    if (!inUse()) end("the screen is locked")
                    return
                }
                val why = intent.getStringExtra("reason")
                if (why == "homekey" && SystemClock.elapsedRealtime() < ignoreHomeKeyUntil) return
                // Android sends it at the start of the very swipe that opens this.
                if (why == "recentapps" && swipe && SystemClock.elapsedRealtime() - startedAt < SAME_MESSAGE_MS) return
                if (intent.action == Intent.ACTION_SCREEN_OFF || why == "homekey" || why == "recentapps") {
                    if (why == "recentapps") {
                        closedByAndroidAt = SystemClock.elapsedRealtime()
                        if (called) swipedClosedAt = closedByAndroidAt
                    }
                    if (why == "homekey" && fadeOverHome("Android's homekey")) return
                    end(if (why == null) "the screen went off" else "Android's $why", goesHome = why == "homekey")
                }
            }
        }

        /**
         * The buttons go to the screen used last, and an app that moves can take them with it, also a while later. They are asked
         * for again, and a screen that can't get them closes: the player would press buttons that do nothing here.
         */
        private fun buttons(row: RecentsRow, here: Boolean) {
            if (leaving || !appeared) return
            watch?.cancel()
            if (here) {
                RecentsLog.add("has the buttons" + if (lostAt > 0) ", after ${since(lostAt)}" else "")
                lostAt = 0
                return
            }
            RecentsLog.add("doesn't have the buttons")
            row.letGoOfAll()
            row.touched = false
            lostAt = SystemClock.elapsedRealtime()
            watch = scope.launch {
                for (wait in ASK_AGAIN_MS) {
                    delay(wait)
                    request(RecentTasks.FOCUS_TOP, row.front)
                }
                delay(GIVE_UP_MS)
                if (row.touched) return@launch
                val staysBelow = if (focusHold?.overridden == true) false else (focusHold?.during?.mode == ThorSystemControls.FOCUS_LOCK_BOTTOM || buttonsStayBelow())
                RecentsLog.add("never got the buttons" + if (staysBelow) ", Focus Mode keeps them on the bottom screen" else "")
                if (staysBelow) say(str(R.string.controls_x, str(R.string.bottom_screen)))
                row.leave()
            }
        }

        private fun number(id: Int) = numbers[id]?.let { "app $it" } ?: if (id < 0) "none" else "another app"

        private var blurred = false

        /** Android lets the blur come and go by itself, in 0.2 s. Changing it in steps lays out the window again for each, on the thread that moves the row. */
        private fun blurBehind(on: Boolean) {
            if (on == blurred) return
            blurred = on
            host?.change {
                flags = if (on) flags or FLAG_BLUR_BEHIND else flags and FLAG_BLUR_BEHIND.inv()
                blurBehindRadius = if (on) BLUR_PX else 0
            }
        }

        // ---- pictures ----

        private suspend fun fetchPicture(id: Int): ImageBitmap? {
            val asked = SystemClock.elapsedRealtime()
            var found = "no answer in time"
            val image = pictures.ask(PICTURE_MS) {
                val answer = root.picture(id)
                val bitmap = answer?.bitmap
                val blank = bitmap != null && Blur.blank(bitmap)
                found = when {
                    answer == null -> "no answer"
                    bitmap == null -> if (answer.how == RecentTasks.PICTURE_FORBIDDEN) "forbidden by the app" else "none"
                    else -> "${if (answer.how == RecentTasks.PICTURE_NEW) "new" else "stored"} ${bitmap.width}x${bitmap.height}${if (blank) ", black" else ""}"
                }
                if (blank) bitmap?.recycle()
                bitmap?.takeIf { !blank }
            }?.asImageBitmap()
            RecentsLog.add("picture of ${number(id)}: $found, ${since(asked)}${if (image == null) ", so its icon" else ""}")
            return image
        }

        private suspend fun load(card: AppCard) {
            val image = fetchPicture(card.id)
            if (image != null) held += image
            card.picture = image?.let(Picture::Shot) ?: Picture.None
        }

        /** A picture is 8 MB, so only those that show or are about to are there. */
        private suspend fun loadNearby(row: RecentsRow) {
            while (true) {
                val next = snapshotFlow {
                    row.cards.withIndex().filter { (i, card) ->
                        card.picture is Picture.Loading && !(swipe && !pictured && card === row.front) &&
                            (abs(i - row.selected) <= (if (row.calm) NEAR else 0) || card === row.front)
                    }.minByOrNull { (i, _) -> abs(i - row.selected) }?.value
                }.first { it != null }!!
                load(next)
                row.cards.forEachIndexed { i, card ->
                    if (abs(i - row.selected) > FAR && card !== row.front) (card.picture as? Picture.Shot)?.let {
                        held -= it.image
                        card.picture = Picture.Loading
                    }
                }
            }
        }

        private suspend fun loadIcons(row: RecentsRow) {
            // Those that show first. The Home card uses our own vector Home icon.
            for (card in row.cards.withIndex().sortedBy { (i, _) -> abs(i - row.selected) }.map { it.value }) {
                if (card.home) continue
                card.icon = withContext(Dispatchers.IO) {
                    val pm = app.packageManager
                    (runCatching { pm.getApplicationIcon(card.app) }.getOrNull() ?: pm.defaultActivityIcon).toBitmap(ICON_PX, ICON_PX).asImageBitmap()
                }
            }
        }

        private suspend fun followFront(row: RecentsRow) = snapshotFlow { row.front to row.front?.picture }.collectLatest { (card, _) -> backdropFor(card) }

        private suspend fun backdropFor(card: AppCard?) {
            backdrop = when (val picture = card?.picture) {
                // On a swipe-up takeover over Home, stay opaque so Android's recents can never shine through behind ours.
                null -> if ((under == null || swipe) && androidsGone) Backdrop.Home else Backdrop.Plain
                Picture.Loading -> return
                Picture.None -> Backdrop.Plain
                is Picture.Shot -> withContext(Dispatchers.Default) { runCatching { Blur.of(picture.image.asAndroidBitmap()) }.getOrDefault(Backdrop.Plain) }
            }
        }

        // ---- requests, one after the other ----

        /** The last answer counts: an earlier one is about a row that has changed since. */
        private fun request(op: Int, card: AppCard? = null, display: Int = -1, first: suspend () -> Unit = {}, done: () -> Unit = {}, failed: () -> Unit = {}) {
            waiting++
            val change = op != RecentTasks.FOCUS_TOP
            if (change) changes++
            requests.trySend {
                first()
                val asked = SystemClock.elapsedRealtime()
                val answer = lane.ask(ACT_MS) { root.act(op, card?.id ?: -1, display) }
                waiting--
                if (change) changes--
                RecentsLog.add(
                    "${RecentsLog.name(op)}${card?.let { " ${number(it.id)}" }.orEmpty()}${if (display >= 0) " to screen $display" else ""}: " +
                        if (answer == null) "no answer in ${since(asked)}"
                        else "${RecentsLog.result(answer.result)} in ${since(asked)}, in front ${number(answer.top)}, buttons on screen ${answer.buttons}",
                )
                if (op == RecentTasks.CLOSE && card != null && answer != null && answer.result != RecentTasks.FAILED) onClosed(card.app)
                answer?.let { homeIfBare(it.emptied) }
                // The home screen is there already. Starting it again gives it the buttons, and with it the top screen.
                if (answer?.result == RecentTasks.NEEDS_HOME) home(HomeApps.androidsOwn(app, Thor.TOP_DISPLAY))
                when {
                    // Root is gone or hangs. The player is let out instead of pressing buttons that do nothing.
                    answer == null -> { failed(); row?.leave() }
                    answer.result == RecentTasks.FAILED -> { failed(); correct() }
                    waiting == 0 -> row?.frontIs(answer.top)
                }
                done()
                answer
            }
        }

        private suspend fun correct() {
            val row = row ?: return
            val tasks = lane.ask(ACT_MS) { openApps() } ?: run { if (row.shown) row.leave(); return }
            val own = (row.cards + row.going).associateBy { it.id }
            val now = cards(tasks).map { new -> own[new.id]?.also { it.screen = new.screen } ?: new }
            if (row.shown) {
                row.correct(
                    now,
                    tasks.firstOrNull { it.visible && it.display == Thor.TOP_DISPLAY }?.id ?: -1,
                    tasks.firstOrNull { it.visible && it.display == Thor.BOTTOM_DISPLAY }?.id ?: -1,
                )
            }
        }

        override fun open(card: AppCard) {
            val failed = { say(str(R.string.couldnt_open_x, card.name)) }
            // Nobody would see it there.
            if (card.screen == Thor.BOTTOM_DISPLAY && !bottomScreenOn()) return request(RecentTasks.MOVE, card, Thor.TOP_DISPLAY, failed = failed)
            if (card.screen == Thor.BOTTOM_DISPLAY) onBottomApp()
            val done = if (card.screen != Thor.BOTTOM_DISPLAY) CompletableDeferred<Unit>().also { openDone = it } else null
            request(RecentTasks.OPEN, card, done = { row?.opened(); done?.complete(Unit) }, failed = failed)
        }

        override fun canMove(to: Int): Boolean {
            val on = to != Thor.BOTTOM_DISPLAY || bottomScreenOn()
            if (!on) say(str(R.string.x_is_off, str(R.string.bottom_screen)))
            return on
        }

        override fun bothScreensOn(): Boolean = bottomScreenOn()
        override fun staysOnSwap(pkg: String): Boolean = pkg in swapStayApps()

        override fun move(card: AppCard, to: Int) {
            if (to == Thor.BOTTOM_DISPLAY) onBottomApp()
            request(RecentTasks.MOVE, card, to)
        }

        override fun minimize(card: AppCard) {
            val display = card.screen
            if (display == Thor.BOTTOM_DISPLAY) onBottomApp()
            RecentsLog.add("minimize ${number(card.id)} on screen $display")
            requests.trySend {
                goHome(display)
                null
            }
        }

        override fun swap() {
            waiting++
            changes++
            requests.trySend {
                val asked = SystemClock.elapsedRealtime()
                val result = lane.ask(ACT_MS) { swapScreens() }
                waiting--
                changes--
                RecentsLog.add("swap: ${if (result == null) "no answer" else "result $result"} in ${since(asked)}")
                when {
                    result == null -> row?.leave()
                    result == 1 -> {
                        val focus = lane.ask(ACT_MS) { root.act(RecentTasks.FOCUS_TOP, -1) }
                        if (focus?.result == RecentTasks.NEEDS_HOME) home(HomeApps.androidsOwn(app, Thor.TOP_DISPLAY))
                        if (waiting == 0 && focus != null) row?.frontIs(focus.top)
                    }
                    else -> {
                        if (result == 2) {
                            val focus = lane.ask(ACT_MS) { root.act(RecentTasks.FOCUS_TOP, -1) }
                            if (focus?.result == RecentTasks.NEEDS_HOME) home(HomeApps.androidsOwn(app, Thor.TOP_DISPLAY))
                        }
                        correct()
                    }
                }
                null
            }
        }

        override fun close(cards: List<AppCard>) = cards.forEach { card ->
            // Root's way ends the process with the window when nothing in it holds on, and the panel lives in this one.
            if (card.app == app.packageName) request(RecentTasks.FOCUS_TOP, first = { closeOwn(card) }) else request(RecentTasks.CLOSE, card)
        }

        private suspend fun closeOwn(card: AppCard) {
            val screen = card.screen
            val covered = lane.ask(OVERVIEW_CHECK_MS) { root.bare(screen) } == false
            app.getSystemService(ActivityManager::class.java).appTasks.firstOrNull { it.taskInfo?.taskId == card.id }?.finishAndRemoveTask()
            RecentsLog.add("Voimathor's window closed")
            if (covered) homeIfBare(screen)
        }

        override fun home() {
            requests.trySend { goHome(); null }
        }

        override fun leaving() {
            leaving = true
            watch?.cancel()
            // Keep FLAG_NOT_TOUCHABLE off while zooming out: Android 13 clamps alpha of untouchable overlays to 0.80,
            // flashing the app underneath during the 200 ms card-to-app handoff.
            host?.change { flags = flags or FLAG_NOT_FOCUSABLE }
            scope.launch { delay(LEAVE_MS); end("no frame came while it closed") }
        }

        override fun gone() {
            MAIN.launch {
                // Keep the zoomed full-screen card over the transition until the new app has been brought to front (capped).
                openDone?.let { withTimeoutOrNull(OPEN_HANDOFF_MS) { it.await() } }
                end("the player left")
            }
        }

        /** The way out that always works: with the animation, or at once when that can't run or runs already. */
        fun out() {
            val row = row ?: return
            if (row.shown) row.leave() else end("the player left at once")
        }

        private var fading = false

        /** Home is behind the row already, so the row only fades away. False when something else is there or has to be done first. */
        fun fadeOverHome(why: String): Boolean {
            if (fading) return true
            val row = row ?: return false
            if (!row.shown || row.front != null || !androidsGone || backdrop != Backdrop.Home || changes > 0) return false
            fading = true
            RecentsLog.add("closes: $why")
            row.leave()
            return true
        }

        fun goHome(why: String) {
            if (!fadeOverHome(why)) end(why, goesHome = true)
            this@RecentApps.goHome()
        }

        /** What was asked before is still carried out. That can bring the game back in front, so with [goesHome] home opens again after it. */
        fun end(why: String?, goesHome: Boolean = false) {
            if (session !== this) return
            if (why != null && called) RecentsLog.add("closed: $why" + if (waiting > 0) ", $waiting requests to go" else "")
            val behind = under
            val wasShown = host != null && appeared
            session = null
            _isOpen.value = false
            if (host != null) runCatching { app.unregisterReceiver(closes) }
            sizeWatch.stop()
            host?.hide()
            host = null
            scope.cancel()
            pictures.end()
            requests.close()
            val last = carryOut
            val again = goesHome && waiting > 0
            val before = pendingRelease
            pendingRelease = MAIN.launch {
                last?.join()
                lane.end()
                taking?.join()
                val hold = focusHold
                if (hold != null) {
                    val outcome = withContext(Dispatchers.IO) { focusLock.release(hold) }
                    RecentsLog.add("focus lock after: ${outcome.after.label} (${outcome.reason})")
                }
                if (again) goHome()
                if (wasShown && !androidsGone && !menuHeld) behind?.let(::backTo)
                before?.join()
            }
            held.forEach { it.asAndroidBitmap().recycle() }
            held.clear()
        }
    }

    private companion object {
        const val TAG = "VoimaRecents"
        const val TITLE = "Voimathor recent apps"
        val TOP_SIZE = ScreenBlankingHost.TOP_WIDTH_PX to ScreenBlankingHost.TOP_HEIGHT_PX
        /** System apps that set HIDE_NON_SYSTEM_OVERLAY_WINDOWS and would hide our recents overlay if brought to front behind it. */
        val HIDE_OVERLAY_APPS = setOf(
            "com.android.settings",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
        )
        const val LIST_MS = 1_000L
        /** Root has to start a process first. */
        const val START_MS = 4_000L
        const val PICTURE_MS = 800L
        const val ACT_MS = 2_000L
        /** Moving an app takes a moment to settle, and Android gives the buttons back by itself then. */
        val ASK_AGAIN_MS = longArrayOf(400, 1_000)
        const val GIVE_UP_MS = 1_600L
        const val FIRST_FRAME_MS = 2_000L
        const val PREWARM_TIMEOUT_MS = 6_000L
        const val BUTTON_PREWARM_TIMEOUT_MS = 2_000L
        const val OPEN_HANDOFF_MS = 180L
        /** An app that opens may take 0.9 s to draw itself, and its picture stays until then. */
        const val LEAVE_MS = 2_200L
        /** The longest a finger stays without a pause. */
        const val SWIPE_MOST_MS = 10_000L
        const val PICTURE_LATE_MS = 250L
        const val HELD_TRIES = 30
        const val HELD_STEP_MS = 100L
        const val IGNORE_HOME_KEY_MS = 800L
        /** Android had its recents up 22 ms after a close on a Thor. The last card still covers the screen for longer than this. */
        const val SETTLED_MS = 250L
        const val OVERVIEW_CHECK_TRIES = 12
        const val OVERVIEW_CHECK_MS = 200L
        const val OVERVIEW_CHECK_STEP_MS = 35L
        /** From the moment it may show until it does. */
        const val COVERED_FRAMES = 3
        /** Minimum upward travel (on 1080 Stage) before showing the app-swipe preview so horizontal swipes stay untouched. */
        const val PREVIEW_UP_PX = 20f
        /** Android's swipe ends in 10 to 30 ms, and it is asked for long before. */
        const val SWIPE_END_MS = 400L
        /** Shorter wait over the home screen so 0-app swipes never stall when Android's recents never started. */
        const val HOME_SWIPE_END_MS = 120L
        const val NEAR = 2
        const val FAR = 4
        const val ICON_PX = 190
        const val HOME_ID = -2
        const val SAME_MESSAGE_MS = 1_000L
        /** Prevents a swipe-up that just closed recent apps from immediately re-opening it. */
        const val SWIPE_CLOSE_GUARD_MS = 400L
        const val BLUR_PX = 60
        val MAIN = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val OFF_MAIN = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        suspend fun frame() = suspendCancellableCoroutine { go ->
            Choreographer.getInstance().postFrameCallback { go.resume(Unit) }
        }

        fun since(at: Long) = "${SystemClock.elapsedRealtime() - at} ms"

        fun key(row: RecentsRow, event: KeyEvent): Boolean {
            val button = padButton(event) ?: return false
            // The row has its own pace for a button that is held.
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) row.press(button)
            if (event.action == KeyEvent.ACTION_UP) row.release(button)
            return true
        }
    }
}

internal fun padButton(event: KeyEvent): PadButton? = when (event.keyCode) {
    KeyEvent.KEYCODE_DPAD_LEFT -> PadButton.LEFT
    KeyEvent.KEYCODE_DPAD_RIGHT -> PadButton.RIGHT
    KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> PadButton.A
    KeyEvent.KEYCODE_BUTTON_X -> PadButton.X
    KeyEvent.KEYCODE_BUTTON_Y -> PadButton.Y
    KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> PadButton.B
    KeyEvent.KEYCODE_BUTTON_L1 -> PadButton.L1
    KeyEvent.KEYCODE_BUTTON_R1 -> PadButton.R1
    // Volume and the like stay Android's.
    else -> null
}
