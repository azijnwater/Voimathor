package fi.voima.thor.ui

import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.AppLanguage
import fi.voima.thor.core.FollowsLanguage
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.ui.theme.VoimaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A new language shows in the window that is open. A rebuilt one would blink, and forget which direction is held. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w832dp-h468dp-land-xhdpi")
class LanguageInPlaceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @After fun followSystem() = AppLanguage.pick(ctx, AppLanguage.SYSTEM)

    @Test fun androidLeavesTheWindowOpen() {
        val info = ctx.packageManager.getActivityInfo(ComponentName(ctx, MainActivity::class.java), 0)
        assertTrue(info.configChanges and ActivityInfo.CONFIG_LOCALE != 0)
    }

    @Test fun everyPageReadsTheSameAsOneBuiltInTheNewLanguage() {
        var dest by mutableStateOf(Dest.HOME)
        var built by mutableIntStateOf(0)
        rule.setContent {
            FollowsLanguage { VoimaTheme { key(dest, built) { AppShell(VoimaCore.get(ctx), start = dest) {} } } }
        }
        val old = mutableListOf<String>()
        for (d in Dest.entries) {
            AppLanguage.pick(ctx, AppLanguage.ENGLISH)
            dest = d
            val english = texts()
            AppLanguage.pick(ctx, AppLanguage.CHINESE)
            val inPlace = texts()
            built++
            val fresh = texts()
            assertTrue("$d stayed English", english != fresh)
            (inPlace - fresh.toSet()).forEach { old += "$d: $it" }
        }
        assertEquals(emptyList<String>(), old)
    }

    private fun texts(): List<String> {
        rule.waitForIdle()
        return rule.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes().flatMap { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        }
    }
}
