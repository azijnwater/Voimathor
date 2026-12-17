package fi.voima.thor.ui.power

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.service.quicksettings.TileService
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.power.device.FakeThor
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.Limits
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.engine.Tables
import fi.voima.thor.power.facade.Blocked
import fi.voima.thor.power.facade.PowerTileService
import fi.voima.thor.power.store.FanPoint
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.GameMode
import fi.voima.thor.power.store.GameSettings
import fi.voima.thor.power.store.PowerSettings
import fi.voima.thor.power.store.ShortcutButtons
import fi.voima.thor.ui.setup.modeLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the Power pages, the wizard and the tile entry show and keep, from the facade's values. */
class PowerPagesLogicTest {
    private val tables = Tables.read(FakeThor.fs())

    @Test fun wizardShowsTheBigCoreAndGpuLimitEachModeSets() {
        assertEquals("1804 MHz" to "348 MHz", modeLimits(PowerMode.BATTERY_SAVER, Limits(), tables))
        assertEquals("3187 MHz" to "719 MHz", modeLimits(PowerMode.MAX, Limits(), tables))
        assertEquals("2419 MHz" to "492 MHz", modeLimits(PowerMode.CUSTOM, Limits(mapOf(7 to 2419200), 492000), tables))
        assertEquals("-" to "-", modeLimits(PowerMode.MAX, Limits(), null))
    }

    @Test fun curvePointsStayBetweenTheirNeighboursAndInRange() {
        val c = listOf(FanPoint(30, 40), FanPoint(50, 50), FanPoint(80, 80), FanPoint(90, 100))
        assertEquals(FanPoint(31, 50), FanCurveEdit.move(c, 1, 29, 50)[1])
        assertEquals(FanPoint(20, 20), FanCurveEdit.move(c, 0, 10, 10)[0])
        assertEquals(FanPoint(95, 100), FanCurveEdit.move(c, 3, 99, 120)[3])
        assertEquals(FanPoint(89, 80), FanCurveEdit.move(c, 2, 95, 80)[2])
    }

    @Test fun pointsAreAddedInTheWidestGapInsertedByTapAndNeverPastTheLimits() {
        val base = listOf(FanPoint(30, 40), FanPoint(50, 50), FanPoint(80, 80), FanPoint(90, 100))
        val added = FanCurveEdit.add(base)
        assertEquals(listOf(FanPoint(30, 40), FanPoint(50, 50), FanPoint(65, 65), FanPoint(80, 80), FanPoint(90, 100)), added)
        val (inserted, idx) = FanCurveEdit.insertAt(base, 64, 62)
        assertEquals(2, idx)
        assertEquals(FanPoint(64, 60), inserted[idx])
        // Too close to an existing point -> rejected
        val (rejected, badIdx) = FanCurveEdit.insertAt(base, 51, 55)
        assertEquals(-1, badIdx)
        assertEquals(base, rejected)
        val full = (0 until PowerSettings.CURVE_MAX_POINTS).map { FanPoint(20 + it * 10, 20 + it * 10) }
        assertEquals(full, FanCurveEdit.add(full))
        val two = listOf(FanPoint(30, 40), FanPoint(90, 100))
        assertEquals(two, FanCurveEdit.remove(two, 0))
        assertEquals(listOf(FanPoint(30, 40), FanPoint(80, 80), FanPoint(90, 100)), FanCurveEdit.remove(base, 1))
    }

    @Test fun gamesWithTheirOwnSettingsSayWhatTheyUse() {
        val s = PowerSettings(frameShare = FrameShare.HALF)
        assertEquals("Auto Half (60) · Fan Performance", gameSummary(GameSettings("p", mode = GameMode.Of(PowerMode.AUTO), fan = FanMode.PERFORMANCE), s, 120))
        assertEquals("Auto Match (60)", gameSummary(GameSettings("p", mode = GameMode.Of(PowerMode.AUTO), share = FrameShare.MATCH), s, 60))
        assertEquals("Max", gameSummary(GameSettings("p", mode = GameMode.Of(PowerMode.MAX)), s, 120))
        assertEquals("Stock", gameSummary(GameSettings("p", mode = GameMode.Stock), s, 120))
        assertEquals("Overlay hidden", gameSummary(GameSettings("p", overlay = false), s, 120))
        assertEquals("Default", gameModeName(null, s))
        assertEquals("Stock (don't tune)", gameModeName(GameMode.Stock, s))
        assertEquals("Saved profile", gameModeName(GameMode.Setup("gone"), s))
    }

    @Test fun thePageSaysWhyPowerCantRunExceptWhileSetupIsOpen() {
        assertNull(blockedLine(null))
        assertNull(blockedLine(Blocked.SETUP))
        assertEquals("Another power app is installed. Uninstall it to use these controls.", blockedLine(Blocked.STANDALONE))
        assertTrue(blockedLine(Blocked.NOT_THOR)!!.contains("AYN Thor only"))
    }

    @Test fun clustersAndSetupsReadAsSmallMidBig() {
        assertEquals(listOf("Small cores", "Mid cores", "Big cores"), tables.policies.map { clusterName(it, tables.policies) })
        assertEquals("Small 1401 MHz · Mid 2803 MHz · Big 3187 MHz · GPU 719 MHz", limitsPreview(Limits(mapOf(0 to 1_500_000)), tables))
    }

    @Test fun shortcutReadsAsButtonNames() {
        assertEquals("Select + Start", ShortcutButtons.label(listOf(314, 315)))
        assertEquals("L1 + R1 + Back", ShortcutButtons.label(listOf(310, 311, 158)))
        assertEquals("None", ShortcutButtons.label(emptyList()))
    }
}

/** The manifest's Quick Settings tile: off until power enables it after setup, and its long press opens the app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PowerTileManifestTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test fun tileServiceShipsDisabledAndBoundBySystemUiOnly() {
        val info = ctx.packageManager.getServiceInfo(ComponentName(ctx, PowerTileService::class.java), PackageManager.MATCH_DISABLED_COMPONENTS)
        assertFalse(info.enabled)
        assertEquals(android.Manifest.permission.BIND_QUICK_SETTINGS_TILE, info.permission)
    }

    @Test fun longPressOpensMainActivity() {
        val hits = ctx.packageManager.queryIntentActivities(Intent(TileService.ACTION_QS_TILE_PREFERENCES).setPackage(ctx.packageName), 0)
        assertEquals(listOf("fi.voima.thor.ui.MainActivity"), hits.map { it.activityInfo.name })
    }
}
