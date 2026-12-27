package fi.voima.thor

import android.content.ContentResolver
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Conflict
import fi.voima.thor.core.VoimaCore
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.FanPlans
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.sleep.VoimaSleep
import fi.voima.thor.ui.screens.HomeScreen
import fi.voima.thor.ui.theme.VoimaTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowApplicationPackageManager
import java.util.concurrent.ConcurrentHashMap

/**
 * 1 Hz power samples must update only the live stat tiles and fan readout on HomeScreen, without
 * recomposing the rest of HomeScreen or issuing synchronous PackageManager / Settings.System IPCs.
 */
@OptIn(InternalComposeTracingApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [33],
    qualifiers = "w832dp-h468dp-land-xxhdpi",
    shadows = [
        HomeScreenSampleIpcTest.CountingPackageManagerShadow::class,
        HomeScreenSampleIpcTest.CountingSystemSettingsShadow::class,
    ],
)
class HomeScreenSampleIpcTest {
    @get:Rule val rule = createComposeRule()

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val ran = mutableListOf<String>()

    @Suppress("DEPRECATION")
    @Before fun resetState() {
        CountingPackageManagerShadow.reset()
        CountingSystemSettingsShadow.clearAll()
        ran.clear()
        // Keep PowerHost's background 1 Hz sampler timer idle so only our explicit ticks drive HomeScreen.
        shadowOf(ctx.getSystemService(PowerManager::class.java)).setIsInteractive(false)
    }

    @After fun stopTracing() = trace(on = false)

    private fun trace(on: Boolean) = Composer.setTracer(object : CompositionTracer {
        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
            if (on && info.startsWith(SCREENS_PKG)) {
                ran += info.removePrefix(SCREENS_PKG).substringBefore(' ')
            }
        }
        override fun traceEventEnd() = Unit
        override fun isTraceInProgress() = on
    })

    @Suppress("UNCHECKED_CAST")
    private fun sampleFlow(context: Context): MutableStateFlow<PowerSample> {
        val host = VoimaPower::class.java
            .getDeclaredMethod("host", Context::class.java)
            .apply { isAccessible = true }
            .invoke(VoimaPower, context)!!
        val sampler = host.javaClass.getDeclaredField("sampler").apply { isAccessible = true }.get(host)!!
        return sampler.javaClass.getDeclaredField("_sample").apply { isAccessible = true }.get(sampler) as MutableStateFlow<PowerSample>
    }

    @Test fun tenSampleTicksUnmanagedIssueZeroSystemOrPackageIpcs() {
        Settings.System.putInt(ctx.contentResolver, FanPlans.KEY_MODE, 4) // Smart
        val power = VoimaPower.of(ctx)
        power.setManage(false)
        rule.waitUntil { !power.state.value.settings.manage }
        val samples = sampleFlow(ctx)

        CountingPackageManagerShadow.reset()
        CountingSystemSettingsShadow.reset()
        ran.clear()
        trace(on = true)

        rule.setContent {
            VoimaTheme {
                Column {
                    HomeScreen(VoimaCore.get(LocalContext.current)) {}
                }
            }
        }
        rule.waitForIdle()

        val initPm = CountingPackageManagerShadow.sleepAppInfoCalls
        val initSettings = CountingSystemSettingsShadow.fanModeReads
        val initHome = ran.count { it == "HomeScreen" }
        val initStats = ran.count { it == "HomeLiveStatsSection" }
        val initFanRow = ran.count { it == "HomeFanRow" }

        assertEquals("initial PackageManager.getApplicationInfo calls", Conflict.SLEEP.pkgs.size, initPm)
        assertEquals("initial Settings.System fan_mode reads", 1, initSettings)
        assertEquals("initial HomeScreen compositions", 1, initHome)
        assertEquals("initial HomeLiveStatsSection compositions", 1, initStats)
        assertEquals("initial HomeFanRow compositions", 1, initFanRow)

        CountingPackageManagerShadow.reset()
        CountingSystemSettingsShadow.reset()
        ran.clear()

        for (i in 1..10) {
            samples.value = PowerSample(
                cpuC = 45 + i,
                fanPercent = 30 + i,
                batteryPercent = 80 - (i % 5),
                watts = 4.0 + i * 0.2,
            )
            rule.waitForIdle()
        }

        val tickPm = CountingPackageManagerShadow.sleepAppInfoCalls
        val tickSettings = CountingSystemSettingsShadow.fanModeReads
        val tickHome = ran.count { it == "HomeScreen" }
        val tickChips = ran.count { it == "PowerModeChips" }
        val tickStats = ran.count { it == "HomeLiveStatsSection" }
        val tickFanRow = ran.count { it == "HomeFanRow" }

        assertEquals("PackageManager IPCs over 10 sample ticks", 0, tickPm)
        assertEquals("Settings.System IPCs over 10 sample ticks", 0, tickSettings)
        assertEquals("HomeScreen recompositions over 10 sample ticks", 0, tickHome)
        assertEquals("PowerModeChips recompositions over 10 sample ticks", 0, tickChips)
        assertEquals("HomeLiveStatsSection recompositions over 10 sample ticks", 10, tickStats)
        assertEquals("HomeFanRow recompositions over 10 sample ticks", 10, tickFanRow)

        rule.onNodeWithText("55°C").assertExists()
        rule.onNodeWithText("40%").assertExists()
        rule.onNodeWithText("Smart Mode, 40%").assertExists()
    }

    @Test fun tenSampleTicksManagedNeverReadStockFanAndStayZeroIpc() {
        val power = VoimaPower.of(ctx)
        power.setManage(true)
        power.setFanMode(FanMode.AUTO)
        rule.waitUntil { power.state.value.settings.manage && power.state.value.settings.fanMode == FanMode.AUTO }
        val samples = sampleFlow(ctx)

        CountingPackageManagerShadow.reset()
        CountingSystemSettingsShadow.reset()
        ran.clear()
        trace(on = true)

        rule.setContent {
            VoimaTheme {
                Column {
                    HomeScreen(VoimaCore.get(LocalContext.current)) {}
                }
            }
        }
        rule.waitForIdle()

        assertEquals(Conflict.SLEEP.pkgs.size, CountingPackageManagerShadow.sleepAppInfoCalls)
        assertEquals(0, CountingSystemSettingsShadow.fanModeReads)

        CountingPackageManagerShadow.reset()
        CountingSystemSettingsShadow.reset()
        ran.clear()

        for (i in 1..10) {
            samples.value = PowerSample(cpuC = 50 + i, fanPercent = 25 + i, batteryPercent = 70, watts = 5.0)
            rule.waitForIdle()
        }

        assertEquals(0, CountingPackageManagerShadow.sleepAppInfoCalls)
        assertEquals(0, CountingSystemSettingsShadow.fanModeReads)
        assertEquals(0, ran.count { it == "HomeScreen" })
        rule.onNodeWithText("Auto, 35%").assertExists()
    }

    @Test fun sleepSummaryAndStockFanRefreshOnResumeAndSettingsChanges() {
        Settings.System.putInt(ctx.contentResolver, FanPlans.KEY_MODE, 1) // Quiet
        val power = VoimaPower.of(ctx)
        power.setManage(false)
        rule.waitUntil { !power.state.value.settings.manage }
        VoimaSleep.setEnabled(ctx, false)
        sampleFlow(ctx).value = PowerSample(fanPercent = 32)

        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
            override val lifecycle: Lifecycle get() = registry
        }

        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                VoimaTheme {
                    Column {
                        HomeScreen(VoimaCore.get(LocalContext.current)) {}
                    }
                }
            }
        }
        rule.waitForIdle()

        rule.onNodeWithText("Quiet Mode, 32%").assertExists()
        rule.onNodeWithText("Off").assertExists()

        // Sleep setting change updates summary immediately without needing a pause/resume.
        VoimaSleep.setEnabled(ctx, true)
        rule.waitForIdle()
        rule.onNodeWithText("On").assertExists()

        // The bottom panel can switch the stock fan while Home stays open.
        Settings.System.putInt(ctx.contentResolver, FanPlans.KEY_MODE, 5) // Sports
        rule.waitForIdle()
        rule.onNodeWithText("Sports Mode, 32%").assertExists()

        // Leaving and returning refreshes both stock fan mode and conflicting sleep app detection.
        rule.runOnUiThread { owner.registry.currentState = Lifecycle.State.STARTED }
        rule.waitForIdle()

        Settings.System.putInt(ctx.contentResolver, FanPlans.KEY_MODE, 4) // Smart
        shadowOf(ctx.packageManager).installPackage(
            PackageInfo().apply {
                packageName = Conflict.SLEEP.pkg
                applicationInfo = ApplicationInfo().apply {
                    packageName = Conflict.SLEEP.pkg
                    enabled = true
                }
            },
        )

        rule.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        rule.waitForIdle()

        rule.onNodeWithText("Smart Mode, 32%").assertExists()
        rule.onNodeWithText("Off: another sleep app is installed").assertExists()

        // Switching Manage power on then off again re-reads stock fan mode once when unmanaged resumes.
        Settings.System.putInt(ctx.contentResolver, FanPlans.KEY_MODE, 5) // Sports
        rule.waitForIdle() // Drain PowerHost's ContentObserver read before counting HomeScreen reads.
        CountingSystemSettingsShadow.reset()
        power.setManage(true)
        power.setFanMode(FanMode.AUTO)
        rule.waitUntil { power.state.value.settings.manage && power.state.value.settings.fanMode == FanMode.AUTO }
        rule.waitForIdle()
        assertEquals(0, CountingSystemSettingsShadow.fanModeReads)
        rule.onNodeWithText("Auto, 32%").assertExists()

        power.setManage(false)
        rule.waitUntil { !power.state.value.settings.manage }
        rule.waitForIdle()
        assertEquals(1, CountingSystemSettingsShadow.fanModeReads)
        rule.onNodeWithText("Sports Mode, 32%").assertExists()
    }

    @Implements(className = "android.app.ApplicationPackageManager")
    class CountingPackageManagerShadow : ShadowApplicationPackageManager() {
        @Implementation
        @Throws(PackageManager.NameNotFoundException::class)
        override fun getApplicationInfo(packageName: String, flags: Int): ApplicationInfo {
            if (packageName in Conflict.SLEEP.pkgs) sleepAppInfoCalls++
            return super.getApplicationInfo(packageName, flags)
        }

        companion object {
            var sleepAppInfoCalls = 0
            fun reset() { sleepAppInfoCalls = 0 }
        }
    }

    @Implements(Settings.System::class)
    class CountingSystemSettingsShadow {
        companion object {
            private val values = ConcurrentHashMap<String, String>()
            var fanModeReads = 0
            fun reset() { fanModeReads = 0 }
            fun clearAll() {
                values.clear()
                fanModeReads = 0
            }

            @JvmStatic
            @Implementation
            fun getStringForUser(cr: ContentResolver?, name: String?, userHandle: Int): String? {
                if (name == FanPlans.KEY_MODE) fanModeReads++
                return name?.let(values::get)
            }

            @JvmStatic
            @Implementation
            fun putStringForUser(cr: ContentResolver?, name: String?, value: String?, userHandle: Int): Boolean {
                if (name == null) return false
                if (value == null) values.remove(name) else values[name] = value
                cr?.notifyChange(Settings.System.getUriFor(name), null)
                return true
            }
        }
    }

    private companion object {
        const val SCREENS_PKG = "fi.voima.thor.ui.screens."
    }
}
