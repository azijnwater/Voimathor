package fi.voima.thor.power.charge

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ChargeLimiterTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val queue = ArrayDeque<() -> Unit>()
    private val writes = mutableListOf<Boolean>()
    private var directPower = false
    private var lidHolds = false
    private var stickyBattery: Intent? = null

    @Before fun resetPrefs() {
        context.getSharedPreferences(ChargeLimiter.FILE, Context.MODE_PRIVATE).edit().clear().commit()
        queue.clear()
        writes.clear()
        directPower = false
        lidHolds = false
        stickyBattery = null
    }

    private fun newLimiter(): ChargeLimiter = ChargeLimiter(
        app = context,
        enqueueWrite = { queue.addLast(it) },
        writeSeparation = { on ->
            directPower = on
            writes += on
        },
        showCap = {},
        clearVendor80 = {},
        readDirectPower = { directPower },
        isSeparationOn = { directPower },
        readBatterySticky = { stickyBattery },
        lidHoldsOff = { lidHolds },
        supported = true,
    )

    private fun batteryIntent(level: Int, plugged: Boolean): Intent = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
        putExtra(BatteryManager.EXTRA_SCALE, 100)
        putExtra(BatteryManager.EXTRA_LEVEL, level)
        putExtra(BatteryManager.EXTRA_PLUGGED, if (plugged) BatteryManager.BATTERY_PLUGGED_AC else 0)
    }.also { stickyBattery = it }

    private fun drainWrites() {
        while (queue.isNotEmpty()) queue.removeFirst().invoke()
    }

    @Test fun queuedEngageStillRunsWhenCapLowersFromP80ToP70At80Percent() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        assertEquals(1, queue.size)

        // Lowering cap to P70 while plugged at 80% keeps engaged=true; the queued ENGAGE must still run.
        limiter.setCap(ChargeCap.P70)
        drainWrites()
        assertTrue("Direct Power Supply must engage when cap is lowered and limit still applies", directPower)
        assertEquals(listOf(true), writes)
    }

    @Test fun queuedEngageIsSkippedWhenCapRaisesAboveResumeThreshold() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        assertEquals(1, queue.size)

        // Raising cap to P90 at 80% puts 80 <= 90-5, clearing engaged before the writer runs.
        limiter.setCap(ChargeCap.P90)
        drainWrites()
        assertFalse("Queued ENGAGE must be skipped once raising the cap disengages the limiter", directPower)
        assertEquals(emptyList<Boolean>(), writes)
    }

    @Test fun aHigherLimitChargesOnAtOnceAndStopsAgainAtTheNewOne() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 82, plugged = true))
        drainWrites()
        assertTrue(directPower)

        limiter.setCap(ChargeCap.P85)
        drainWrites()
        assertFalse("82 % is below the new limit", directPower)
        limiter.onBattery(batteryIntent(level = 84, plugged = true))
        drainWrites()
        assertFalse(directPower)
        limiter.onBattery(batteryIntent(level = 85, plugged = true))
        drainWrites()
        assertTrue(directPower)
        assertEquals(listOf(true, false, true), writes)
    }

    @Test fun aHigherLimitThatIsAlreadyReachedKeepsDirectPowerOn() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P70)
        limiter.onBattery(batteryIntent(level = 82, plugged = true))
        limiter.setCap(ChargeCap.P80)
        drainWrites()
        assertTrue(directPower)
        assertEquals(listOf(true), writes)
    }

    @Test fun directPowerTurnedOnByHandSurvivesTheLid() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        // Off by hand, unplugged, plugged in below the limit and on by hand.
        directPower = false
        limiter.onBattery(batteryIntent(level = 80, plugged = false))
        limiter.onBattery(batteryIntent(level = 60, plugged = true))
        directPower = true

        lidHolds = true
        directPower = false
        limiter.onBattery(batteryIntent(level = 61, plugged = true))
        lidHolds = false
        directPower = true
        limiter.onLidSeparationRestored()
        drainWrites()
        assertTrue("the player turned it on", directPower)
        assertEquals(listOf(true), writes)
    }

    @Test fun whatTheLimitTurnedOnIsReleasedWhenTheLidGivesItBackAfterUnplugging() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        lidHolds = true
        directPower = false
        limiter.onBattery(batteryIntent(level = 81, plugged = false))
        lidHolds = false
        directPower = true
        limiter.onLidSeparationRestored()
        drainWrites()
        assertFalse(directPower)
        assertEquals(listOf(true, false), writes)
    }

    @Test fun turningTheLimitOffForgetsTheLid() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        lidHolds = true
        directPower = false
        limiter.onBattery(batteryIntent(level = 80, plugged = false))
        lidHolds = false
        limiter.setCap(ChargeCap.OFF)
        directPower = true
        limiter.onLidSeparationRestored()
        drainWrites()
        assertTrue(directPower)
        assertEquals(listOf(true), writes)
    }

    @Test fun queuedEngageIsSkippedWhenUnpluggedBeforeWriterExecutes() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        assertEquals(1, queue.size)

        limiter.onBattery(batteryIntent(level = 80, plugged = false))
        drainWrites()
        assertFalse(directPower)
        assertEquals(emptyList<Boolean>(), writes)
    }

    @Test fun manualDirectPowerOnBeforeCapIsPreservedOnUnplugAndCapOff() {
        directPower = true
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 85, plugged = true))
        drainWrites()
        assertTrue(directPower)
        assertEquals(emptyList<Boolean>(), writes)

        limiter.onBattery(batteryIntent(level = 85, plugged = false))
        limiter.setCap(ChargeCap.OFF)
        drainWrites()
        assertTrue("Manual Direct Power Supply ON must not be turned off by limiter", directPower)
        assertEquals(emptyList<Boolean>(), writes)
    }

    @Test fun manualDirectPowerOffWhileEngagedIsPreservedWhenCapLowers() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        assertTrue(directPower)

        // Owner manually turns Direct Power Supply off while plugged at 80%.
        directPower = false
        limiter.setCap(ChargeCap.P70)
        drainWrites()
        assertFalse("Manual Direct Power Supply OFF must not be fought when cap lowers", directPower)
        assertEquals(listOf(true), writes)
    }

    @Test fun queuedReleaseStillRunsWhenSetCapChangesBeforeWriterExecutes() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        assertTrue(directPower)
        assertEquals(listOf(true), writes)

        // Drop below resume threshold -> queues RELEASE and clears state.engaged.
        limiter.onBattery(batteryIntent(level = 75, plugged = true))
        assertEquals(1, queue.size)

        // Changing cap before the async writer executes must NOT cancel the queued release.
        limiter.setCap(ChargeCap.P90)
        drainWrites()
        assertFalse("Direct Power Supply must not stay stuck on", directPower)
        assertEquals(listOf(true, false), writes)
    }

    @Test fun queuedReleaseStillRunsWhenCapTurnedOffBeforeWriterExecutes() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        assertTrue(directPower)

        // Unplugging queues RELEASE and clears state.engaged.
        limiter.onBattery(batteryIntent(level = 80, plugged = false))
        assertEquals(1, queue.size)

        // Turning cap off before the writer executes; release must still run without consulting real PanelRuntime.
        limiter.setCap(ChargeCap.OFF)
        drainWrites()
        assertFalse("Direct Power Supply must not stay stuck on", directPower)
        assertEquals(listOf(true, false), writes)
    }

    @Test fun queuedReleaseIsSkippedWhenSupersededByNewEngage() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        drainWrites()
        assertTrue(directPower)

        // Unplug queues RELEASE (not yet executed).
        limiter.onBattery(batteryIntent(level = 80, plugged = false))
        assertEquals(1, queue.size)

        // External switch drops directPower and charger reconnects at 80% -> queues ENGAGE.
        directPower = false
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        assertEquals(2, queue.size)

        drainWrites()
        assertTrue("Superseding ENGAGE must win over stale RELEASE", directPower)
        assertEquals(listOf(true, true), writes)
    }

    @Test fun queuedEngageIsSkippedWhenCapTurnedOffBeforeWriterExecutes() {
        val limiter = newLimiter()
        limiter.setCap(ChargeCap.P80)
        limiter.onBattery(batteryIntent(level = 80, plugged = true))
        assertEquals(1, queue.size)

        limiter.setCap(ChargeCap.OFF)
        drainWrites()
        assertFalse(directPower)
        assertEquals(emptyList<Boolean>(), writes)
    }
}
