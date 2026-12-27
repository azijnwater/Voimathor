package fi.voima.thor.panel.service

import android.app.Application
import android.content.res.Configuration
import android.os.Looper
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.theme.CustomThemeColors
import fi.voima.thor.panel.theme.PanelThemeId
import fi.voima.thor.waitUntil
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
        runtime.customThemeColors = CustomThemeColors.DEFAULT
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

    @Test fun theThorsOwnPanelIsAsLightAsTheCustomCards() {
        fun stock() = Settings.System.getInt(app.contentResolver, "tcc_theme_mode", 0)
        val light = CustomThemeColors.DEFAULT.copy(card = 0xFFFFFFFF.toInt(), text = 0xFF000000.toInt())
        runtime.customThemeColors = light
        runtime.themeId = PanelThemeId.CUSTOM
        waitUntil("light, picked with light cards") { stock() == PanelThemeId.STOCK_LIGHT }
        runtime.customThemeColors = CustomThemeColors.DEFAULT
        waitUntil("dark, with the cards made dark") { stock() == PanelThemeId.STOCK_DARK }
        runtime.customThemeColors = light
        waitUntil("light again") { stock() == PanelThemeId.STOCK_LIGHT }
    }
}
