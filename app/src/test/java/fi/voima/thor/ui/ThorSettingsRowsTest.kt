package fi.voima.thor.ui

import android.content.Context
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Thor
import fi.voima.thor.core.ThorModel
import fi.voima.thor.dual.ControllerShortcuts
import fi.voima.thor.panel.controls.TriggerMode
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.ui.screens.ShortcutsScreen
import fi.voima.thor.ui.theme.VoimaTheme
import fi.voima.thor.waitUntil
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

/** The Thor's own settings on the Shortcuts page, with the panel closed: AYN's screen and the panel can change them too. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h1600dp-land-xxhdpi")
class ThorSettingsRowsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val runtime = PanelRuntime.get(ctx)

    private fun put(key: String, value: Int) = Settings.System.putInt(ctx.contentResolver, key, value)
    private fun get(key: String) = Settings.System.getInt(ctx.contentResolver, key, -1)
    private fun listeners(key: String) = shadowOf(ctx.contentResolver).getContentObservers(Settings.System.getUriFor(key)).size

    @Before fun asAThorComes() {
        ControllerShortcuts.installForTest(ctx)
        put(HOME, 1)
        put(TRIGGERS, 2)
        put(VIBRATION, 1)
    }

    @After fun notALite() { Thor.builtFor = ThorModel.THOR }

    private fun open() {
        rule.setContent { VoimaTheme { Column { ShortcutsScreen() } } }
        settle()
    }

    /** Lets the main thread hear a change, the panel's queue read it and the page draw it. */
    private fun settle() = repeat(2) {
        shadowOf(Looper.getMainLooper()).idle()
        val read = CountDownLatch(1)
        runtime.prefs.writeAsync { read.countDown() }
        assertTrue(read.await(20, TimeUnit.SECONDS))
        shadowOf(Looper.getMainLooper()).idle()
        rule.waitForIdle()
    }

    private fun press(text: String) {
        rule.onNodeWithText(text).performClick()
        settle()
    }

    private fun until(what: String, done: () -> Boolean) =
        waitUntil(what, between = { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)) }, done = done)

    @Test fun eachRowWritesTheThorsOwnSetting() {
        open()
        press("Analog")
        assertEquals(0, get(TRIGGERS))
        press("Digital")
        assertEquals(1, get(TRIGGERS))
        press("Both")
        assertEquals(2, get(TRIGGERS))
        press(VIBRATION_ROW)
        assertEquals(0, get(VIBRATION))
        press(VIBRATION_ROW)
        assertEquals(1, get(VIBRATION))
        press(HOME_ROW)
        assertEquals(0, get(HOME))
        press(HOME_ROW)
        assertEquals(1, get(HOME))
    }

    /** A row that still showed the old value would write the one that is already there. */
    @Test fun anOpenPageFollowsAChangeFromOutside() {
        open()
        put(TRIGGERS, 1)
        put(VIBRATION, 0)
        put(HOME, 0)
        settle()
        assertEquals(TriggerMode.DIGITAL, runtime.controls.state.value.triggerMode)
        press(VIBRATION_ROW)
        assertEquals(1, get(VIBRATION))
        press(HOME_ROW)
        assertEquals(1, get(HOME))
    }

    @Test fun aPageThatOpensReadsWhatChangedBefore() {
        settle()
        put(VIBRATION, 0)
        open()
        press(VIBRATION_ROW)
        assertEquals(1, get(VIBRATION))
    }

    @Test fun theTileAndTheRowAreOne() {
        open()
        press(VIBRATION_ROW)
        assertFalse(runtime.controls.state.value.vibrationEnabled)
        runtime.pressTile(PanelTile.VIBRATION)
        settle()
        press(VIBRATION_ROW)
        assertEquals(0, get(VIBRATION))
    }

    /** AYN's setting is off then, only because the shortcuts ask for the second press themselves. */
    @Test fun homeTwiceGoesOffAlsoWhileAShortcutKeepsIt() {
        put(HOME, 0)
        runtime.setKeepsHomeLock(true)
        open()
        press(HOME_ROW)
        assertFalse(runtime.keepsHomeLock.value)
        assertEquals(0, get(HOME))
        press(HOME_ROW)
        assertEquals(1, get(HOME))
    }

    @Test fun nothingListensOnceThePageIsLeft() {
        val before = listeners(VIBRATION)
        open()
        assertEquals(before + 1, listeners(VIBRATION))
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        until("the page to let go") { listeners(VIBRATION) == before }
        put(VIBRATION, 0)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        settle()
        press(VIBRATION_ROW)
        assertEquals("read again on the way back", 1, get(VIBRATION))
    }

    @Test fun aLiteThatDoesntKnowASettingHasNoRowForIt() {
        ShadowBuild.setModel("AYN Thor Lite")
        ShadowBuild.setSystemOnChipModel("SM8250")
        Thor.builtFor = ThorModel.LITE
        // As text, as a device keeps every setting: Robolectric's getString doesn't find what putInt wrote.
        Settings.System.putString(ctx.contentResolver, HOME, "1")
        Settings.System.putString(ctx.contentResolver, TRIGGERS, null)
        open()
        rule.onNodeWithText("Triggers").assertDoesNotExist()
        rule.onNodeWithText(HOME_ROW).assertExists()
        rule.onNodeWithText(VIBRATION_ROW).assertExists()
    }

    private companion object {
        const val HOME = "prevent_press_home_accidentally"
        const val TRIGGERS = "trigger_input_mode"
        const val VIBRATION = "vibrate_on"
        const val HOME_ROW = "Press Home twice to go home"
        const val VIBRATION_ROW = "System vibration"
    }
}
