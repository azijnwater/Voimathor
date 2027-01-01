package fi.voima.thor.dual

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.ButtonPress
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.core.helper.HelperClient
import fi.voima.thor.core.helper.HelperOwner
import fi.voima.thor.core.helper.HelperPush
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.core.helper.PipeLink
import fi.voima.thor.core.helper.Wire
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.replay.ControllerShortcut
import fi.voima.thor.replay.ReplaySettings
import fi.voima.thor.waitUntil
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

/** From the press of a button, through the gate and the shortcuts, to recent apps. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RecentAppsButtonsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val runtime = PanelRuntime.get(app)
    private val recents = runtime.recentApps
    private val gate = runtime.buttonGate
    private val settings = ReplaySettings.get(app)
    @Volatile private var helper: PipeLink? = null
    private val client = HelperClient({ PipeLink().also { helper = it; answer(it) } })
    private lateinit var shortcuts: ControllerShortcuts

    private fun answer(link: PipeLink) {
        thread(isDaemon = true, name = "test-helper") {
            runCatching { link.helperIn.bufferedReader().forEachLine { link.say(Wire.ok()) } }
        }
    }

    @Before fun setUp() {
        ShadowSettings.setCanDrawOverlays(true)
        client.start(HelperOwner.INPUT)
        waitUntil("the helper") { client.status(HelperOwner.INPUT).value is HelperStatus.Up }
        shortcuts = ControllerShortcuts(app, supported = true, client)
    }

    @After fun tearDown() {
        recents.dismiss()
        recents.cancelPrewarm()
        settings.update { it.copy(shortcuts = emptyList()) }
        client.stop(HelperOwner.INPUT)
    }

    private fun until(what: String, ready: () -> Boolean) = waitUntil(what, between = { shadowOf(Looper.getMainLooper()).idle() }, done = ready)

    private fun tap(code: Int) {
        gate.down(code)
        gate.up(code)
    }

    /** R3 opens it at once, because it also has two presses. Select has two presses of its own. */
    @Test fun onlyTheButtonThatOpenedItTakesItBack() {
        val shot = ShortcutPick(ShortcutAction.SCREENSHOT)
        settings.update {
            it.copy(
                shortcuts = listOf(
                    ControllerShortcut(1, ShortcutPick(ShortcutAction.RECENT_APPS), setOf(R3), ButtonPress.CLICK),
                    ControllerShortcut(2, shot, setOf(R3), ButtonPress.TWICE),
                    ControllerShortcut(3, shot, setOf(SELECT), ButtonPress.TWICE),
                ),
            )
        }
        until("the gate knows them") { gate.rules.shortcuts.size == 3 }
        helper!!.say(HelperPush.Held(1).encode())
        until("R3 opens it") { recents.isOpen.value }
        repeat(2) { tap(SELECT) }
        assertTrue("open after two presses of Select", recents.isOpen.value)
        repeat(2) { tap(R3) }
        assertFalse("open after two presses of R3", recents.isOpen.value)
    }

    /** The shortcut of L1 stays quiet in Test gyro, so a press of it has nothing to make ready. */
    @Test fun testGyroMakesNothingReady() {
        settings.update { it.copy(shortcuts = listOf(ControllerShortcut(1, ShortcutPick(ShortcutAction.RECENT_APPS), setOf(L1), ButtonPress.CLICK))) }
        shortcuts.play(true)
        tap(L1)
        assertFalse("in Test gyro", isReady())
        shortcuts.play(false)
        tap(L1)
        assertTrue("after it", isReady())
    }

    private fun isReady() = recents.javaClass.getDeclaredField("session").apply { isAccessible = true }.get(recents) != null

    private companion object {
        const val L1 = 310
        const val SELECT = 314
        const val R3 = 318
    }
}
