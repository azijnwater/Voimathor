package fi.voima.thor.core

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class ConflictsTest {
    @Test
    fun powerAndPanelDetectMultiplePackagesWithoutDuplicates() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = shadowOf(ctx.packageManager)

        assertTrue(Conflict.POWER.pkgs.size >= 2)
        assertTrue(Conflict.PANEL.pkgs.size >= 3)
        assertFalse(Conflict.POWER.installed(ctx))
        assertFalse(Conflict.PANEL.installed(ctx))

        // Install every package for only POWER or PANEL; each subsystem must be reported once.
        for (pkg in Conflict.POWER.pkgs + Conflict.PANEL.pkgs - Conflict.SLEEP.pkgs) {
            shadowPm.installPackage(
                PackageInfo().apply {
                    packageName = pkg
                    applicationInfo = ApplicationInfo().apply {
                        packageName = pkg
                        enabled = true
                    }
                },
            )
        }

        assertTrue(Conflict.POWER.installed(ctx))
        assertTrue(Conflict.PANEL.installed(ctx))
        assertFalse(Conflict.SLEEP.installed(ctx))
        assertEquals(listOf(Conflict.POWER, Conflict.PANEL), Conflict.installed(ctx))
    }

    @Test
    fun secondaryPackageAloneTriggersConflict() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = shadowOf(ctx.packageManager)

        val secondaryPower = Conflict.POWER.pkgs.drop(1).first()
        shadowPm.installPackage(
            PackageInfo().apply {
                packageName = secondaryPower
                applicationInfo = ApplicationInfo().apply {
                    packageName = secondaryPower
                    enabled = true
                }
            },
        )

        assertTrue(Conflict.POWER.installed(ctx))
        assertEquals(listOf(Conflict.POWER), Conflict.installed(ctx))
    }

    @Test fun thorTunerIsBothAPowerAndASleepApp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val tuner = Conflict.POWER.pkgs.intersect(Conflict.SLEEP.pkgs).single()
        val info = ApplicationInfo().apply { packageName = tuner; enabled = true }
        shadowOf(ctx.packageManager).installPackage(PackageInfo().apply { packageName = tuner; applicationInfo = info })
        assertEquals(listOf(Conflict.POWER, Conflict.SLEEP), Conflict.installed(ctx))
        assertEquals(listOf("$tuner (another power app, another sleep app)"), ReportedApps.installed(ctx))
    }

    @Test fun everySleepAppCounts() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        for (pkg in Conflict.SLEEP.pkgs) {
            val info = ApplicationInfo().apply { packageName = pkg; enabled = true }
            shadowOf(ctx.packageManager).installPackage(PackageInfo().apply { packageName = pkg; applicationInfo = info })
            assertTrue(pkg, Conflict.SLEEP.installed(ctx))
            shadowOf(ctx.packageManager).removePackage(pkg)
        }
    }

    @Test fun commandPanelWarnsOnPanelAndThorGuardOnlyReports() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = shadowOf(ctx.packageManager)
        for (pkg in listOf("jr.brian.commandpannel", "com.thorguard.app")) {
            shadowPm.installPackage(
                PackageInfo().apply {
                    packageName = pkg
                    applicationInfo = ApplicationInfo().apply { packageName = pkg; enabled = true }
                },
            )
        }
        assertEquals(listOf(Conflict.PANEL), Conflict.installed(ctx))
        val reported = ReportedApps.installed(ctx)
        assertTrue(reported.any { it.startsWith("jr.brian.commandpannel (") })
        assertTrue(reported.any { it == "com.thorguard.app (memory, clocks, sound)" })
    }
}
