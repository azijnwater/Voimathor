package fi.voima.thor.sleep

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.RootExec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SessionAndControlsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test fun sessionStoreGuardsNonFiniteDoublesAndRoundTrips() {
        val prefs = ctx.getSharedPreferences("test_sessions", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val store = PrefsSessionStore(prefs)
        val s = SleepSession(
            startedAt = 1_700_000_000_000L,
            endedAt = 1_700_014_400_000L,
            startPercent = 80,
            endPercent = 78,
            durationMs = 4 * SleepSession.HOUR_MS,
            charged = false,
            falseWakes = 1,
            deepSleepMs = 3 * SleepSession.HOUR_MS,
            drainMah = 120.5,
            preciseDrainPercent = 2.0,
            wokenBy = WokenBy(WakeCause.LID),
        )
        store.saveHistory(listOf(s))
        val loaded = store.loadHistory()
        assertEquals(1, loaded.size)
        assertEquals(s.startedAt, loaded[0].startedAt)
        assertEquals(WakeCause.LID, loaded[0].wokenBy?.cause)
        assertEquals(120.5, loaded[0].drainMah!!, 0.001)

        val parsed = PrefsSessionStore.parseHistory(
            """[{"startedAt":100,"endedAt":200,"startPercent":50,"endPercent":49,"durationMs":100,"chargedDuringSleep":false,"falseWakeCount":0,"drainMah":"NaN"}]""",
        )
        assertEquals(1, parsed.size)
        assertNull(parsed[0].drainMah)
    }

    @Test fun analyticsCountsOnlyUnchargedThreeHourSessionsInLastSevenDays() {
        val now = 1_700_100_000_000L
        val h = SleepSession.HOUR_MS
        val sessions = listOf(
            SleepSession(now - 5 * h, now - h, 80, 78, 4 * h, false, 0, deepSleepMs = 3 * h, drainMah = 100.0, preciseDrainPercent = 2.0),
            SleepSession(now - 24 * h, now - 18 * h, 90, 84, 6 * h, false, 0, deepSleepMs = 5 * h, drainMah = 300.0, preciseDrainPercent = 6.0),
            SleepSession(now - 30 * h, now - 25 * h, 40, 95, 5 * h, true, 0),
            SleepSession(now - 40 * h, now - 39 * h, 50, 48, 1 * h, false, 0),
            SleepSession(now - 200 * h, now - 195 * h, 70, 65, 5 * h, false, 0),
        )
        val snap = BatterySnapshot(percent = 80, plugged = false, chargeUah = 4_800_000L, fullUah = 6_000_000L, designUah = 6_000_000L)
        val view = SessionAnalytics.buildView(snap, sessions, now)
        val avg = view.averages
        assertNotNull(avg)
        assertEquals(2, avg!!.sessions)
        assertEquals(0.8, avg.drainPerHour, 0.01)
        assertEquals(0.5, avg.bestPerHour, 0.01)
        assertEquals(1.0, avg.worstPerHour, 0.01)
        assertEquals(80.0, avg.deepSleepPercent!!, 0.01)
        assertEquals(100.0, avg.hoursFromNow!!, 1.0)
    }

    @Test fun finishSessionSkipsClockDriftAndMarksShortOrCharged() {
        val snap1 = BatterySnapshot(80, false, 4_800_000L, 6_000_000L, 6_000_000L)
        val snap2 = BatterySnapshot(79, false, 4_740_000L, 6_000_000L, 6_000_000L)
        assertNull(
            SessionAnalytics.finishSession(
                startedWallMs = 1_000_000L,
                endedWallMs = 1_000_000L + 600_000L,
                startedElapsedMs = 10_000L,
                endedElapsedMs = 20_000L,
                startedUptimeMs = 10_000L,
                endedUptimeMs = 12_000L,
                startSnapshot = snap1,
                endSnapshot = snap2,
                charged = false,
                falseWakes = 0,
                wokenBy = WokenBy(WakeCause.POWER_BUTTON),
            ),
        )
        val s = SessionAnalytics.finishSession(
            startedWallMs = 1_000_000L,
            endedWallMs = 2_800_000L,
            startedElapsedMs = 10_000L,
            endedElapsedMs = 1_810_000L,
            startedUptimeMs = 10_000L,
            endedUptimeMs = 110_000L,
            startSnapshot = snap1,
            endSnapshot = snap2,
            charged = false,
            falseWakes = 0,
            wokenBy = WokenBy(WakeCause.LID),
        )
        assertNotNull(s)
        assertNotNull(s!!.notCountedReason)
        assertEquals(60.0, s.drainMah!!, 0.01)
    }

    @Test fun wakeClassifierPrefersLidEvenWhenButtonFollows() {
        val by = WakeClassifier.classify(
            lidOpenedRecently = true,
            chargerPluggedNow = false,
            wasPluggedAtSleep = false,
            dumpsysPowerOutput = "mLastWakeReason=WAKE_REASON_POWER_BUTTON",
        )
        assertEquals(WakeCause.LID, by?.cause)
        val byBtn = WakeClassifier.classify(
            lidOpenedRecently = false,
            chargerPluggedNow = false,
            wasPluggedAtSleep = false,
            dumpsysPowerOutput = "mLastWakeReason=WAKE_REASON_POWER_BUTTON",
        )
        assertEquals(WakeCause.POWER_BUTTON, byBtn?.cause)
    }

    @Test fun batterySaverConstantsPreserveCustomKeysAndClearStickyOnDisable() {
        assertEquals(
            "gps_mode=2,enable_night_mode=false",
            DeviceControls.mergeBatterySaverConstants("gps_mode=2,enable_night_mode=true"),
        )
        assertEquals("enable_night_mode=false", DeviceControls.mergeBatterySaverConstants(null))

        val cmds = mutableListOf<String>()
        val controls = DeviceControls(ctx, RootExec { cmd -> cmds += cmd; Result.success("") })
        controls.disableBatterySaver("gps_mode=2")
        assertTrue(cmds.any { "low_power '0'" in it })
        assertTrue(cmds.any { "low_power_sticky '0'" in it })
        assertTrue(cmds.any { "battery_saver_constants 'gps_mode=2'" in it })
        assertTrue("all commands under PServerBinder limit", cmds.all { it.length < 256 })
    }

    @Test fun dozeCancelsBgDexoptAndRetriesForceIdleOnce() {
        val cmds = mutableListOf<String>()
        var forceAttempts = 0
        val controls = DeviceControls(
            ctx,
            RootExec { cmd ->
                cmds += cmd
                when {
                    cmd == "dumpsys deviceidle force-idle deep" -> {
                        forceAttempts++
                        if (forceAttempts == 1) Result.success("Unable to go deep idle")
                        else Result.success("Now forced in to deep idle mode")
                    }
                    else -> Result.success("")
                }
            },
        )
        controls.holdDozeWindows()
        assertTrue(cmds.any { "bg-dexopt-job --cancel" in it })
        // Android 13 reads this from device_config and no longer from the device_idle_constants setting.
        assertTrue("device_config put device_idle idle_to 86400000" in cmds)

        assertTrue(controls.forceDeepDoze())
        assertEquals(2, forceAttempts)
        assertTrue(cmds.any { it == "dumpsys deviceidle step deep" })
        assertTrue("all commands under PServerBinder limit", cmds.all { it.length < 256 })
    }

    @Test fun deepDozeThatAndroidRefusesIsNotCalledOn() {
        val controls = DeviceControls(ctx, RootExec { Result.success("Unable to go deep idle; not enabled") })
        assertFalse(controls.forceDeepDoze())
    }

    @Test fun wirelessDebuggingChecksAbx2XmlUnderPServerBinderLimit() {
        val cmds = mutableListOf<String>()
        val controls = DeviceControls(
            ctx,
            RootExec { cmd ->
                cmds += cmd
                when {
                    "cmd wifi status" in cmd -> Result.success("BSSID: aa:bb:cc:dd:ee:ff")
                    "abx2xml" in cmd -> Result.success("<wifi-bssid bssid=\"AA:BB:CC:DD:EE:FF\" />")
                    else -> Result.success("")
                }
            },
        )
        assertEquals("aa:bb:cc:dd:ee:ff", controls.currentWifiBssid())
        assertTrue(controls.readAdbTempKeysXml()?.contains("AA:BB:CC:DD:EE:FF") == true)
        assertTrue("every command fits PServerBinder", cmds.all { it.length < 256 })
    }

    @Test fun processFreezerFindsZeroByteCgroupProcsAndSafetyThawsOnFailure() {
        val cmds = mutableListOf<String>()
        val freezer = ProcessFreezer(
            ctx,
            RootExec { cmd ->
                cmds += cmd
                when {
                    "cgroup.procs" in cmd -> Result.success("/sys/fs/cgroup/uid_10199/pid_4321")
                    "echo 1 >" in cmd -> Result.failure(IllegalStateException("write failed"))
                    else -> Result.success("")
                }
            },
        )
        assertTrue(freezer.hasLiveProcesses(10199))
        assertFalse(freezer.freezeUid(10199))
        assertTrue(freezer.thawToken("com.example.game:10199"))
        assertTrue("cgroup check reads content for 0-byte kernel files", cmds.any { "cat " in it && "cgroup.procs" in it })
        assertTrue("all commands under PServerBinder limit", cmds.all { it.length < 256 })
    }

    @Test fun inputDevicesDiscoverLidAndPowerButtonByCapabilityAndName() {
        val dir = tmp.newFolder("input")
        File(dir, "event3/device/capabilities").apply { mkdirs(); File(this, "sw").writeText("1") }
        File(dir, "event3/device/name").writeText("hall_switch")
        File(dir, "event1/device/capabilities").apply { mkdirs(); File(this, "key").writeText("10000000000000 0") }
        File(dir, "event1/device/name").writeText("pmic_pwrkey")

        val devices = InputDevices(dir)
        val lid = devices.lid()
        assertEquals("/dev/input/event3", lid?.path)
        assertEquals(InputDevices.FoundBy.CAPABILITY, lid?.foundBy)
        val pwr = devices.powerButton()
        assertEquals("/dev/input/event1", pwr?.path)
        assertEquals(InputDevices.FoundBy.CAPABILITY, pwr?.foundBy)
    }
}
