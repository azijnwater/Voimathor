package fi.voima.thor.ui.power

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-xhdpi")
class AppRowsTest {
    @get:Rule val rule = createComposeRule()
    private val all = List(150) { InstalledApp("app.n$it", "App $it") }
    private var apps by mutableStateOf(all)
    private var picked: InstalledApp? = null

    private fun frame() { rule.waitForIdle(); rule.mainClock.advanceTimeByFrame(); rule.waitForIdle() }
    private fun rows() = rule.onAllNodes(hasClickAction()).fetchSemanticsNodes().size

    @Test fun theRestOfTheRowsFollowAFewPerFrame() {
        rule.mainClock.autoAdvance = false
        rule.setContent { VoimaTheme { Column(Modifier.verticalScroll(rememberScrollState())) { AppRows(apps) { picked = it } } } }
        assertTrue("${rows()} rows at once", rows() <= 20)
        repeat(45) { frame() }
        assertEquals(150, rows())

        // Clearing a search brings all of them back, again not in one frame.
        rule.runOnIdle { apps = all.take(3) }
        frame()
        assertEquals(3, rows())
        rule.runOnIdle { apps = all }
        frame()
        assertTrue("${rows()} rows at once", rows() <= 20)

        rule.mainClock.autoAdvance = true
        rule.onNodeWithText("App 149").performScrollTo().performClick()
        assertEquals(all.last(), picked)
    }
}
