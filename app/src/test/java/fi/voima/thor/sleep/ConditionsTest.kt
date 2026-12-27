package fi.voima.thor.sleep

import android.content.Intent
import android.os.BatteryManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ConditionsTest {
    private fun failures(s: SleepSettings, battery: BatteryReading = BatteryReading(50, false), minute: Int = 0) =
        SleepConditions({ s }, { battery }, { minute }).failures()

    @Test fun conditionsThatAreOffAlwaysPass() {
        assertEquals(emptyList<String>(), failures(SleepSettings(), BatteryReading(null, true), 12 * 60))
    }

    @Test fun batteryBelowPassesUnderTheLevelAndFailsAtOrOverItOrUnread() {
        val s = SleepSettings(batteryCondition = true, batteryBelow = 30)
        assertEquals(emptyList<String>(), failures(s, BatteryReading(29, false)))
        assertEquals(listOf("Battery is 30% (needs below 30%)"), failures(s, BatteryReading(30, false)))
        assertEquals(listOf("Battery is 64% (needs below 30%)"), failures(s, BatteryReading(64, false)))
        assertEquals(listOf("Battery level unknown (needs below 30%)"), failures(s, BatteryReading(null, false)))
    }

    @Test fun notChargingFailsWhileCharging() {
        val s = SleepSettings(notChargingOnly = true)
        assertEquals(emptyList<String>(), failures(s, BatteryReading(50, false)))
        assertEquals(listOf("Charging"), failures(s, BatteryReading(50, true)))
    }

    @Test fun timeWindowFailsOutsideIt() {
        val s = SleepSettings(timeCondition = true, fromMinute = 23 * 60, untilMinute = 7 * 60)
        assertEquals(emptyList<String>(), failures(s, minute = 2 * 60))
        assertEquals(listOf("Outside 23:00 to 07:00"), failures(s, minute = 12 * 60))
        val day = SleepSettings(timeCondition = true, fromMinute = 9 * 60 + 15, untilMinute = 17 * 60 + 45)
        assertEquals(listOf("Outside 09:15 to 17:45"), failures(day, minute = 8 * 60))
    }

    @Test fun everyFailedConditionIsNamed() {
        val s = SleepSettings(batteryCondition = true, notChargingOnly = true, timeCondition = true, fromMinute = 60, untilMinute = 120)
        assertEquals(
            listOf("Battery is 80% (needs below 30%)", "Charging", "Outside 01:00 to 02:00"),
            failures(s, BatteryReading(80, true), 0),
        )
    }

    /** The reasons go into the log, which is kept in English. */
    @Test @Config(qualifiers = "zh-rCN") fun theReasonsAreEnglishInEveryLanguage() {
        val s = SleepSettings(batteryCondition = true, notChargingOnly = true, timeCondition = true, fromMinute = 60, untilMinute = 120)
        assertEquals(
            listOf("Battery is 80% (needs below 30%)", "Charging", "Outside 01:00 to 02:00"),
            failures(s, BatteryReading(80, true), 0),
        )
        assertEquals("Battery level unknown (needs below 30%)", failures(s, BatteryReading(null, false), 0).first())
    }

    @Test fun windowIncludesFromAndExcludesUntil() {
        assertTrue(SleepConditions.inWindow(9 * 60, 9 * 60, 17 * 60))
        assertTrue(SleepConditions.inWindow(17 * 60 - 1, 9 * 60, 17 * 60))
        assertFalse(SleepConditions.inWindow(17 * 60, 9 * 60, 17 * 60))
        assertFalse(SleepConditions.inWindow(9 * 60 - 1, 9 * 60, 17 * 60))
    }

    @Test fun windowWrapsPastMidnight() {
        val from = 23 * 60
        val until = 7 * 60
        assertTrue(SleepConditions.inWindow(23 * 60, from, until))
        assertTrue(SleepConditions.inWindow(0, from, until))
        assertTrue(SleepConditions.inWindow(7 * 60 - 1, from, until))
        assertFalse(SleepConditions.inWindow(7 * 60, from, until))
        assertFalse(SleepConditions.inWindow(23 * 60 - 1, from, until))
    }

    @Test fun fromEqualToUntilIsTheWholeDay() {
        for (minute in listOf(0, 8 * 60, 8 * 60 - 1, 23 * 60 + 59)) assertTrue(SleepConditions.inWindow(minute, 8 * 60, 8 * 60))
    }
}

@RunWith(RobolectricTestRunner::class)
class BatteryReadingTest {
    private fun intent(level: Int, scale: Int, plugged: Int, status: Int) = Intent(Intent.ACTION_BATTERY_CHANGED)
        .putExtra(BatteryManager.EXTRA_LEVEL, level)
        .putExtra(BatteryManager.EXTRA_SCALE, scale)
        .putExtra(BatteryManager.EXTRA_PLUGGED, plugged)
        .putExtra(BatteryManager.EXTRA_STATUS, status)

    @Test fun readsPercentAndCharging() {
        val discharging = BatteryManager.BATTERY_STATUS_DISCHARGING
        assertEquals(BatteryReading(64, false), BatteryReading.from(intent(64, 100, 0, discharging)))
        assertEquals(BatteryReading(50, false), BatteryReading.from(intent(100, 200, 0, discharging)))
        assertEquals(BatteryReading(50, true), BatteryReading.from(intent(50, 100, BatteryManager.BATTERY_PLUGGED_USB, discharging)))
        assertEquals(BatteryReading(100, true), BatteryReading.from(intent(100, 100, 0, BatteryManager.BATTERY_STATUS_FULL)))
        assertEquals(BatteryReading(40, true), BatteryReading.from(intent(40, 100, 0, BatteryManager.BATTERY_STATUS_CHARGING)))
        assertEquals(BatteryReading(null, false), BatteryReading.from(intent(-1, 100, 0, discharging)))
        assertEquals(BatteryReading(null, false), BatteryReading.from(null))
    }

    @Test fun aFailedCheckSaysWhenItCouldPass() {
        val night = SleepSettings(timeCondition = true, fromMinute = 23 * 60, untilMinute = 7 * 60)
        fun wait(s: SleepSettings, percent: Int?, charging: Boolean, minute: Int) =
            SleepConditions({ s }, { BatteryReading(percent, charging) }, { minute }).recheckInMs()
        assertEquals("at 22:30, until 23:00", 30 * 60_000L, wait(night, 50, false, 22 * 60 + 30))
        assertEquals("at 07:00, until 23:00", 16 * 3_600_000L, wait(night, 50, false, 7 * 60))
        assertEquals(null, wait(night, 50, false, 0))
        assertEquals("unplugging is an event", null, wait(night.copy(notChargingOnly = true), 50, true, 22 * 60))
        val low = SleepSettings(batteryCondition = true, batteryBelow = 30)
        assertEquals(SleepConditions.BATTERY_RECHECK_MS, wait(low, 40, false, 0))
        assertEquals(null, wait(low, 29, false, 0))
    }
}
