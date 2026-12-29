package fi.voima.thor.power.facade

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.PowerManager
import android.view.Display
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Thor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** Off a Thor power is blocked, as on a Thor Lite, before setup and next to another power app. */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [PowerHostBlockedTest.ExternalDisplays::class])
class PowerHostBlockedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val host = PowerHost(context)
    private val sampler = PowerHost::class.java.getDeclaredField("sampler").apply { isAccessible = true }.get(host) as Sampler

    @Before fun blocked() = assertFalse(host.start())

    @After fun unplugDisplay() { ExternalDisplays.external = null }

    private fun sample(): PowerSample {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        return sampler.take()
    }

    private fun battery(level: Int, plugged: Int) = context.sendStickyBroadcast(
        Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, level)
            .putExtra(BatteryManager.EXTRA_SCALE, 100).putExtra(BatteryManager.EXTRA_PLUGGED, plugged),
    )

    @Test fun theBatteryAndTheChargerAreReadAgain() {
        battery(80, plugged = 0)
        assertEquals(80 to false, sample().let { it.batteryPercent to it.plugged })
        battery(81, plugged = BatteryManager.BATTERY_PLUGGED_USB)
        assertEquals(81 to true, sample().let { it.batteryPercent to it.plugged })
    }

    @Test fun dockingAndUndockingShow() {
        assertEquals(false, sample().docked)
        var id = 0
        while (id <= Thor.BOTTOM_DISPLAY) id = ShadowDisplayManager.addDisplay("w1920dp-h1080dp")
        ExternalDisplays.external = context.getSystemService(DisplayManager::class.java).getDisplay(id)
        assertEquals(true, sample().docked)
        ExternalDisplays.external = null
        assertEquals(false, sample().docked)
    }

    @Test fun theHeatStatusIsReadAgain() {
        val power = shadowOf(context.getSystemService(PowerManager::class.java))
        assertEquals(PowerManager.THERMAL_STATUS_NONE, sample().thermalStatus)
        power.setCurrentThermalStatus(PowerManager.THERMAL_STATUS_SEVERE)
        assertEquals(PowerManager.THERMAL_STATUS_SEVERE, sample().thermalStatus)
        power.setCurrentThermalStatus(PowerManager.THERMAL_STATUS_NONE)
        assertEquals(PowerManager.THERMAL_STATUS_NONE, sample().thermalStatus)
    }

    /** Robolectric's added displays never count as presentation displays. */
    @Implements(DisplayManager::class)
    class ExternalDisplays : ShadowDisplayManager() {
        @RealObject private lateinit var real: DisplayManager

        @Implementation
        fun getDisplays(category: String?): Array<Display> =
            if (category == DisplayManager.DISPLAY_CATEGORY_PRESENTATION) {
                listOfNotNull(external).toTypedArray()
            } else {
                Shadow.directlyOn(real, DisplayManager::class.java).getDisplays(category)
            }

        companion object {
            var external: Display? = null
        }
    }
}
