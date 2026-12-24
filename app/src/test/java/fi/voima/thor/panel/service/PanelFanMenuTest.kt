package fi.voima.thor.panel.service

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.ui.power.PanelFanMenu
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
class PanelFanMenuTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val runtime = PanelRuntime.get(ApplicationProvider.getApplicationContext<Context>())
    private fun menu() = runtime.fanMenu.map { FanMode.of(it) }.toSet()

    @Before @After fun forget() = runtime.prefs.remove(PanelPrefs.KEY_FAN_MENU)

    @Test fun startsWithTheFiveProfiles() = assertEquals(FanMode.PROFILES.toSet(), menu())

    @Test fun chipsAddAndRemoveButOneThatCoolsStays() {
        rule.setContent { VoimaTheme { PanelFanMenu() } }
        rule.onNodeWithText("Off").performClick()
        assertEquals(FanMode.PROFILES.toSet() + FanMode.OFF, menu())
        listOf("Auto", "Performance", "Balanced", "Your own speed").forEach { rule.onNodeWithText(it).performClick() }
        assertEquals(setOf(FanMode.QUIET, FanMode.OFF), menu())
        rule.onNodeWithText("Quiet").performClick()
        assertEquals(setOf(FanMode.QUIET, FanMode.OFF), menu())
    }
}
