package fi.voima.thor.panel.service

import android.app.Application
import android.content.res.Configuration
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.theme.PanelThemeId
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Android can turn its dark theme on or off by schedule, with the panel open and nothing else changing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelSystemThemeTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val runtime = PanelRuntime.get(app)

    @After fun reset() {
        night(false)
        runtime.themeId = PanelThemeId.DEFAULT
    }

    @Suppress("DEPRECATION")
    private fun night(on: Boolean) {
        val config = Configuration(app.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            if (on) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        app.resources.updateConfiguration(config, app.resources.displayMetrics)
        app.onConfigurationChanged(config)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun followSystemChangesWithTheSystem() {
        night(false)
        runtime.themeId = PanelThemeId.FOLLOW_SYSTEM
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(runtime.uiState.value.palette.isDark)
        night(true)
        assertTrue(runtime.uiState.value.palette.isDark)
        night(false)
        assertFalse(runtime.uiState.value.palette.isDark)
    }
}
