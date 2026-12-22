package fi.voima.thor

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.core.settings.AppConfigBackup
import fi.voima.thor.core.settings.AppConfigResetter
import fi.voima.thor.core.settings.VoimaSettings
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.replay.ClipLength
import fi.voima.thor.replay.ReplaySettings
import fi.voima.thor.ui.screens.BackupAndResetSection
import fi.voima.thor.ui.screens.SystemScreen
import fi.voima.thor.ui.setup.SetupWizard
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-xxhdpi")
class SystemBackupResetUiTest {
    @get:Rule val rule = createComposeRule()

    private lateinit var ctx: Context

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        VoimaSettings.resetForTest()
        ReplaySettings.resetForTest()
        AppConfigResetter.resetAll(ctx)
    }

    @Test
    fun resetDialogCancelLeavesSettingsIntact() {
        VoimaSettings.get(ctx).update { it.copy(onboardingDone = true) }
        PanelRuntime.get(ctx).oledIdleAutoDim = true

        rule.setContent {
            VoimaTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SystemScreen(rerunSetup = {})
                }
            }
        }

        rule.onNodeWithText("Backup & reset").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Save config").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Load config").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Reset & start fresh").performScrollTo().performClick()

        rule.onNodeWithText("Reset all settings?").assertIsDisplayed()
        rule.onNodeWithText("Your Android permissions and saved screenshots or replays are kept.").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()

        rule.onNodeWithText("Reset all settings?").assertDoesNotExist()
        assertTrue(VoimaSettings.get(ctx).value.onboardingDone)
        assertTrue(PanelRuntime.get(ctx).oledIdleAutoDim)
    }

    @Test
    fun confirmResetClearsSettingsAndLaunchesFreshSetupWizard() {
        val core = VoimaCore.get(ctx)
        core.settings.update { it.copy(onboardingDone = true) }
        PanelRuntime.get(ctx).oledIdleAutoDim = true

        var resetCalled = false
        rule.setContent {
            VoimaTheme {
                val settings by core.settings.state.collectAsState()
                if (!settings.onboardingDone) {
                    SetupWizard(core, readAccess = { emptyMap() }, start = {}, dualScreenOverride = false) {}
                } else {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        SystemScreen(rerunSetup = {}, onResetAll = {
                            resetCalled = true
                            AppConfigResetter.resetAll(ctx)
                        })
                    }
                }
            }
        }

        rule.onNodeWithText("Reset & start fresh").performScrollTo().performClick()
        rule.onNodeWithText("Reset all settings?").assertIsDisplayed()
        rule.onNode(hasText("Reset & start fresh") and hasAnyAncestor(isDialog())).performClick()
        rule.waitForIdle()

        assertTrue("Expected onResetAll callback to be invoked", resetCalled)
        assertFalse("Expected onboardingDone=false after reset", core.settings.value.onboardingDone)
        assertFalse("Expected oledIdleAutoDim=false after reset", PanelRuntime.get(ctx).oledIdleAutoDim)
        // Setup starts again at its first step.
        rule.onNodeWithText("简体中文").assertIsDisplayed()
    }

    @Test
    fun loadConfigConfirmationRestoresBackup() {
        PanelRuntime.get(ctx).oledIdleAutoDim = true
        ReplaySettings.get(ctx).update { it.copy(length = ClipLength.M5) }
        val backupJson = AppConfigBackup.exportJson(ctx)

        AppConfigResetter.resetAll(ctx)
        assertFalse(PanelRuntime.get(ctx).oledIdleAutoDim)
        assertEquals(ClipLength.M1, ReplaySettings.get(ctx).value.length)

        rule.setContent {
            VoimaTheme {
                Column {
                    BackupAndResetSection(
                        onResetAll = {},
                        initialPendingImportJson = backupJson,
                    )
                }
            }
        }

        rule.onNodeWithText("Replace your current settings with this backup?").assertIsDisplayed()
        rule.onNode(hasText("Load config") and hasAnyAncestor(isDialog())).performClick()
        rule.waitForIdle()

        assertTrue(PanelRuntime.get(ctx).oledIdleAutoDim)
        assertEquals(ClipLength.M5, ReplaySettings.get(ctx).value.length)
        // On the page, and in the notice banner's own window.
        rule.onAllNodesWithText(fi.voima.thor.core.settings.AppConfigBackup.RESTORED).onFirst().assertIsDisplayed()
    }

    /** Android's file picker is an app of its own, and a player can have removed or disabled it. */
    @Test
    fun saveAndLoadDoNotCrashWithoutAFilePicker() {
        org.robolectric.Shadows.shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).checkActivities(true)
        rule.setContent { VoimaTheme { Column { BackupAndResetSection(onResetAll = {}) } } }
        rule.onNodeWithText("Save config").performClick()
        rule.onNodeWithText("Load config").performClick()
        rule.waitForIdle()
    }
}
