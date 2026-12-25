package fi.voima.thor.panel.service

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.dual.ReplayPanel
import fi.voima.thor.panel.host.PowerPanelContract
import fi.voima.thor.panel.host.ReplayPanelContract
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.root.screenshotSavedText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The panel lives through a language change, so tiles named after a mode or a state have to be named again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelLanguageTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val tiles = listOf(PanelTile.PERFORMANCE_MODE, PanelTile.FAN_CONTROL, PanelTile.INSTANT_REPLAY)

    @After fun reset() = language("+en-rUS")

    private fun language(qualifiers: String) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        app.onConfigurationChanged(app.resources.configuration)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** The names these tiles should have now, for a Thor on its own modes with replay off. */
    private fun expected(runtime: PanelRuntime) = listOf(
        PowerPanelContract.STOCK_PERFORMANCE_OPTIONS.first { it.id == runtime.uiState.value.performanceMode }.label,
        PowerPanelContract.STOCK_FAN_OPTIONS.first { it.id == runtime.uiState.value.fanMode }.label,
        str(R.string.instant_replay),
    )

    private fun shown(runtime: PanelRuntime) =
        tiles.map { tile -> runtime.uiState.value.quickTiles.firstOrNull { it.tile == tile }?.label }

    /** Part of the panel's state is built on background threads. */
    private fun assertNamed(runtime: PanelRuntime) {
        val end = System.nanoTime() + 5_000_000_000
        while (shown(runtime) != expected(runtime) && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertEquals(expected(runtime), shown(runtime))
    }

    @Test fun aSavedScreenshotIsToldInTheLanguage() {
        language("+zh-rCN")
        assertEquals("截图已保存", screenshotSavedText(null))
        assertEquals("你的截图文件夹不可用，截图已保存到 Pictures", screenshotSavedText("Pictures"))
    }

    @Test fun modeAndReplayTilesFollowTheLanguage() {
        PowerPanelContract.delegate = null
        ReplayPanelContract.delegate = null
        ReplayPanel.install(app)
        val runtime = PanelRuntime.get(app)
        tiles.forEach { runtime.setTileEnabled(it.key, true) }
        assertNamed(runtime)
        val english = expected(runtime)

        language("+zh-rCN")
        expected(runtime).zip(english).forEach { (chinese, before) -> assertNotEquals(before, chinese) }
        assertNamed(runtime)
    }
}
