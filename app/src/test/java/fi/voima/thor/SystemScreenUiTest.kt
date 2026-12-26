package fi.voima.thor

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.priv.Grant
import fi.voima.thor.ui.AppShell
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.screens.AccessContent
import fi.voima.thor.ui.screens.BugReport
import fi.voima.thor.ui.screens.SystemScreen
import fi.voima.thor.ui.screens.accessOrder
import fi.voima.thor.ui.screens.accessSummary
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** System: access and setup, device health, updates, diagnostics and about in one destination. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
class SystemScreenUiTest {
    @get:Rule val rule = createComposeRule()
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    private fun show(rerun: () -> Unit = {}) {
        rule.setContent { VoimaTheme { Column(Modifier.verticalScroll(rememberScrollState())) { SystemScreen(rerun) } } }
        settle()
    }

    private fun settle() = rule.waitForIdle()

    /** Clicks the first node with exactly [text]; a missing node fails fast instead of printing the whole tree. */
    private fun click(text: String) {
        val nodes = rule.onAllNodesWithText(text, useUnmergedTree = true)
        assertTrue("$text is missing", nodes.fetchSemanticsNodes().isNotEmpty())
        nodes.onFirst().performScrollTo().performClick()
    }

    private fun shows(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test fun accessSummaryPutsRequiredBeforeOptional() {
        assertEquals("Everything allowed", accessSummary(Grant.entries.associateWith { true }))
        assertEquals("1 optional to allow", accessSummary(Grant.entries.associateWith { it != Grant.BLUETOOTH }))
        assertEquals("2 to allow", accessSummary(Grant.entries.associateWith { it != Grant.OVERLAY && it != Grant.PSERVER && it != Grant.USAGE }))
    }

    @Test fun accessListsMissingRequiredGrantsFirst() {
        val (missing, allowed) = accessOrder(Grant.entries.associateWith { it == Grant.NOTIFICATIONS })
        assertEquals(Grant.BLUETOOTH, missing.last())
        assertTrue(Grant.USAGE in missing.takeLast(2))
        assertEquals(listOf(Grant.NOTIFICATIONS), allowed)
    }

    @Test fun firstScreenHoldsEverydayRowsAndAdvancedShowsDiagnostics() {
        show()
        listOf("Appearance", "App theme", "Sounds", "Advanced settings", "Updates", "Permissions", "Device health", "Version", "Changelog", "Copy report for a bug", "Credits", "Run setup again")
            .forEach { assertTrue("$it is missing", shows(it)) }
        listOf("Diagnostics", "Debug tools").forEach { assertTrue("$it shows without Advanced settings", !shows(it)) }
        click("Advanced settings")
        settle()
        assertTrue(fi.voima.thor.core.settings.VoimaSettings.get(ctx).value.advancedSettings)
        listOf("Diagnostics", "Debug tools").forEach { assertTrue("$it is missing", shows(it)) }
    }

    @Test fun soundsAreOnUntilThePlayerTurnsThemOff() {
        val settings = fi.voima.thor.core.settings.VoimaSettings.get(ctx)
        assertTrue(settings.value.sounds)
        show()
        click("Sounds")
        settle()
        assertTrue(!settings.value.sounds)
    }

    /** Notifications and battery allowed; root, overlay and the optional grants missing. */
    private val partly = Grant.entries.associateWith { it == Grant.NOTIFICATIONS || it == Grant.BATTERY }

    private fun showAccess(status: Map<Grant, Boolean>) {
        rule.setContent {
            VoimaTheme { Column(Modifier.verticalScroll(rememberScrollState())) { AccessContent(status) {} } }
        }
        settle()
    }

    private fun top(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().first().positionInRoot.y

    @Test fun accessPageShowsWhatIsMissingFirst() {
        showAccess(partly)
        assertTrue(shows("Still to allow"))
        // Missing rows are listed; allowed ones wait behind Show.
        assertTrue(shows("Root access"))
        assertTrue(!shows("Notifications"))
        assertTrue(top("Root access") < top("Nearby devices (optional)"))
    }

    @Test fun allowedGrantsOpenOnRequest() {
        showAccess(partly)
        click("2 allowed")
        settle()
        assertTrue(shows("Notifications"))
        assertTrue(shows("Unrestricted battery"))
        assertTrue(shows("Hide"))
    }

    @Test fun everythingAllowedSaysSo() {
        showAccess(Grant.entries.associateWith { true })
        assertTrue(shows("Everything is allowed"))
        assertTrue(!shows("Still to allow"))
    }

    @Test fun diagnosticsHoldTheReportsAndThePanelConnection() {
        fi.voima.thor.core.settings.VoimaSettings.get(ctx).update { it.copy(advancedSettings = true) }
        show()
        click("Diagnostics")
        settle()
        listOf("Copy power diagnostics", "Bottom screen panel", "Panel helper").forEach { assertTrue("$it is missing", shows(it)) }
        click("System")
        settle()
        click("Credits")
        settle()
        assertTrue(shows("Nunito, Fredoka and JetBrains Mono"))
    }

    @Test fun copyReportPutsOneTextWithEverySectionOnTheClipboard() {
        show()
        click("Copy report for a bug")
        val clipboard = ctx.getSystemService(ClipboardManager::class.java)
        rule.waitUntil(20_000) { clipboard.primaryClip?.description?.label == "Voimathor bug report" }
        val text = clipboard.primaryClip!!.getItemAt(0).text.toString()
        assertTrue(text.startsWith("Voimathor bug report\n${BugReport.PRIVACY}\nApp version: "))
        listOf("Build type: ", "Build fingerprint: ", "-------- Recent events --------", "-------- Recent crashes --------",
            "-------- Setup --------", "-------- Health --------", "-------- Panel connection --------", "Root access: ",
            "-------- Power --------", "-------- Sleep --------", "-------- Lights --------", "-------- Voimathor log --------",
        ).forEach { assertTrue("$it is missing", it in text) }
    }

    @Test fun homeDeviceLinkOpensDeviceHealthUnderSystem() {
        rule.setContent { VoimaTheme { AppShell(VoimaCore.get(LocalContext.current), start = Dest.HOME) {} } }
        settle()
        // Home's one way to device health is the "Device health" row under its stat tiles.
        click("Device health")
        settle()
        assertTrue(shows("Device health"))
        // The Device health readings, or the line shown while they are read.
        assertTrue(shows("Battery health") || shows("Reading this device…"))
    }
}
