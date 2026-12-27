package fi.voima.thor.panel.service

import android.content.ComponentCallbacks2
import android.content.Context
import android.view.View
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.overlay.PanelOverlayHost
import fi.voima.thor.panel.root.PanelPrivilegedBridge
import fi.voima.thor.panel.ui.ThorPanelCallbacks
import fi.voima.thor.panel.ui.ThorPanelUiState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.shadows.ShadowLooper
import java.time.Duration
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelOverlayHostHideTest {

    private val visibility = mutableListOf<Boolean>()
    private lateinit var host: PanelOverlayHost

    @Before
    fun setUp() {
        var id = 0
        while (id < Thor.BOTTOM_DISPLAY) id = ShadowDisplayManager.addDisplay("w1240dp-h1080dp")
        assertEquals(Thor.BOTTOM_DISPLAY, id)

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        host = PanelOverlayHost(
            context = ctx,
            bridge = PanelPrivilegedBridge(ctx),
            uiState = MutableStateFlow(ThorPanelUiState()),
            callbacks = ThorPanelCallbacks(),
            onVisibilityChanged = { visibility += it },
        )
        host.show(blurPercent = 0, backgroundTransparencyPercent = 0, dualModeTouchLocked = false, immediate = true)
        assertTrue(host.isShowing)
    }

    // A ComposeView left attached registers as a Compose root for the whole test JVM and keeps later
    // Compose UI tests from ever going idle.
    @After
    fun tearDown() {
        host.hide(immediate = true)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertFalse(host.isShowing)
    }

    @Test
    fun secondAnimatedHideDuringExitStillDetaches() {
        host.hide()
        host.hide()
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)

        assertFalse(host.isShowing)
        assertEquals(listOf(true, false), visibility)
    }

    @Test
    fun immediateHideDuringExitDetachesOnce() {
        host.hide()
        host.hide(immediate = true)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)

        assertFalse(host.isShowing)
        assertEquals(listOf(true, false), visibility)
    }

    @Test
    fun showAfterDetachShowsAgain() {
        host.hide()
        host.hide()
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        host.show(blurPercent = 0, backgroundTransparencyPercent = 0, dualModeTouchLocked = false, immediate = true)

        assertTrue(host.isShowing)
        assertEquals(listOf(true, false, true), visibility)
    }

    @Test
    fun showDuringExitComesBackFromWhereItIs() {
        val field = PanelOverlayHost::class.java.getDeclaredField("rootView").apply { isAccessible = true }
        val view = field.get(host) as View
        host.hide()
        assertFalse(host.staysOpen)
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        repeat(8) { ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS) }
        val at = view.translationY
        assertTrue("$at", at > 0f)
        host.show(blurPercent = 0, backgroundTransparencyPercent = 0, dualModeTouchLocked = false)

        assertTrue(host.staysOpen)
        assertEquals(at, view.translationY, 0.01f)
        repeat(20) { ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS) }
        assertSame(view, field.get(host))
        assertEquals(0f, view.translationY, 0f)
        assertEquals(1f, view.alpha, 0f)
        assertEquals(listOf(true), visibility)
    }

    @Test
    fun animatedHideEvaluatesShouldRestoreTouchLockLazilyAtDetach() {
        var lockState = true
        var evaluatedAtDetach = false
        host.hide(immediate = false, shouldRestoreTouchLock = {
            evaluatedAtDetach = true
            lockState
        })
        assertFalse(evaluatedAtDetach)
        lockState = false
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)

        assertTrue(evaluatedAtDetach)
        assertFalse(host.isShowing)
    }

    /** The panel closes only for what needs the screen (UI_SPEC, "Readings and buttons"). */
    @Test
    fun lowMemoryLeavesTheOpenPanelOpen() {
        for (level in listOf(
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
        )) {
            host.onTrimMemory(level)
            ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
            assertTrue("closed at level $level", host.isShowing)
        }
        assertEquals(listOf(true), visibility)
    }
}
