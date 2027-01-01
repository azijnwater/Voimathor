package fi.voima.thor.panel.overlay

import android.content.Context
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.root.PanelPrivilegedBridge
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w1920dp-h1080dp-land-mdpi")
class ScreenBlankingHostTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val host = ScreenBlankingHost(ctx, PanelPrivilegedBridge(ctx), ipcExecutor = {})

    /** Voimathor's own window is on the bottom screen, and Android 13 hands that size to the whole process. */
    @Test fun theTopCoverKeepsItsOwnScreensBounds() {
        PoisonedConfiguration.bottomScreen(ctx).use {
            host.applyDisplayMode(ThorSystemControls.DISPLAY_MODE_BOTTOM_ONLY)
            assertEquals(Rect(0, 0, 1920, 1080), boundsOf(windowTitled(ScreenBlankingHost.TITLE_TOP_BLANK)!!))
            host.releaseAll()
        }
    }
}
