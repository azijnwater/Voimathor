package fi.voima.thor.dual

import android.app.Application
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.ShortcutAction
import fi.voima.thor.core.ShortcutPick
import fi.voima.thor.core.Thor
import fi.voima.thor.panel.controls.PanelPrefs
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.model.DisplayMode
import fi.voima.thor.panel.model.GateRules
import fi.voima.thor.panel.model.MinimizeTarget
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.ui.assistant.BottomScreenPage
import fi.voima.thor.ui.theme.Voima
import fi.voima.thor.ui.theme.VoimaTheme
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Home button and the Home shortcuts for each screen, and the page that picks the app they open. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-369dpi")
class HomeAppsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val runtime = PanelRuntime.get(app)
    private val pm = shadowOf(app.packageManager)
    private var closed = 0

    @Before fun setUp() {
        forget()
        install(LAUNCHER, "Launcher", Intent.CATEGORY_HOME, Intent.CATEGORY_SECONDARY_HOME, system = true)
        install(FRONTEND, "Frontend", Intent.CATEGORY_LAUNCHER)
        install(NOTES, "Notes", Intent.CATEGORY_LAUNCHER)
        install(BARE, "Bare launcher", Intent.CATEGORY_HOME)
        runtime.onRequestDismissOverlay = { closed++ }
        while (shadowOf(app).nextStartedActivityForResult != null) Unit
    }

    @After fun forget() {
        runtime.prefs.remove(TOP)
        runtime.prefs.remove(BOTTOM)
        runtime.prefs.remove(PanelPrefs.KEY_MINIMIZE_TARGET)
        runtime.onRequestDismissOverlay = null
        screens(DisplayMode.DUAL)
    }

    private fun install(pkg: String, label: String, vararg categories: String, system: Boolean = false, startable: Boolean = true) {
        val application = ApplicationInfo().apply {
            packageName = pkg
            nonLocalizedLabel = label
            enabled = true
            if (system) flags = ApplicationInfo.FLAG_SYSTEM
        }
        pm.installPackage(PackageInfo().apply { packageName = pkg; applicationInfo = application })
        categories.forEach { category ->
            val name = ComponentName(pkg, "$pkg.${category.substringAfterLast('.')}")
            pm.addOrUpdateActivity(
                ActivityInfo().apply { packageName = pkg; this.name = name.className; applicationInfo = application; exported = true },
            )
            pm.addIntentFilterForActivity(name, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(category); if (startable) addCategory(Intent.CATEGORY_DEFAULT) })
        }
    }

    /** [mode]: one of [DisplayMode]. */
    private fun screens(mode: Int) {
        Settings.System.putInt(app.contentResolver, ThorSystemControls.KEY_DUAL_SCREEN_DISPLAY_MODE, mode)
        runtime.controls.refreshDisplayAndBrightness()
    }

    private fun run(action: String) =
        rule.runOnUiThread { ShortcutActions.run(app, ShortcutPick(checkNotNull(ShortcutAction.of(action)) { "no such shortcut" })) }

    /** What was opened since the last look: the screen, the app or null for whatever Android picks, and the kind of start. */
    private fun opened(): List<Triple<Int, String?, String>> = generateSequence { shadowOf(app).nextStartedActivityForResult }.map {
        val intent = it.intent
        Triple(
            it.options!!.getInt("android.activity.launchDisplayId", -1),
            intent.component?.packageName ?: intent.`package`,
            intent.categories.single().substringAfterLast('.'),
        )
    }.toList().asReversed() // The shadow gives the newest first.

    private val androidTop = Triple(Thor.TOP_DISPLAY, null, "HOME")
    private val androidBottom = Triple(Thor.BOTTOM_DISPLAY, LAUNCHER, "SECONDARY_HOME")

    @Test fun withNothingPickedEachOpensAndroidsOwnHome() {
        run("HOME_TOP")
        assertEquals(listOf(androidTop), opened())
        assertEquals("the panel stays for the top screen", 0, closed)
        run("HOME_BOTTOM")
        assertEquals(listOf(androidBottom), opened())
        assertEquals("the panel would cover it", 1, closed)
        run("HOME_BOTH")
        assertEquals("the top screen last, so the buttons go there", listOf(androidBottom, androidTop), opened())
    }

    @Test fun theMinimizeTileDoesWhatThePlayerPicked() {
        ShortcutActions.install(app)
        val tap = { rule.runOnUiThread { runtime.callbacks.onQuickTileClick(PanelTile.MINIMIZE) } }
        tap()
        assertEquals("the top app until the player picks", listOf(androidTop), opened())
        assertEquals("the panel stays", 0, closed)
        runtime.callbacks.onSelectMinimizeTarget(MinimizeTarget.BOTTOM)
        assertEquals("picking doesn't minimize yet", emptyList<Any>(), opened())
        tap()
        assertEquals(listOf(androidBottom), opened())
        assertEquals("the panel would cover it", 1, closed)
        runtime.callbacks.onSelectMinimizeTarget(MinimizeTarget.BOTH)
        tap()
        assertEquals(listOf(androidBottom, androidTop), opened())
        assertEquals(2, closed)
    }

    @Test fun aPickedAppOpensOnItsOwnScreen() {
        runtime.prefs.putString(TOP, FRONTEND)
        runtime.prefs.putString(BOTTOM, NOTES)
        run("HOME_BOTH")
        assertEquals(
            listOf(Triple(Thor.BOTTOM_DISPLAY, NOTES, "LAUNCHER"), Triple(Thor.TOP_DISPLAY, FRONTEND, "LAUNCHER")),
            opened(),
        )
    }

    @Test fun aLauncherOpensItsOwnBottomScreenHome() {
        runtime.prefs.putString(BOTTOM, LAUNCHER)
        run("HOME_BOTTOM")
        assertEquals(listOf(androidBottom), opened())
    }

    @Test fun aLauncherWithoutAnIconOpensToo() {
        runtime.prefs.putString(TOP, BARE)
        run("HOME_TOP")
        assertEquals(listOf(Triple(Thor.TOP_DISPLAY, BARE, "HOME")), opened())
    }

    @Test fun androidsOwnTakesOverFromARemovedApp() {
        runtime.prefs.putString(TOP, "gone.app")
        runtime.prefs.putString(BOTTOM, "gone.too")
        run("HOME_BOTH")
        assertEquals(listOf(androidBottom, androidTop), opened())
    }

    /** Android starts an app by category only when it also has the default one. */
    @Test fun aLauncherThatAndroidWouldNotStartIsPassedOver() {
        install("s.stiff", "Stiff launcher", Intent.CATEGORY_HOME, startable = false)
        runtime.prefs.putString(TOP, "s.stiff")
        run("HOME_TOP")
        assertEquals(listOf(androidTop), opened())
    }

    @Test fun aScreenThatIsOffIsLeftAlone() {
        screens(DisplayMode.TOP_ONLY)
        run("HOME_BOTH")
        assertEquals(listOf(androidTop), opened())
        val said = runBlocking {
            val toast = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000L) { runtime.toasts.first() } }
            run("HOME_BOTTOM")
            toast.await()
        }
        assertEquals("Bottom screen: off", said)
        assertEquals(emptyList<Any>(), opened())
        screens(DisplayMode.BOTTOM_ONLY)
        run("HOME_BOTH")
        assertEquals(listOf(androidBottom), opened())
    }

    private var asked = 0
    private var homeKeys = 0

    private fun pressHome(
        focused: Result<Int> = Result.success(Thor.TOP_DISPLAY),
        key: Result<Unit> = Result.success(Unit),
        context: Context = app,
    ) {
        asked = 0
        homeKeys = 0
        HomeButton(context, { asked++; focused }, { homeKeys++; key }).press()
    }

    private fun assertThorsOwnHome(why: String) {
        assertEquals(why, 1, homeKeys)
        assertEquals(why, emptyList<Any>(), opened())
    }

    private fun assertHomeStarted(why: String) {
        val started = shadowOf(app).nextStartedActivity
        assertEquals(why, setOf(Intent.CATEGORY_HOME), started?.categories)
        assertNull(why, started.component ?: started.`package`)
        assertNull(why, shadowOf(app).nextStartedActivity)
    }

    @Test fun theHomeButtonOpensTheAppOfTheScreenInUse() {
        runtime.prefs.putString(TOP, FRONTEND)
        runtime.prefs.putString(BOTTOM, NOTES)
        pressHome()
        assertEquals(listOf(Triple(Thor.TOP_DISPLAY, FRONTEND, "LAUNCHER")), opened())
        pressHome(Result.success(Thor.BOTTOM_DISPLAY))
        assertEquals(listOf(Triple(Thor.BOTTOM_DISPLAY, NOTES, "LAUNCHER")), opened())
        assertEquals("and nothing else", 0, homeKeys)
    }

    @Test fun theHomeButtonOfAScreenWithoutAPickIsTheThors() {
        pressHome()
        assertThorsOwnHome("nothing picked")
        assertEquals("nobody asks for the screen", 0, asked)
        runtime.prefs.putString(TOP, FRONTEND)
        pressHome(Result.success(Thor.BOTTOM_DISPLAY))
        assertThorsOwnHome("only the top screen has one")
        pressHome(Result.success(7))
        assertThorsOwnHome("a TV")
    }

    @Test fun theHomeButtonGoesToTheThorsHomeWhenTheAppCannotOpen() {
        runtime.prefs.putString(TOP, "gone.app")
        pressHome()
        assertThorsOwnHome("the app is gone")
        runtime.prefs.putString(TOP, FRONTEND)
        val refuses = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent, options: Bundle?): Unit = throw ActivityNotFoundException()
        }
        pressHome(context = refuses)
        assertThorsOwnHome("the app refuses to start")
        screens(DisplayMode.BOTTOM_ONLY)
        pressHome()
        assertThorsOwnHome("the screen is off")
    }

    /** The gate then lets every press through, see ButtonGateTest. */
    @Test fun withoutTheHelperTheHomeButtonIsLeftAlone() {
        fun rules(status: ShortcutsStatus) = gateRules(status, emptyList(), homeNeedsTwo = false, recording = false, homePicked = true)
        for (status in listOf(ShortcutsStatus.Idle, ShortcutsStatus.Starting, ShortcutsStatus.Unavailable("no root"))) {
            assertEquals(GateRules(), rules(status))
        }
        assertEquals(GateRules(homePicked = true), rules(ShortcutsStatus.Ready))
    }

    @Test fun theHomeButtonWorksWhenTheHelperFails() {
        runtime.prefs.putString(TOP, FRONTEND)
        val gone = IOException("not running")
        pressHome(focused = Result.failure(gone))
        assertThorsOwnHome("it can't tell the screen")
        pressHome(focused = Result.failure(gone), key = Result.failure(gone))
        assertHomeStarted("it stopped")
        pressHome(focused = Result.failure(TimeoutException()))
        assertEquals("a helper that hangs isn't asked again", 0, homeKeys)
        assertHomeStarted("it hangs")
        runtime.prefs.remove(TOP)
        pressHome(key = Result.failure(gone))
        assertHomeStarted("nothing picked")
    }

    @Test fun onTheLockScreenAndAsleepHomeIsTheThors() {
        runtime.prefs.putString(TOP, FRONTEND)
        val lock = shadowOf(app.getSystemService(KeyguardManager::class.java))
        lock.setKeyguardLocked(true)
        pressHome()
        lock.setKeyguardLocked(false)
        assertThorsOwnHome("locked")
        val power = shadowOf(app.getSystemService(PowerManager::class.java))
        power.setIsInteractive(false)
        pressHome()
        power.setIsInteractive(true)
        assertThorsOwnHome("asleep")
    }

    /** With VOIMA_SHOTS it saves pictures of the page and of the list. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun thePagePicksAnAppForEachScreen() = pickOnThePage("")

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w468dp-h500dp-port-369dpi")
    @Test fun thePagePicksAnAppOnTheBottomScreen() = pickOnThePage("_bottom")

    private fun pickOnThePage(suffix: String) {
        rule.setContent { VoimaTheme { Column(Modifier.background(Voima.Surface).verticalScroll(rememberScrollState()).padding(16.dp)) { BottomScreenPage() } } }
        rule.waitForIdle()
        rule.onAllNodesWithText("Android's own").assertCountEquals(2)
        rule.onNodeWithText("Home app on the top screen").performScrollTo()
        snap("page$suffix")
        press("Home app on the top screen")
        list()
        rule.onAllNodesWithText("Bare launcher").assertCountEquals(1)
        snap("list$suffix")
        press("Frontend")
        assertEquals(FRONTEND, runtime.prefs.getString(TOP))
        assertNull(runtime.prefs.getString(BOTTOM))
        rule.onAllNodesWithText("Frontend").assertCountEquals(1)
        rule.onAllNodesWithText("Android's own").assertCountEquals(1)
        rule.onNodeWithText("Home app on the top screen").performScrollTo()
        snap("picked$suffix")

        press("Home app on the bottom screen")
        list()
        rule.onAllNodesWithText("Frontend").assertCountEquals(0)
        press("Notes")
        assertEquals(NOTES, runtime.prefs.getString(BOTTOM))

        press("Home app on the top screen")
        list("Bare launcher")
        rule.onNodeWithText("Android's own").assertExists()
        snap("list_picked$suffix")
        press("Android's own")
        assertNull(runtime.prefs.getString(TOP))
        assertEquals(NOTES, runtime.prefs.getString(BOTTOM))
    }

    @Test fun aRemovedAppShowsAsAndroidsOwn() {
        runtime.prefs.putString(TOP, "gone.app")
        rule.setContent { VoimaTheme { Column(Modifier.verticalScroll(rememberScrollState())) { BottomScreenPage() } } }
        rule.waitForIdle()
        rule.onAllNodesWithText("Android's own").assertCountEquals(2)
    }

    private fun press(text: String) {
        rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
    }

    /** The apps are read off the UI thread. */
    private fun list(app: String = "Notes") =
        rule.waitUntil(5_000) { rule.onAllNodesWithText(app).fetchSemanticsNodes().isNotEmpty() }

    private fun snap(name: String) {
        val dir = System.getenv("VOIMA_SHOTS") ?: return
        rule.waitForIdle()
        File(dir, "home-apps").apply { mkdirs() }.resolve("$name.png").outputStream().use {
            val root = rule.activity.window.decorView
            val picture = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(picture))
            picture.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private companion object {
        const val TOP = "home_app_top"
        const val BOTTOM = "home_app_bottom"
        const val LAUNCHER = "a.launcher"
        const val FRONTEND = "f.frontend"
        const val NOTES = "n.notes"
        const val BARE = "b.bare"
    }
}
