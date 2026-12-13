package fi.voima.thor.sleep

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.RootExec
import fi.voima.thor.core.settings.VoimaSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Root as the Thor answers it for charging separation, which lives in `Settings.System`. */
private class SeparationShell(private val context: Context) : RootExec {
    override fun exec(command: String): Result<String?> {
        val resolver = context.contentResolver
        return when {
            command.startsWith("settings put system is_charging_separation ") -> {
                Settings.System.putInt(resolver, SEPARATION, command.substringAfterLast(' ').toInt())
                Result.success(null)
            }
            command == "settings get system is_charging_separation" -> Result.success(Settings.System.getInt(resolver, SEPARATION).toString())
            else -> Result.success(null)
        }
    }

    companion object {
        const val SEPARATION = "is_charging_separation"
    }
}

/** A Thor whose lid sensor can't be read (Force SELinux on), so the lid rules never start. */
@RunWith(RobolectricTestRunner::class)
class SleepHostNoLidTest {
    @get:Rule val tmp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var host: SleepHost

    @Before fun setUp() {
        shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        VoimaSettings.resetForTest()
        VoimaSettings.get(context).update { it.copy(onboardingDone = true) }
    }

    @After fun tearDown() {
        host.shutdown()
        VoimaSettings.resetForTest()
    }

    private fun drain() {
        shadowOf(Looper.getMainLooper()).idle()
        repeat(2) {
            val done = CountDownLatch(1)
            Handler(host.lidLooper).post { Handler(host.cycleLooper).post { done.countDown() } }
            assertTrue("sleep threads stuck", done.await(10, TimeUnit.SECONDS))
        }
    }

    @Test fun aSeparationEntryHeldByTheLastProcessIsGivenBackWhenTheLidCantRun() {
        // The previous process closed the lid and turned separation off, then died; the sensor is unreadable now.
        Settings.System.putInt(context.contentResolver, SeparationShell.SEPARATION, 0)
        PrefsCycleStore.open(context).save(
            CycleState(changes = mapOf(Item.CHARGING_SEPARATION to Change(Change.ON, Change.OFF)), separationHeld = true),
        )
        host = SleepHost(context, SeparationShell(context), InputDevices(tmp.newFolder("sys"), tmp.newFolder("dev").path))
        host.store.update { it.copy(enabled = true, lidCharge = true) }
        host.start()
        drain()

        assertEquals(1, Settings.System.getInt(context.contentResolver, SeparationShell.SEPARATION))
        assertEquals(CycleState(), host.record.state)
        assertTrue(host.pendingRestore().isEmpty())
    }
}
