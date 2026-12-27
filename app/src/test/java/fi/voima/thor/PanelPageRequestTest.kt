package fi.voima.thor

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.model.PanelLayout
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.ui.QuickTogglePageRequest
import fi.voima.thor.panel.ui.QuickToggleTileUi
import fi.voima.thor.panel.ui.ThorPanelCallbacks
import fi.voima.thor.panel.ui.ThorPanelScreen
import fi.voima.thor.panel.ui.ThorPanelUiState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelPageRequestTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val runtime get() = PanelRuntime.get(ctx)

    @After fun reset() {
        runtime.onOverlayVisibilityChanged(false)
        runtime.setLayout(PanelLayout())
        runtime.resetTileOrder()
    }

    /** The editor's page request turns an open Settings carousel, clamped to the pages there are. */
    @Test fun pageRequestTurnsTheCarousel() {
        var shown = -1
        var handled = -1L
        val tiles = PanelTile.entries.take(20).map { QuickToggleTileUi(it) }
        val state = mutableStateOf(ThorPanelUiState(activeTab = 1, quickTiles = tiles))
        val callbacks = ThorPanelCallbacks(onQuickTogglePageChanged = { shown = it }, onPageRequestHandled = { handled = it })
        rule.setContent { ThorPanelScreen(state.value, callbacks) }
        fun request(page: Int, seq: Long) {
            state.value = state.value.copy(pageRequest = QuickTogglePageRequest(page, seq))
            // The turn animates; run the frame clock through it.
            rule.waitForIdle()
            rule.mainClock.advanceTimeBy(2000)
            assertEquals(seq, handled)
        }
        assertEquals(0, shown)
        request(2, 7)
        assertEquals(2, shown)
        request(1, 8)
        assertEquals(1, shown)
        request(9, 9)
        assertEquals(2, shown)
    }

    /** Only an open panel on Settings takes page requests; hiding it drops any left over. */
    @Test fun hiddenPanelIgnoresPageRequests() {
        // The runtime publishes its state from the main looper, which Robolectric runs only when asked.
        fun settled(check: () -> Boolean) = rule.waitUntil(3000) { ShadowLooper.idleMainLooper(); check() }
        runtime.onOverlayVisibilityChanged(false)
        runtime.requestQuickTogglePage(1)
        settled { true }
        assertNull(runtime.uiState.value.pageRequest)
        runtime.onOverlayVisibilityChanged(true)
        runtime.selectTab(1)
        runtime.requestQuickTogglePage(1)
        settled { runtime.uiState.value.pageRequest?.page == 1 }
        runtime.onOverlayVisibilityChanged(false)
        settled { runtime.uiState.value.pageRequest == null }
    }
}
