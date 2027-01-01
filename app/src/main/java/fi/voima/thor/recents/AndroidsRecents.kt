package fi.voima.thor.recents

import android.os.Binder
import android.os.Parcel
import android.os.SystemClock
import fi.voima.thor.panel.root.Finger
import fi.voima.thor.panel.root.GestureMonitor
import fi.voima.thor.panel.root.Overview
import fi.voima.thor.panel.root.RecentTasks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Tells whether a swipe up ends in Android's recents, from looking at it every now and then. The same swipe can also go home, to the
 * next app or back, and Android shows its recents behind the app during all of them.
 */
internal class SwipeEnd(private val gestures: Boolean) {
    enum class Verdict { RECENTS, SOMETHING_ELSE }

    private var startedAt = -1L
    private var under: Int? = null
    private var from: Finger.Down? = null
    private var last: Finger.Down? = null
    private var restedSince = 0L
    private var paused = false
    private var sideways = false
    private var upSince = -1L

    /** Null while it can't tell yet. */
    fun next(at: Long, now: Overview): Verdict? {
        if (startedAt < 0) startedAt = at
        if (at - startedAt > GIVE_UP_MS) return Verdict.SOMETHING_ELSE
        if (!now.showing) return if (under != null || at - startedAt > APPEARS_MS) Verdict.SOMETHING_ELSE else null
        // Home or another app came to the front.
        if (under == null) under = now.under else if (under != now.under) return Verdict.SOMETHING_ELSE
        when (val finger = now.finger) {
            is Finger.Down -> {
                val before = last
                if (before == null || hypot((finger.x - before.x).toFloat(), (finger.y - before.y).toFloat()) > STILL) restedSince = at
                if (from == null) from = finger
                last = finger
                upSince = -1
                val start = from!!
                val dx = abs(finger.x - start.x)
                val dy = abs(finger.y - start.y)
                // In the touchscreen's upright coordinates, a sideways swipe on the landscape top screen moves along y.
                if (dy > SIDEWAYS_TRAVEL && dy > dx * 2) sideways = true
                // swipeStarted() fires after Android already recognized the upward drag, so a finger resting here is pausing for recents.
                paused = at - restedSince >= PAUSE_MS
                // Open immediately once the hold is recognised while the finger is still down so Android's recents never settles into view.
                return if (paused && !sideways) Verdict.RECENTS else null
            }
            // Under a finger that still moves this would break the swipe.
            Finger.Unknown -> if (gestures) return Verdict.SOMETHING_ELSE
            Finger.Up -> Unit
        }
        if (upSince < 0) upSince = at
        val settled = when {
            !gestures -> BUTTON_MS
            paused -> PAUSED_MS
            sideways -> SIDEWAYS_MS
            else -> UNSURE_MS
        }
        return if (at - upSince >= settled) Verdict.RECENTS else null
    }

    companion object {
        /** From the start of a swipe until Android shows its recents behind the app. */
        const val APPEARS_MS = 1_000L
        const val GIVE_UP_MS = 15_000L
        /** Android takes a finger that rests briefly after swiping up as a pause for recents. */
        const val PAUSE_MS = 150L
        const val PAUSED_MS = 0L
        const val BUTTON_MS = 30L
        /** Longer than a cancelled or go-home swipe animation when the pause wasn't observed. */
        const val UNSURE_MS = 750L
        /** Longer than the animation to the next app on a sideways swipe, during which that app isn't in front yet. */
        const val SIDEWAYS_MS = 1_100L
        private const val STILL = 18f
        private const val SIDEWAYS_TRAVEL = 80
    }
}

/**
 * Replaces the menu that Android's recent apps shows on the top screen, and nothing else of the gesture.
 *
 * In gesture navigation Android itself follows the swipe. The root helper watches along ([GestureMonitor]) and says when Android sees the
 * pause that brings up its recent apps. Ours is ready by then, shows, and ends Android's swipe behind it.
 *
 * With buttons at the bottom, or without the helper, it waits until Android's recent apps is open ([swipeStarted]) and takes over from it.
 */
internal class AndroidsRecents(
    private val scope: CoroutineScope,
    private val root: RecentsRoot,
    private val wanted: () -> Boolean,
    private val gestures: () -> Boolean,
    private val recents: RecentApps,
    private val openAndroids: () -> Unit = {},
    private val onWantedChanged: (Boolean) -> Unit = {},
    private val onGoingHome: () -> Unit = {},
) {
    private var watch: Job? = null
    private var syncJob: Job? = null
    /** The helper that watches. A new one has to be asked again. */
    private var watching: Any? = null
    private val monitorActive: Boolean get() = watching != null
    /** It may watch: it was asked to, and its answer can still be on the way. */
    private var asked = false
    private var leftAloneUntil = 0L

    private val gestureCallback = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == GestureMonitor.TX_GESTURE) {
                data.enforceInterface(GestureMonitor.DESCRIPTOR)
                val what = data.readInt()
                val more = data.readString().orEmpty()
                val up = data.readFloat()
                if (what == GestureMonitor.PAUSED) recents.swipePausing()
                scope.launch { onGesture(what, more, up) }
                return true
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    /** Android's was asked for because ours couldn't open. */
    fun leaveAlone() { leftAloneUntil = SystemClock.elapsedRealtime() + ALONE_MS }

    /** Starts or stops watching swipes, as the settings and the helper are now. */
    fun sync() {
        syncJob?.cancel()
        syncJob = scope.launch {
            val wantRecents = wanted() && gestures()
            if (root.helperReady) onWantedChanged(wantRecents)
            val shouldMonitor = wantRecents && root.helperReady
            if (!shouldMonitor) {
                disableMonitor()
                return@launch
            }
            val helper = root.helper
            if (helper != null && watching === helper) return@launch
            watching = null
            val lane = Lane("recents-mon-sync")
            try {
                // A helper that just started can be too busy to answer, and without it every swipe is late.
                for (wait in ASK_AGAIN_MS) {
                    delay(wait)
                    asked = true
                    if (lane.ask(ANSWER_MS) { root.setGestureMonitor(true, gestureCallback) } == true) {
                        watching = helper
                        RecentsLog.add("watching swipes up")
                        break
                    }
                    RecentsLog.add("the helper doesn't watch swipes up yet")
                }
            } finally {
                lane.end()
            }
        }
    }

    /** Stops watching at once. */
    fun stop() {
        syncJob?.cancel()
        syncJob = null
        watch?.cancel()
        watch = null
        if (asked) {
            asked = false
            watching = null
            val lane = Lane("recents-mon-stop")
            scope.launch {
                try {
                    lane.ask(ANSWER_MS) { root.setGestureMonitor(false, null) }
                } finally {
                    lane.end()
                }
            }
        }
    }

    private suspend fun disableMonitor() {
        if (!asked) return
        watching = null
        val lane = Lane("recents-mon-off")
        try {
            lane.ask(ANSWER_MS) { root.setGestureMonitor(false, null) }
            // Only now: another look at the settings can cancel this before it was sent.
            asked = false
            RecentsLog.add("no longer watching swipes up")
        } finally {
            lane.end()
        }
    }

    internal fun onGesture(what: Int, more: String, up: Float = 0f) {
        if (!wanted()) return sync()
        if (what == GestureMonitor.MOVED) return recents.swipeMoved(up)
        watch?.cancel()
        when (what) {
            GestureMonitor.TAKEN -> recents.swipeTaken(
                overHome = more == GestureMonitor.OVER_HOME || more == GestureMonitor.SELF_HOME,
                selfTaken = more == GestureMonitor.SELF_HOME,
                instead = openAndroids,
            )
            GestureMonitor.PAUSED -> recents.swipePaused()
            GestureMonitor.ENDS_RECENTS -> RecentsLog.add("swipe up: recent apps, $more")
            GestureMonitor.ENDS_HOME, GestureMonitor.ENDS_BACK -> {
                val home = what == GestureMonitor.ENDS_HOME
                if (home) onGoingHome()
                RecentsLog.add("swipe up: ${if (home) "home" else "back to the app"}, $more")
                recents.swipeEnded(home)
                watch = scope.launch { takeAnyway(home) }
            }
            // Android's recents shows behind the apps until the next one is there, up to a second, so wait longer before taking over a diagonal hold.
            GestureMonitor.ENDS_SIDEWAYS -> {
                RecentsLog.add("swipe up: sideways, $more")
                recents.swipeEnded(home = false, sideways = true)
                watch = scope.launch { takeAnyway(home = false, waits = SIDEWAYS_SETTLED_MS) }
            }
            GestureMonitor.LEFT_ALONE -> {
                RecentsLog.add("swipe up: left to app (home swipe over bars-hidden screen)")
                recents.swipedOver()
            }
            GestureMonitor.IGNORED -> RecentsLog.add("swipe up: ignored ($more)")
        }
    }

    /**
     * Android may see a pause in a swipe where the monitor saw none. Held, it goes back to the app then, so an app that is still there
     * after a swipe [home] means a pause. Not held, its recent apps is open now. Ours comes late in both.
     */
    private suspend fun takeAnyway(home: Boolean, waits: LongArray = SETTLED_MS) {
        val lane = Lane("recents-watch")
        try {
            if (recents.menuHeld) {
                val from = recents.swipedFrom
                if (!home || from == null || from == RecentTasks.HOME) return
                delay(waits[0])
                repeat(HELD_LOOKS) {
                    val now = lane.ask(ANSWER_MS) { root.overview() } ?: return
                    if (now.showing) return@repeat delay(waits[1])
                    if (now.under == from) {
                        RecentsLog.add("Android saw a pause and went back to the app")
                        recents.openAfterAll()
                    }
                    return
                }
                return
            }
            for (wait in waits) {
                delay(wait)
                if (lane.ask(ANSWER_MS) { root.androidsShows() } != true) return
            }
            RecentsLog.add("Android saw a pause, its recents is open")
            recents.swipeTaken(overHome = false, instead = {})
            recents.swipePaused()
        } finally {
            lane.end()
        }
    }

    /** Android closes the windows over its apps as a swipe up starts or its Recents button is pressed. Main thread. */
    fun swipeStarted() {
        if (monitorActive || !wanted() || !root.ready || SystemClock.elapsedRealtime() < leftAloneUntil || watch?.isActive == true) return
        // The same press that opens it closes it.
        val closes = recents.closedByAndroidJustNow
        watch = scope.launch {
            val lane = Lane("recents-watch")
            try {
                val end = SwipeEnd(gestures())
                while (true) {
                    val now = lane.ask(ANSWER_MS) { root.overview() } ?: return@launch
                    when (end.next(SystemClock.elapsedRealtime(), now)) {
                        null -> delay(LOOK_MS)
                        SwipeEnd.Verdict.SOMETHING_ELSE -> return@launch
                        SwipeEnd.Verdict.RECENTS -> {
                            RecentsLog.add("Android's recents opened over ${if (now.under == RecentTasks.HOME) "home" else "an app"}")
                            if (closes) recents.backTo(now.under) else recents.takeOver(now.under)
                            return@launch
                        }
                    }
                }
            } finally {
                lane.end()
            }
        }
    }

    private companion object {
        const val LOOK_MS = 20L
        /** Going back to the app takes Android at most ~300 ms after the finger left. */
        val SETTLED_MS = longArrayOf(320, 100)
        /** A sideways app switch takes up to ~1 s; if Android's recents is still open past that, it was a diagonal hold. */
        val SIDEWAYS_SETTLED_MS = longArrayOf(1_100, 150)
        const val ANSWER_MS = 500L
        const val ALONE_MS = 5_000L
        const val HELD_LOOKS = 30
        val ASK_AGAIN_MS = longArrayOf(0, 500, 2_000, 5_000)
    }
}
