package fi.voima.thor.recents

import fi.voima.thor.panel.root.Finger
import fi.voima.thor.panel.root.Overview
import fi.voima.thor.panel.root.RecentTasks.Companion.HOME
import fi.voima.thor.recents.SwipeEnd.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeEndTest {
    private val up = Finger.Up

    /** Looks every 50 ms at [seen] until it can tell; gives what it says and when. */
    private fun watch(gestures: Boolean = true, seen: (Long) -> Overview): Pair<Verdict, Long> {
        val end = SwipeEnd(gestures)
        for (at in 0L..20_000L step 50) end.next(1_000 + at, seen(at))?.let { return it to at }
        error("it never tells")
    }

    /** Up over 300 ms from the edge, and then still. */
    private fun swipe(at: Long) = Finger.Down(1080 - minOf(at, 300L).toInt(), 900)

    @Test fun aSwipeThatPausesOpensRecentsWhileFingerIsDown() {
        for (under in listOf(5, HOME)) {
            val (verdict, at) = watch { Overview(it >= 100, under, if (it < 900) swipe(it) else up) }
            assertEquals(Verdict.RECENTS, verdict)
            // Swipe stops moving at 300 ms, paused after 150 ms -> opens around 450 ms while finger is still down.
            assertTrue("$at", at in 400..550)
        }
    }

    /** Android sends swipeStarted() after the upward drag already happened, so the finger may already be still. */
    @Test fun aSwipeAlreadyPausedWhenWatchStartsOpensWhileFingerIsDown() {
        val (verdict, at) = watch { Overview(it >= 50, 5, if (it < 350) Finger.Down(760, 960) else up) }
        assertEquals(Verdict.RECENTS, verdict)
        assertTrue("$at", at in 150..250)
    }

    @Test fun aMovingFingerNeverOpensWhileStillDragging() {
        val end = SwipeEnd(true)
        // Finger keeps moving every poll, so it has not paused.
        for (at in 0L..500L step 50) assertNull(end.next(at, Overview(true, 5, Finger.Down(1080 - (at / 2).toInt(), 900))))
    }

    @Test fun aSwipeHomeIsLeftAlone() {
        // The home screen comes to the front as soon as the finger is off.
        assertEquals(Verdict.SOMETHING_ELSE, watch { Overview(it >= 100, if (it < 350) 5 else HOME, if (it < 200) swipe(it) else up) }.first)
        // From home to home nothing comes to the front, and Android's recents is gone after the animation.
        assertEquals(Verdict.SOMETHING_ELSE, watch { Overview(it in 100..800, HOME, if (it < 200) swipe(it) else up) }.first)
    }

    /** Android first lets its cards glide, and only then is the other app in front. */
    @Test fun theSwitchToAnotherAppIsLeftAlone() {
        val (verdict, _) = watch { Overview(it >= 100, if (it < 1_200) 5 else 6, if (it < 250) Finger.Down(1070, 900 - it.toInt() * 2) else up) }
        assertEquals(Verdict.SOMETHING_ELSE, verdict)
    }

    @Test fun aSwipeThatIsCalledOffIsLeftAlone() {
        assertEquals(Verdict.SOMETHING_ELSE, watch { Overview(it in 100..900, 5, if (it < 500) Finger.Down(1080 - it.toInt() % 30, 900) else up) }.first)
    }

    @Test fun theRecentsButtonNeedsNoFinger() {
        val (verdict, at) = watch(gestures = false) { Overview(it >= 200, 5, Finger.Unknown) }
        assertEquals(Verdict.RECENTS, verdict)
        assertTrue("$at", at <= 550)
    }

    @Test fun withoutSeeingTheFingerASwipeIsAndroids() {
        assertEquals(Verdict.SOMETHING_ELSE, watch { Overview(it >= 100, 5, Finger.Unknown) }.first)
    }

    /** With Android's own launcher as the home app, its recents is part of that, and never seen here. */
    @Test fun itStopsLookingWhenRecentsNeverShows() {
        val (verdict, at) = watch { Overview(false, 5, up) }
        assertEquals(Verdict.SOMETHING_ELSE, verdict)
        assertTrue("$at", at <= SwipeEnd.APPEARS_MS + 50)
    }
}
