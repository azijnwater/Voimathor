package fi.voima.thor

import android.app.AppOpsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Process
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.BuiltFor
import fi.voima.thor.core.ThorModel
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.lights.InGameLights
import fi.voima.thor.lights.LightsUiFakes
import fi.voima.thor.power.facade.Blocked
import fi.voima.thor.power.facade.PowerState
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.ui.AppShell
import fi.voima.thor.ui.Dest
import fi.voima.thor.ui.lights.LightsPage
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

/** Lights > While gaming follows a game only while power notices games: the row says what is missing and leads there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h420dp-land-xxhdpi")
class WhileGamingRowTest {
    @get:Rule(order = 0) val builtFor = BuiltFor(ThorModel.THOR)
    @get:Rule(order = 1) val rule = createComposeRule()
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val power get() = VoimaPower.of(ctx)
    private val lights = LightsUiFakes.install(ctx).apply { core.setInGame(InGameLights.DIM) }

    @After fun tearDown() = LightsUiFakes.uninstall()

    private fun power(manage: Boolean, usageAccess: Boolean) {
        shadowOf(ctx.getSystemService(AppOpsManager::class.java)).setMode(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName,
            if (usageAccess) AppOpsManager.MODE_ALLOWED else AppOpsManager.MODE_IGNORED,
        )
        power.setManage(manage)
        power.start()
        powerIs { it.settings.manage == manage && it.grants.usageAccess == usageAccess }
    }

    private fun powerIs(wanted: (PowerState) -> Boolean) = rule.waitUntil(5_000) { wanted(power.state.value) }

    private fun show() {
        rule.setContent { VoimaTheme { Column(Modifier.verticalScroll(rememberScrollState())) { LightsPage() } } }
        rule.waitForIdle()
    }

    private fun press(text: String) {
        rule.onNodeWithText(text).performScrollTo().performClick()
        rule.waitForIdle()
    }

    @Test fun withPowerNoticingGamesItIsAChoice() {
        power(manage = true, usageAccess = true)
        show()
        rule.onNodeWithText("Needs", substring = true).assertDoesNotExist()
        press("While gaming")
        press("Turn off")
        assertEquals(InGameLights.OFF, lights.settings.inGame)
    }

    @Test fun withManagePowerOffItSaysSoAndLeadsThere() {
        power(manage = false, usageAccess = false)
        rule.setContent { VoimaTheme { AppShell(VoimaCore.get(LocalContext.current), start = Dest.LIGHTS) {} } }
        rule.waitForIdle()
        rule.onNodeWithText("Needs Manage power").assertExists()
        rule.onNodeWithText("Dim").assertExists()
        press("While gaming")
        rule.onNodeWithText("Manage power").assertExists()
        assertEquals("the choice is kept", InGameLights.DIM, lights.settings.inGame)
    }

    @Test fun withoutUsageAccessItOpensAndroidsPage() {
        power(manage = true, usageAccess = false)
        show()
        rule.onNodeWithText("Needs usage access").assertExists()
        press("While gaming")
        assertEquals(Settings.ACTION_USAGE_ACCESS_SETTINGS, shadowOf(ctx as android.app.Application).nextStartedActivity?.action)
        assertEquals("the choice is kept", InGameLights.DIM, lights.settings.inGame)
    }

    @Test fun turningManagePowerOnBringsTheChoiceBack() {
        power(manage = false, usageAccess = true)
        show()
        rule.onNodeWithText("Needs Manage power").assertExists()
        power(manage = true, usageAccess = true)
        rule.waitForIdle()
        rule.onNodeWithText("Needs Manage power").assertDoesNotExist()
        rule.onNodeWithText("Dim").assertExists()
    }

    @Test fun anotherPowerAppIsTheReason() {
        ShadowBuild.setModel("AYN Thor")
        ShadowBuild.setSystemOnChipModel("QCS8550")
        val pkg = "com.aure.clustertune"
        shadowOf(ctx.packageManager).installPackage(
            PackageInfo().apply { packageName = pkg; applicationInfo = ApplicationInfo().apply { packageName = pkg; enabled = true } },
        )
        power(manage = false, usageAccess = false)
        powerIs { it.blocked == Blocked.STANDALONE }
        show()
        rule.onNodeWithText("Not available while another power app is installed").assertExists()
        rule.onNodeWithText("Needs", substring = true).assertDoesNotExist()
    }
}
