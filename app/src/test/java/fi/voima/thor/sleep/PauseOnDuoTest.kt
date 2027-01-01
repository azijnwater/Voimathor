package fi.voima.thor.sleep

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Thor
import fi.voima.thor.core.ThorModel
import fi.voima.thor.core.root.BinderTransport
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild

/** On the Duo every write below /sys is refused, the one that pauses as well as the one that resumes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PauseOnDuoTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val builtFor = Thor.builtFor

    @Before fun duo() {
        Thor.builtFor = ThorModel.DUO
        ShadowBuild.setModel(Thor.DUO_MODEL)
        ShadowBuild.setSystemOnChipModel(ThorModel.DUO.soc)
        assertTrue(Thor.isDuo())
        RootClient.shared.transport = RootTransport { cmd ->
            when {
                "cgroup.procs" in cmd -> "/sys/fs/cgroup/uid_10201/pid_9"
                "activity stack list" in cmd ->
                    "RootTask id=1 displayId=0|taskId=1: visible=true topActivity=ComponentInfo{com.example.game/com.example.game.Main}"
                else -> ""
            }.toByteArray()
        }
        shadowOf(app.packageManager).installPackage(
            PackageInfo().apply {
                packageName = "com.example.game"
                applicationInfo = ApplicationInfo().apply { packageName = "com.example.game"; uid = 10201; enabled = true }
            },
        )
        assertEquals("com.example.game", ProcessFreezer(app).foregroundPausableApp())
    }

    @After fun thor() {
        RootClient.shared.transport = BinderTransport
        Thor.builtFor = builtFor
        ShadowBuild.setModel("AYN Thor")
        ShadowBuild.setSystemOnChipModel(ThorModel.THOR.soc)
    }

    private fun leftAfterWaking(s: SleepSettings): Set<Item> {
        val record = CycleRecord(MemoryStore())
        val runner = SleepCycleRunner(app, record, DeviceControls(app, RootClient.shared), ProcessFreezer(app))
        runner.enterSleep(s)
        runner.restoreRecorded(isRecovery = false)
        return record.changes.keys
    }

    @Test fun anAppThatCannotBePausedIsNotOwed() =
        assertEquals(emptySet<Item>(), leftAfterWaking(SleepSettings(locationOff = false, pausedApps = setOf("com.example.game"))))

    @Test fun aGameThatCannotBePausedIsNotOwed() =
        assertEquals(emptySet<Item>(), leftAfterWaking(SleepSettings(locationOff = false, pauseGame = true)))
}
