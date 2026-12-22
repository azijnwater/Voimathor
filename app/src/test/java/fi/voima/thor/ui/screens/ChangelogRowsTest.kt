package fi.voima.thor.ui.screens

import android.content.Context
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.ui.AppNav
import fi.voima.thor.ui.AppRoute
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.LocalNav
import fi.voima.thor.ui.theme.VoimaTheme
import fi.voima.thor.update.Changelog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-xxhdpi")
class ChangelogRowsTest {
    @get:Rule val rule = createComposeRule()
    private val entries = Changelog.read(ApplicationProvider.getApplicationContext<Context>()).flatMap { it.entries }

    private fun shows(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun open(scroll: ScrollState) {
        val route = AppRoute(Dest.SYSTEM, SystemPage.CHANGELOG.name)
        val nav = AppNav(route).apply { scrolls[route.scrollKey] = scroll }
        rule.mainClock.autoAdvance = false
        rule.setContent {
            VoimaTheme { CompositionLocalProvider(LocalNav provides nav) { Column(Modifier.verticalScroll(scroll)) { ChangelogScreen() } } }
        }
    }

    @Test fun theNewestNotesComeFirstAndTheRestFollow() {
        open(ScrollState(0))
        assertTrue(shows(entries.first().text))
        assertFalse("the whole list in the first frame", shows(entries.last().text))
        repeat(entries.size) { rule.mainClock.advanceTimeByFrame() }
        assertTrue(shows(entries.last().text))
    }

    /** Back from a setting a note opened: a list still short would push the page back to the top. */
    @Test fun aPageThatComesBackScrolledIsWholeAtOnce() {
        open(ScrollState(400))
        assertTrue(shows(entries.last().text))
    }

    @Test fun backFromALinkFarDownKeepsYourPlace() {
        val route = AppRoute(Dest.SYSTEM, SystemPage.CHANGELOG.name)
        val nav = AppNav(route)
        val scroll = ScrollState(0)
        nav.scrolls[route.scrollKey] = scroll
        rule.setContent {
            VoimaTheme {
                CompositionLocalProvider(LocalNav provides nav) {
                    if (nav.route == route) Column(Modifier.verticalScroll(scroll)) { ChangelogScreen() }
                }
            }
        }
        val link = entries.last { it.open != null }
        rule.onNodeWithText(link.text).performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(changeRoute(link.open!!), nav.route)
        val before = scroll.value
        assertTrue(before > 0)

        rule.runOnIdle { nav.back() }
        rule.waitForIdle()
        assertEquals(before, scroll.value)
    }
}
