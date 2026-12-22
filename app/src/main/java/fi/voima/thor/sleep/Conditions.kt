package fi.voima.thor.sleep

import fi.voima.thor.R
import fi.voima.thor.core.str
import fi.voima.thor.ui.percent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import java.time.LocalTime

/** The battery as the conditions see it. [percent] is null when it can't be read. */
data class BatteryReading(val percent: Int?, val charging: Boolean) {
    companion object {
        /** From the sticky `ACTION_BATTERY_CHANGED`: power connected, or status charging or full, counts as charging. */
        fun from(intent: Intent?): BatteryReading {
            if (intent == null) return BatteryReading(null, false)
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            return BatteryReading(
                percent = if (level >= 0 && scale > 0) level * 100 / scale else null,
                charging = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0 ||
                    status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL,
            )
        }

        fun read(context: Context): BatteryReading =
            from(context.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)))
    }
}

/** Every enabled condition must hold for sleep to run. Checked once, when the delay ends. */
class SleepConditions(
    private val settings: () -> SleepSettings,
    private val battery: () -> BatteryReading,
    private val minuteOfDay: () -> Int = { LocalTime.now().let { it.hour * 60 + it.minute } },
) {
    /** Why sleep must not run now, one reason per failed condition. Empty means go. */
    fun failures(): List<String> {
        val s = settings()
        val reading by lazy(battery)
        return buildList {
            if (s.batteryCondition) {
                val p = reading.percent
                if (p == null) add(str(R.string.battery_level_unknown_needs_below_x, percent(s.batteryBelow)))
                else if (p >= s.batteryBelow) add(str(R.string.battery_is_x_needs_below_x, percent(p), percent(s.batteryBelow)))
            }
            if (s.notChargingOnly && reading.charging) add(str(R.string.charging))
            if (s.timeCondition && !inWindow(minuteOfDay(), s.fromMinute, s.untilMinute)) {
                add(str(R.string.outside_x_to_x, clock(s.fromMinute), clock(s.untilMinute)))
            }
        }
    }

    companion object {
        /** From is inclusive, Until exclusive. From after Until wraps past midnight; From equal to Until is all day. */
        fun inWindow(minute: Int, from: Int, until: Int): Boolean = when {
            from == until -> true
            from < until -> minute in from until until
            else -> minute >= from || minute < until
        }

        private fun clock(minute: Int) = "%02d:%02d".format(minute / 60, minute % 60)
    }
}
