package fi.voima.thor.dual

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.media.AudioManager
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.ButtonPress
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.core.ShortcutScreen
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.model.DisplayMode
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.replay.ControllerShortcut
import fi.voima.thor.ui.assistant.PanelSettings
import fi.voima.thor.ui.screens.Picking
import fi.voima.thor.ui.screens.PickerCard
import fi.voima.thor.ui.screens.ShortcutBook
import fi.voima.thor.ui.screens.pickLabel
import fi.voima.thor.ui.theme.VoimaTheme
import fi.voima.thor.waitUntil
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Shortcuts for one screen: what they change, what they say, how they are kept and how they are picked. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-369dpi")
class ShortcutScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val runtime = PanelRuntime.get(app)
    private val controls = runtime.controls
    private val audio = app.getSystemService(AudioManager::class.java)
    private val said = CopyOnWriteArrayList<String>()
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @Before fun setUp() {
        controls.linkVolumes(false)
        screens(DisplayMode.DUAL)
        scope.launch(start = CoroutineStart.UNDISPATCHED) { runtime.toasts.collect { said += it } }
    }

    @After fun tearDown() {
        scope.cancel()
        controls.linkVolumes(false)
        screens(DisplayMode.DUAL)
        runtime.onRequestDismissOverlay = null
        runtime.hwPressAction = ShortcutPick(ShortcutAction.PANEL)
    }

    private fun screens(mode: Int) {
        Settings.System.putInt(app.contentResolver, ThorSystemControls.KEY_DUAL_SCREEN_DISPLAY_MODE, mode)
        controls.refreshDisplayAndBrightness()
    }

    private fun run(action: ShortcutAction, screen: ShortcutScreen?, app: String? = null) = ShortcutActions.run(this.app, ShortcutPick(action, app, screen))

    private fun until(what: String, ready: () -> Boolean) = waitUntil(what, between = { shadowOf(Looper.getMainLooper()).idle() }, done = ready)

    private fun top() = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
    private fun bottom() = Settings.System.getInt(app.contentResolver, ThorSystemControls.KEY_SECONDARY_SCREEN_VOLUME_LEVEL, -1)

    private fun both(percent: Int, step: Int) {
        controls.setDualVolume(percent)
        until("both at $step") { top() == step && bottom() == step }
    }

    @Test fun aVolumeStepLeavesTheOtherScreenAlone() {
        both(60, 9)
        run(ShortcutAction.VOLUME_UP, ShortcutScreen.BOTTOM)
        until("the bottom one") { bottom() == 10 }
        assertEquals(9, top())
        assertEquals(listOf("Bottom screen: 67%"), said.toList())

        both(60, 9)
        run(ShortcutAction.VOLUME_DOWN, ShortcutScreen.TOP)
        until("the top one") { top() == 8 }
        assertEquals(9, bottom())
        assertEquals("Android's bar shows the top one", 1, said.size)
    }

    /** One switch keeps them the same, and a shortcut for one of them doesn't take them apart. */
    @Test fun linkedScreensStayTogether() {
        both(60, 9)
        controls.linkVolumes(true)
        run(ShortcutAction.VOLUME_DOWN, ShortcutScreen.BOTTOM)
        until("both") { top() == 8 && bottom() == 8 }
    }

    @Test fun louderEndsTheMuteOfItsOwnScreen() {
        both(60, 9)
        run(ShortcutAction.MUTE, null)
        until("silent") { "Sound off" in said && bottom() == 0 }
        run(ShortcutAction.VOLUME_UP, ShortcutScreen.BOTTOM)
        until("a step above what it was") { bottom() == 10 }
        assertTrue("the top one stays silent", audio.isStreamMute(AudioManager.STREAM_MUSIC) || top() == 0)
        run(ShortcutAction.VOLUME_UP, ShortcutScreen.TOP)
        until("the top one too") { top() == 10 }
        assertEquals(10, bottom())
    }

    @Test fun aBrightnessStepSaysTheLevelOfItsScreen() {
        val before = controls.state.value
        run(ShortcutAction.BRIGHTER, ShortcutScreen.BOTTOM)
        until("message") { said.isNotEmpty() }
        assertEquals("Bottom screen: ${before.bottomBrightness + 10}%", said.first())
        assertEquals(before.topBrightness, controls.state.value.topBrightness)
        said.clear()
        run(ShortcutAction.DIMMER, ShortcutScreen.TOP)
        until("message") { said.any { it.startsWith("Top screen: ") } }
    }

    @Test fun aScreenThatIsOffIsLeftAlone() {
        both(60, 9)
        screens(DisplayMode.TOP_ONLY)
        run(ShortcutAction.VOLUME_UP, ShortcutScreen.BOTTOM)
        run(ShortcutAction.DIMMER, ShortcutScreen.BOTTOM)
        run(ShortcutAction.OPEN_APP, ShortcutScreen.BOTTOM, NOTES)
        until("three messages") { said.size == 3 }
        assertEquals(List(3) { "Bottom screen: off" }, said.toList())
        assertEquals(9 to 9, top() to bottom())
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun anAppOpensOnThePickedScreen() {
        installNotes()
        var closed = 0
        runtime.onRequestDismissOverlay = { closed++ }
        fun display() = shadowOf(app).nextStartedActivityForResult.options!!.getInt("android.activity.launchDisplayId", -1)
        while (shadowOf(app).nextStartedActivityForResult != null) Unit
        run(ShortcutAction.OPEN_APP, null, NOTES)
        assertEquals(Thor.TOP_DISPLAY to 0, display() to closed)
        run(ShortcutAction.OPEN_APP, ShortcutScreen.BOTTOM, NOTES)
        assertEquals("the panel would cover it", Thor.BOTTOM_DISPLAY to 1, display() to closed)
        screens(DisplayMode.BOTTOM_ONLY)
        run(ShortcutAction.OPEN_APP, null, NOTES)
        assertEquals("as before the choice", Thor.BOTTOM_DISPLAY, display())
    }

    @Test fun theControlsGoToThePickedScreenAndStayThere() {
        fun lock() = Settings.System.getInt(app.contentResolver, ThorSystemControls.KEY_SCREEN_FOCUS_LOCK, -1)
        controls.setFocusLock(DisplayMode.FOCUS_AUTO)
        for (screen in listOf(ShortcutScreen.BOTTOM, ShortcutScreen.BOTTOM, ShortcutScreen.TOP, ShortcutScreen.TOP)) {
            said.clear()
            run(ShortcutAction.SWITCH_CONTROLS, screen)
            until("a message") { said.isNotEmpty() }
            assertEquals("Controls: ${screen.label}", said.single())
            assertEquals(if (screen == ShortcutScreen.TOP) DisplayMode.FOCUS_TOP else DisplayMode.FOCUS_BOTTOM, lock())
        }
        val before = lock()
        screens(DisplayMode.TOP_ONLY)
        said.clear()
        run(ShortcutAction.SWITCH_CONTROLS, ShortcutScreen.BOTTOM)
        until("a message") { said.isNotEmpty() }
        assertEquals("Bottom screen: off", said.single())
        assertEquals(before, lock())
        screens(DisplayMode.DUAL)
        controls.setFocusLock(DisplayMode.FOCUS_AUTO)
    }

    private fun installNotes() {
        val application = ApplicationInfo().apply { packageName = NOTES; nonLocalizedLabel = "Notes"; enabled = true }
        val pm = shadowOf(app.packageManager)
        pm.installPackage(PackageInfo().apply { packageName = NOTES; applicationInfo = application })
        val name = ComponentName(NOTES, "$NOTES.Main")
        pm.addOrUpdateActivity(ActivityInfo().apply { packageName = NOTES; this.name = name.className; applicationInfo = application; exported = true })
        pm.addIntentFilterForActivity(name, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER); addCategory(Intent.CATEGORY_DEFAULT) })
    }

    @Test fun theAynButtonKeepsItInAWayOlderBuildsRead() {
        val pick = ShortcutPick(ShortcutAction.OPEN_APP, NOTES, ShortcutScreen.BOTTOM)
        runtime.hwPressAction = pick
        assertEquals(pick, runtime.hwPressAction)
        assertEquals("OPEN_APP $NOTES", runtime.prefs.getString(PanelPrefs.KEY_HW_PRESS_ACTION))
        // What an older build picks leaves the screen behind.
        runtime.prefs.putString(PanelPrefs.KEY_HW_PRESS_ACTION, "VOLUME_UP")
        assertEquals(ShortcutPick(ShortcutAction.VOLUME_UP), runtime.hwPressAction)
    }

    @Test fun theRowSaysWhichScreen() {
        installNotes()
        assertEquals("Volume up", pickLabel(app, ShortcutPick(ShortcutAction.VOLUME_UP)))
        assertEquals("Volume up, bottom", pickLabel(app, ShortcutPick(ShortcutAction.VOLUME_UP, screen = ShortcutScreen.BOTTOM)))
        assertEquals("Brightness down, top", pickLabel(app, ShortcutPick(ShortcutAction.DIMMER, screen = ShortcutScreen.TOP)))
        assertEquals("Controls to the other screen", pickLabel(app, ShortcutPick(ShortcutAction.SWITCH_CONTROLS)))
        assertEquals("Controls to the top screen", pickLabel(app, ShortcutPick(ShortcutAction.SWITCH_CONTROLS, screen = ShortcutScreen.TOP)))
        assertEquals("Controls to the bottom screen", pickLabel(app, ShortcutPick(ShortcutAction.SWITCH_CONTROLS, screen = ShortcutScreen.BOTTOM)))
        assertEquals("Open Notes, bottom", pickLabel(app, ShortcutPick(ShortcutAction.OPEN_APP, NOTES, ShortcutScreen.BOTTOM)))
    }

    @Test fun theScreenIsPickedUnderTheAction() {
        installNotes()
        var list by mutableStateOf(emptyList<ControllerShortcut>())
        var closed = 0
        val snapshot = PanelSettings(app).readSnapshot()
        rule.setContent {
            VoimaTheme {
                val book = ShortcutBook(snapshot, list, false, writePanel = { _, _ -> }, writeShortcuts = { list = it })
                PickerCard(book, Picking(setOf(317), ButtonPress.CLICK, fixed = true), onChange = {}, onClose = { closed++ })
            }
        }
        rule.waitForIdle()
        rule.onAllNodesWithText("Bottom screen").assertCountEquals(0)
        press("Volume up")
        assertEquals(ShortcutPick(ShortcutAction.VOLUME_UP), list.single().action)
        assertEquals("open for the screen", 0, closed)
        rule.onNodeWithText("As on the panel").assertIsDisplayed()
        press("Bottom screen")
        assertEquals(ShortcutPick(ShortcutAction.VOLUME_UP, screen = ShortcutScreen.BOTTOM), list.single().action)
        assertEquals("a pick closes it", 1, closed)

        press("Open an app")
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Notes").fetchSemanticsNodes().isNotEmpty() }
        press("Notes")
        assertEquals(ShortcutPick(ShortcutAction.OPEN_APP, NOTES), list.single().action)
        assertEquals(1, closed)
        rule.onAllNodesWithText("As on the panel").assertCountEquals(0)
        rule.onNodeWithText("Top screen").assertIsDisplayed()
        press("Bottom screen")
        assertEquals(ShortcutPick(ShortcutAction.OPEN_APP, NOTES, ShortcutScreen.BOTTOM), list.single().action)
        press("Take a screenshot")
        assertEquals("other actions close it as before", 3, closed)
    }

    @Test fun theControlsAreForTheOtherScreenUntilOneIsPicked() {
        var list by mutableStateOf(emptyList<ControllerShortcut>())
        var closed = 0
        val snapshot = PanelSettings(app).readSnapshot()
        rule.setContent {
            VoimaTheme {
                val book = ShortcutBook(snapshot, list, false, writePanel = { _, _ -> }, writeShortcuts = { list = it })
                PickerCard(book, Picking(setOf(102, 544), ButtonPress.CLICK, fixed = false), onChange = {}, onClose = { closed++ })
            }
        }
        press("Controls to the other screen")
        assertEquals(ShortcutPick(ShortcutAction.SWITCH_CONTROLS), list.single().action)
        assertEquals("open for the screen", 0, closed)
        rule.onNodeWithText("Other screen").assertIsDisplayed()
        press("Top screen")
        assertEquals(ShortcutPick(ShortcutAction.SWITCH_CONTROLS, screen = ShortcutScreen.TOP), list.single().action)
        assertEquals(1, closed)
        rule.onNodeWithText("Controls to the top screen").assertExists()
        rule.onAllNodesWithText("Controls to the other screen").assertCountEquals(0)
    }

    /** It may have been switched off in Power since it was picked. */
    @Test fun theQuickMenuPickedAgainIsTurnedOn() {
        val power = VoimaPower.of(app)
        power.setQuickMenu(false)
        val list = listOf(ControllerShortcut(1, ShortcutPick(ShortcutAction.QUICK_MENU), setOf(317), ButtonPress.CLICK))
        val snapshot = PanelSettings(app).readSnapshot()
        var closed = 0
        rule.setContent {
            VoimaTheme {
                val book = ShortcutBook(snapshot, list, false, writePanel = { _, _ -> }, writeShortcuts = {})
                PickerCard(book, Picking(setOf(317), ButtonPress.CLICK, fixed = true), onChange = {}, onClose = { closed++ })
            }
        }
        press("In-game quick menu")
        assertTrue(power.store.value.quickMenu)
        assertEquals(1, closed)
        power.setQuickMenu(false)
    }

    /** Both are there, as after a backup or an old in-game shortcut. */
    @Test fun lookingAtTheOtherWayToPressKeepsBoth() {
        val buttons = setOf(314, 315)
        var list by mutableStateOf(
            listOf(
                ControllerShortcut(1, ShortcutPick(ShortcutAction.SAVE_CLIP), buttons, ButtonPress.HOLD),
                ControllerShortcut(2, ShortcutPick(ShortcutAction.SCREENSHOT), buttons, ButtonPress.CLICK),
            ),
        )
        val both = list
        var picking by mutableStateOf(Picking(buttons, ButtonPress.HOLD, fixed = false))
        val snapshot = PanelSettings(app).readSnapshot()
        rule.setContent {
            VoimaTheme {
                PickerCard(ShortcutBook(snapshot, list, false, writePanel = { _, _ -> }, writeShortcuts = { list = it }), picking, onChange = { picking = it }, onClose = {})
            }
        }
        rule.waitForIdle()
        press(ButtonPress.CLICK.label)
        assertEquals(ButtonPress.CLICK, picking.press)
        assertEquals(both, list)
    }

    private fun press(text: String) {
        rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
    }

    private companion object {
        const val NOTES = "n.notes"
    }
}
