package fi.voima.thor.power.overlay

import android.view.Gravity
import androidx.compose.runtime.Composable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeNoticeWindow(val display: Int, private val canAttach: Boolean) : WindowHost {
    var adds = 0
    var spec: WindowSpec? = null
    var shown = false
    var removed = false

    override fun add(spec: WindowSpec) { adds++; this.spec = spec }
    override fun update(spec: WindowSpec) { this.spec = spec }
    override fun show() { shown = true }
    override fun hide() { shown = false }
    override fun remove() { removed = true }
    override val attached: Boolean get() = canAttach
}

@OptIn(ExperimentalCoroutinesApi::class)
class NoticePresenterTest {
    private val created = mutableListOf<FakeNoticeWindow>()
    private val fallbacks = mutableListOf<String>()
    private var display = 0
    private var canAttach = true
    private var canShow = true

    private fun TestScope.presenter() = NoticePresenter(
        scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        windows = { d, _: @Composable () -> Unit -> FakeNoticeWindow(d, canAttach).also { created += it } },
        insetPx = { d -> if (d == 0) 55 else 36 },
        target = { display },
        canShow = { canShow },
        fallback = { fallbacks += it },
    )

    @Test fun aNoticeShowsInTheGameBannerWindowForTwoAndAHalfSeconds() = runTest {
        val p = presenter()
        p.show("Hades · Auto 60 fps")
        val w = created.single()
        assertTrue(w.shown)
        assertEquals(WindowSpec.banner(55), w.spec)
        assertEquals(Gravity.TOP or Gravity.CENTER_HORIZONTAL, w.spec!!.gravity)
        assertFalse(w.spec!!.focusable || w.spec!!.touchable)
        assertEquals("Hades · Auto 60 fps", p.text.value)

        advanceTimeBy(2_499); runCurrent()
        assertTrue(w.shown)
        advanceTimeBy(1); runCurrent()
        assertFalse(w.shown)
    }

    @Test fun aNewNoticeReplacesTheOneShowingAndGetsItsOwnTime() = runTest {
        val p = presenter()
        p.show("Hades · Max")
        advanceTimeBy(2_000); runCurrent()
        p.show("Saved last 30 s")
        assertEquals("Saved last 30 s", p.text.value)
        advanceTimeBy(2_000); runCurrent()
        assertTrue("the new notice gets its own 2.5 s", created.single().shown)
        advanceTimeBy(500); runCurrent()
        assertFalse(created.single().shown)
        assertEquals("one window, added once", 1, created.single().adds)
    }

    @Test fun aLongNoticeStaysLongerUpToFourSeconds() = runTest {
        assertEquals(2_500L, NoticePresenter.showMs("Saved last 30 s"))
        assertEquals(3_000L, NoticePresenter.showMs("x".repeat(75)))
        assertEquals(4_000L, NoticePresenter.showMs("x".repeat(300)))

        val p = presenter()
        p.show("x".repeat(75))
        advanceTimeBy(2_999); runCurrent()
        assertTrue(created.single().shown)
        advanceTimeBy(1); runCurrent()
        assertFalse(created.single().shown)
    }

    @Test fun blankTextShowsNothing() = runTest {
        presenter().show("   ")
        assertTrue(created.isEmpty())
    }

    @Test fun theBottomScreenGetsItsOwnBannerAndTheTopOneHides() = runTest {
        val p = presenter()
        p.show("On top")
        val top = created.single()
        display = 4
        p.show("Below")
        val bottom = created.single { it.display == 4 }
        assertFalse(top.shown)
        assertTrue(bottom.shown)
        assertEquals(WindowSpec.banner(36), bottom.spec)
        display = 0
        p.show("On top again")
        assertTrue(top.shown)
        assertFalse(bottom.shown)
        assertEquals(2, created.size)
    }

    @Test fun withoutAWindowTheNoticeGoesToTheSystemToast() = runTest {
        canAttach = false
        val p = presenter()
        p.show("Couldn’t update wallpaper")
        assertEquals(listOf("Couldn’t update wallpaper"), fallbacks)
        assertTrue(created.single().removed)

        // Once overlay permission is granted later, the next notice attaches a fresh banner window instead of sticking to Toast.
        canAttach = true
        p.show("Saved last 30 s")
        assertEquals(listOf("Couldn’t update wallpaper"), fallbacks)
        assertEquals(2, created.size)
        assertTrue(created.last().shown)
    }

    /** Android only hides the window then: it stays attached. */
    @Test fun aNoticeGoesToTheSystemToastOnceDisplayOverOtherAppsIsTakenAway() = runTest {
        val p = presenter()
        p.show("Saved last 30 s")
        canShow = false
        p.show("Saved last 60 s")
        assertEquals(listOf("Saved last 60 s"), fallbacks)
        assertTrue(created.single().removed)

        canShow = true
        p.show("Saved last 30 s")
        assertEquals(1, fallbacks.size)
        assertEquals(2, created.size)
        assertTrue(created.last().shown)
    }

    @Test fun aForgottenWindowIsRemovedAndBuiltAgain() = runTest {
        val p = presenter()
        display = 4
        p.show("Below")
        p.forget(4)
        assertTrue(created.single().removed)
        p.show("Below again")
        assertEquals(2, created.size)
    }

    @Test fun noticesGoToTheTopScreenAndTheBottomOnlyWhileTheTopIsDark() {
        assertEquals(0, NoticePresenter.noticeDisplay(topShowing = true, bottomShowing = true))
        assertEquals(0, NoticePresenter.noticeDisplay(topShowing = true, bottomShowing = false))
        assertEquals(4, NoticePresenter.noticeDisplay(topShowing = false, bottomShowing = true))
        assertEquals(0, NoticePresenter.noticeDisplay(topShowing = false, bottomShowing = false))
    }
}
