package fi.voima.thor.ui.search

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.priv.Grant
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.core.str
import fi.voima.thor.lights.LightsUiFakes
import fi.voima.thor.panel.model.PanelPart
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.ui.AppNav
import fi.voima.thor.ui.AppRoute
import fi.voima.thor.ui.AppShell
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.LocalNav
import fi.voima.thor.ui.screens.AccessContent
import fi.voima.thor.ui.screens.SystemPage
import fi.voima.thor.ui.setup.accessTitle
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** From a result to the row it means, and back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
class SettingsJumpTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val app get() = VoimaSettings.get(ctx)
    private val nav = AppNav(AppRoute(Dest.HOME))

    @Before fun lightsOnFakes() { LightsUiFakes.install(ctx) }

    @After fun back() {
        LightsUiFakes.uninstall()
        app.update { it.copy(advancedSettings = false) }
    }

    private fun shell() {
        rule.mainClock.autoAdvance = false
        rule.setContent { VoimaTheme { AppShell(VoimaCore.get(ctx), nav = nav) {} } }
        later(500)
    }

    /** A route set by hand reaches the page only once the main thread is idle. */
    private fun later(ms: Long) {
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(ms)
        rule.waitForIdle()
    }

    /** Goes to the result called [name] on [page], for as long as it takes to scroll there, but not to go out again. */
    private fun jump(name: String, page: String) {
        val found = SettingsSearch(app.state.value.advancedSettings, PowerSettings()).find(name).first { it.name == name && it.page == page }
        rule.runOnUiThread { nav.seek(found.route, found.sought) }
        later(700)
    }

    private fun pressBack() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        later(700)
    }

    private fun row(name: String) = rule.onNode(hasText(name) and hasClickAction())

    /** Each one has its page, and there its row, or what it says it needs. */
    @Test(timeout = 600_000) fun everyResultLeadsToSomethingOnItsPage() {
        app.update { it.copy(advancedSettings = true) }
        shell()
        val lost = mutableListOf<String>()
        for (s in allSettings()) {
            val names = listOf(s.name()) + s.behind.map { str(it) }
            rule.runOnUiThread { nav.seek(s.route, if (s.isPage) null else Sought(names, s.part)) }
            later(500)
            assertEquals(s.route, nav.route)
            // Device health reads its values off the main thread first.
            if (s.route.child == SystemPage.HEALTH.name) repeat(100) {
                if (nav.sought?.best == null) { Thread.sleep(20); later(50) }
            }
            if (!s.isPage && nav.sought?.best == null) lost += "${s.route.child ?: s.route.dest}: ${s.name()}"
            rule.runOnUiThread { nav.back() }
        }
        assertEquals(emptyList<String>(), lost)
    }

    @Test(timeout = 120_000) fun theRowComesIntoViewGetsTheFocusAndLightsUpOnce() {
        shell()
        jump("Copy report for a bug", "System")
        val row = row("Copy report for a bug")
        row.assertIsFocused()
        assertTrue("${row.getBoundsInRoot()}", row.getBoundsInRoot().let { it.top.value > 44 && it.bottom.value < 420 })
        assertTrue(nav.sought != null)
        later(3_000)
        assertNull(nav.sought)
        row.assertIsFocused()
    }

    /** Further down the page a row that is also called Mode picks which modes the bottom panel shows. */
    @Test(timeout = 120_000) fun powerModeLeadsToTheModesNotToWhichOnesShow() {
        shell()
        jump("Power mode", "Power > Performance")
        rule.onAllNodes(hasText("Auto") and hasClickAction()).onFirst().assertIsFocused()
    }

    /** They are plain labels, a screen and more below the title of their section. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test(timeout = 120_000) fun theKeyboardsThemeAndAccentComeIntoView() {
        shell()
        for (name in listOf("Theme", "Accent")) {
            jump(name, "Bottom screen > Keyboard")
            later(3_000)
            val label = rule.onNodeWithText(name).getUnclippedBoundsInRoot()
            assertTrue("$name $label", label.top.value > 44 && label.bottom.value < 360)
        }
    }

    /** Apart from the one above, whose drawing puts Android in touch mode. */
    @Test(timeout = 120_000) fun theKeyboardsPickedThemeAndAccentGetTheFocus() {
        shell()
        for ((name, picked) in listOf("Theme" to "Follow panel", "Accent" to "Theme's own")) {
            jump(name, "Bottom screen > Keyboard")
            row(picked).assertIsFocused()
        }
    }

    /** Also from a result on the page itself, which shares its scroll position. */
    @Test(timeout = 120_000) fun backReturnsToTheSamePlace() {
        shell()
        rule.runOnUiThread { nav.select(Dest.SYSTEM) }
        later(500)
        // Not performScrollTo: it waits for an animation, and the clock stands still.
        rule.runOnUiThread { nav.scrolls.getValue("SYSTEM/").dispatchRawDelta(1_000f) }
        later(500)
        val down = nav.scrolls.getValue("SYSTEM/").value
        assertTrue(down > 0)
        for ((name, page) in listOf("Turn the Thor off at" to "Sleep", "Changelog" to "System", "App theme" to "System", "Copy report for a bug" to "System")) {
            jump(name, page)
            pressBack()
            assertEquals(name, AppRoute(Dest.SYSTEM), nav.route)
            assertEquals(name, down, nav.scrolls.getValue("SYSTEM/").value)
        }
    }

    /** Each search returns to its own place, also after Android has closed the app in between. */
    @Test(timeout = 120_000) fun backAfterTwoSearchesReturnsToBothPlaces() {
        shell()
        rule.runOnUiThread { nav.select(Dest.SYSTEM) }
        later(500)
        val scroll = nav.scrolls.getValue("SYSTEM/")
        rule.runOnUiThread { scroll.dispatchRawDelta(1_000f) }
        later(500)
        val first = scroll.value
        jump("App theme", "System")
        later(3_000)
        val second = scroll.value
        assertTrue("$first $second", first > 0 && first != second)
        jump("Turn the Thor off at", "Sleep")
        val saved = with(AppNav.Saver) { SaverScope { true }.save(nav) }!!

        pressBack()
        assertEquals(second, scroll.value)
        pressBack()
        assertEquals(first, scroll.value)

        val again = AppNav.Saver.restore(saved)!!
        repeat(2) { again.back() }
        assertEquals(AppRoute(Dest.SYSTEM), again.route)
        assertEquals(first, again.scrolls.getValue("SYSTEM/").value)
    }

    /** They are below all the tiles, in a list that makes its rows only when they come into view. */
    @Test(timeout = 120_000) fun theRowsBelowTheTilesComeIntoViewAndLightUp() {
        shell()
        for (name in listOf("Tile names", "Columns", "Rows")) {
            jump(name, "Bottom screen > Edit panel > ${PanelPart.TILES.title}")
            val row = rule.onNodeWithText(name)
            row.assertIsDisplayed()
            assertTrue("$name ${row.getBoundsInRoot()}", row.getBoundsInRoot().bottom.value < 420)
            assertTrue(name, nav.sought?.best != null)
            later(3_000)
            assertNull(name, nav.sought)
            rule.runOnUiThread { nav.select(Dest.HOME) }
            later(500)
        }
    }

    @Test(timeout = 120_000) fun aRowBehindASwitchLeadsToTheSwitch() {
        shell()
        jump("Battery below", "Sleep > When to sleep")
        row("Only below a battery level").assertIsFocused()
    }

    @Test(timeout = 120_000) fun aRowThisThorDoesNotHaveLeadsToItsPlace() {
        shell()
        jump("Ultra Black", "System")
        rule.onNodeWithText("Ultra Black").assertDoesNotExist()
        assertTrue(rule.onNodeWithText("Color strength").getBoundsInRoot().bottom.value < 420)
    }

    @Test(timeout = 120_000) fun aRowOfAdvancedSettingsLeadsToTheirSwitchWhileTheyAreOff() {
        shell()
        jump("Power limit", "System > Advanced settings")
        row("Advanced settings").assertIsFocused()
        app.update { it.copy(advancedSettings = true) }
        pressBack()
        jump("Power limit", "Power > Performance")
        row("Power limit").assertIsFocused()
    }

    /** A permission that is allowed already sits in a list that is closed. */
    @Test(timeout = 120_000) fun theListOfAllowedPermissionsOpens() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            CompositionLocalProvider(LocalNav provides nav) {
                VoimaTheme { Column { AccessContent(Grant.entries.associateWith { true }) {} } }
            }
        }
        later(200)
        val title = accessTitle(Grant.USAGE)
        rule.onNodeWithText(title).assertDoesNotExist()
        rule.runOnUiThread { nav.seek(AppRoute(Dest.SYSTEM, SystemPage.ACCESS.name), Sought(listOf(title))) }
        later(700)
        row(title).assertIsFocused()
    }
}
