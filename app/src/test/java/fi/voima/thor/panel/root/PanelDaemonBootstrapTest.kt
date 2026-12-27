package fi.voima.thor.panel.root

import android.Manifest
import android.app.AppOpsManager
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.RootClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelDaemonBootstrapTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val pkg = app.packageName

    @Before
    fun resetGrants() {
        ShadowSettings.setCanDrawOverlays(false)
        setWriteSettingsAllowed(false)
        setUsageStatsAllowed(false)
        setBatteryUnrestricted(false)
        Shadows.shadowOf(app).denyPermissions(*RUNTIME_PERMS)
    }

    private fun grantAll() {
        ShadowSettings.setCanDrawOverlays(true)
        setWriteSettingsAllowed(true)
        setUsageStatsAllowed(true)
        setBatteryUnrestricted(true)
        Shadows.shadowOf(app).grantPermissions(*RUNTIME_PERMS)
    }

    private fun setWriteSettingsAllowed(allowed: Boolean) {
        val ops = app.getSystemService(AppOpsManager::class.java)
        val mode = if (allowed) AppOpsManager.MODE_ALLOWED else AppOpsManager.MODE_ERRORED
        Shadows.shadowOf(ops).setMode(AppOpsManager.OPSTR_WRITE_SETTINGS, Process.myUid(), pkg, mode)
        assertEquals(allowed, Settings.System.canWrite(app))
    }

    private fun setUsageStatsAllowed(allowed: Boolean) {
        val ops = app.getSystemService(AppOpsManager::class.java)
        val mode = if (allowed) AppOpsManager.MODE_ALLOWED else AppOpsManager.MODE_DEFAULT
        Shadows.shadowOf(ops).setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), pkg, mode)
    }

    private fun setBatteryUnrestricted(unrestricted: Boolean) {
        val pm = app.getSystemService(PowerManager::class.java)
        Shadows.shadowOf(pm).setIgnoringBatteryOptimizations(pkg, unrestricted)
    }

    private fun recordingClient(
        context: Context = app,
        calls: MutableList<String>,
        fail: () -> Boolean = { false },
    ): PanelDaemonClient {
        val root = RootClient(transport = { command ->
            calls += command
            if (fail()) throw IllegalStateException("root unavailable")
            null
        })
        return PanelDaemonClient(context, root, connect = { null })
    }

    private fun statementsIn(calls: List<String>): List<String> =
        calls.flatMap { it.split("; ") }.filter { it.isNotBlank() }

    @Test
    fun skipsAllRootCallsWhenEveryGrantIsPresent() {
        grantAll()
        val calls = mutableListOf<String>()
        val client = recordingClient(calls = calls)

        client.bootstrapPermissionsOnce()
        assertEquals("expected 0 root calls when all grants are present, got: $calls", 0, calls.size)

        // Revoking a grant afterwards does not trigger another bootstrap in this process.
        setWriteSettingsAllowed(false)
        client.bootstrapPermissionsOnce()
        assertEquals(0, calls.size)
    }

    @Test
    fun grantsOnlyMissingWriteSettingsWhenOtherGrantsArePresent() {
        grantAll()
        setWriteSettingsAllowed(false)
        val calls = mutableListOf<String>()
        val client = recordingClient(calls = calls)

        client.bootstrapPermissionsOnce()

        assertEquals(1, calls.size)
        assertEquals(
            listOf(
                "appops set $pkg WRITE_SETTINGS allow",
                "appops set --uid $pkg WRITE_SETTINGS allow",
            ),
            statementsIn(calls),
        )
    }

    @Test
    fun grantsOnlyMissingGroupForEachIndividualPermission() {
        // Overlay only
        grantAll()
        ShadowSettings.setCanDrawOverlays(false)
        val overlayCalls = mutableListOf<String>()
        recordingClient(calls = overlayCalls).bootstrapPermissionsOnce()
        assertEquals(1, overlayCalls.size)
        assertEquals(
            listOf(
                "appops set $pkg SYSTEM_ALERT_WINDOW allow",
                "appops set --uid $pkg SYSTEM_ALERT_WINDOW allow",
            ),
            statementsIn(overlayCalls),
        )

        // Usage stats only
        grantAll()
        setUsageStatsAllowed(false)
        val usageCalls = mutableListOf<String>()
        recordingClient(calls = usageCalls).bootstrapPermissionsOnce()
        assertEquals(1, usageCalls.size)
        assertEquals(listOf("appops set $pkg GET_USAGE_STATS allow"), statementsIn(usageCalls))

        // Battery whitelist only
        grantAll()
        setBatteryUnrestricted(false)
        val batteryCalls = mutableListOf<String>()
        recordingClient(calls = batteryCalls).bootstrapPermissionsOnce()
        assertEquals(1, batteryCalls.size)
        assertEquals(listOf("dumpsys deviceidle whitelist +$pkg"), statementsIn(batteryCalls))

        // One runtime permission only
        grantAll()
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val permCalls = mutableListOf<String>()
        recordingClient(calls = permCalls).bootstrapPermissionsOnce()
        assertEquals(1, permCalls.size)
        assertEquals(listOf("pm grant $pkg ${Manifest.permission.POST_NOTIFICATIONS}"), statementsIn(permCalls))
    }

    @Test
    fun fallsBackToGrantingWhenSystemServicesThrowDuringDirectBoot() {
        grantAll()
        val directBootContext = object : ContextWrapper(app) {
            override fun getSystemService(name: String): Any? {
                if (name == Context.APP_OPS_SERVICE || name == Context.POWER_SERVICE) {
                    throw IllegalStateException("Service unavailable during Direct Boot")
                }
                return super.getSystemService(name)
            }
        }
        val calls = mutableListOf<String>()
        val client = recordingClient(context = directBootContext, calls = calls)

        client.bootstrapPermissionsOnce()

        assertEquals(1, calls.size)
        assertEquals(
            listOf(
                "appops set $pkg WRITE_SETTINGS allow",
                "appops set --uid $pkg WRITE_SETTINGS allow",
                "appops set $pkg GET_USAGE_STATS allow",
                "dumpsys deviceidle whitelist +$pkg",
            ),
            statementsIn(calls),
        )
    }

    @Test
    fun retriesBootstrapAfterRootFailure() {
        grantAll()
        setWriteSettingsAllowed(false)
        var shouldFail = true
        val calls = mutableListOf<String>()
        val client = recordingClient(calls = calls, fail = { shouldFail })

        client.bootstrapPermissionsOnce()
        assertEquals(1, calls.size)

        shouldFail = false
        client.bootstrapPermissionsOnce()
        assertEquals(2, calls.size)
        assertTrue(statementsIn(calls).all { "WRITE_SETTINGS" in it })

        // Succeeding once prevents further calls.
        client.bootstrapPermissionsOnce()
        assertEquals(2, calls.size)
    }

    private companion object {
        val RUNTIME_PERMS = arrayOf(
            Manifest.permission.WRITE_SECURE_SETTINGS,
            Manifest.permission.PACKAGE_USAGE_STATS,
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.BLUETOOTH_CONNECT,
        )
    }
}
