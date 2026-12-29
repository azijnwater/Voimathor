package fi.voima.thor

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.ui.power.SavedProfilesPage
import fi.voima.thor.ui.theme.VoimaTheme
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowToast

/** Saved profiles to a file, which the page writes in the background. */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h1400dp-land-xxhdpi")
class SavedProfilesExportTest {
    /** Goes on after background work on the main thread, as the app does. The rule's own dispatcher goes on where the work ended. */
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>(StandardTestDispatcher())
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val core get() = VoimaPower.of(ctx)

    @After fun tearDown() = core.deleteAllSetups()

    private fun clickExport() {
        rule.onNodeWithText("Export").performScrollTo().performClick()
        rule.waitForIdle()
    }

    @Test fun exportOnlyAsksForAFileWhenThereAreSavedProfiles() {
        rule.setContent {
            VoimaTheme {
                val st by core.state.collectAsStateWithLifecycle()
                Column(Modifier.verticalScroll(rememberScrollState())) { SavedProfilesPage(core, st, null) }
            }
        }
        val activity = shadowOf(rule.activity)
        // Without the grant for the banner a message is a toast.
        ShadowSettings.setCanDrawOverlays(false)
        clickExport()
        assertNull(activity.nextStartedActivity)
        core.createSetup("Quiet", Limits())
        rule.waitUntil(3000) { core.state.value.settings.setups.isNotEmpty() }
        clickExport()
        val picker = activity.nextStartedActivity
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.action)
        assertEquals("application/json", picker.type)
        val file = File.createTempFile("profiles", ".json", ctx.cacheDir)
        try {
            rule.runOnUiThread {
                activity.receiveResult(picker, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
            }
            // The page's last step. The file is there a moment earlier, with the page still at work.
            rule.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                ShadowToast.getTextOfLatestToast() == "Exported your profiles"
            }
            assertEquals(core.exportSetups(), file.readText())
        } finally {
            file.delete()
        }
    }
}
