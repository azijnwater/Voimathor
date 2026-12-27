package fi.voima.thor.core

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.R
import fi.voima.thor.dual.ShortcutActions
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.service.LongPressAction
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.service.resolveLongPressAction
import fi.voima.thor.sleep.Item
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** One thing has one name in Chinese, and two things don't share one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN")
class ChineseNamesTest {
    @Test fun androidsBatterySaverIsNotThePowerMode() {
        assertEquals("省电模式", Item.shown(listOf(Item.BATTERY_SAVER)))
        assertEquals("省电", str(R.string.battery_saver))
    }

    @Test fun holdingTheChargingTileNamesThePage() {
        val action = resolveLongPressAction(PanelTile.CHARGING_SEPARATION) as LongPressAction.OpenAppExtra
        assertEquals("充电", action.destinationName)
    }

    @Test fun aFailedHomeShortcutNamesTheHomeScreen() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).checkActivities(true)
        val runtime = PanelRuntime.get(app)
        val toast = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { runtime.toasts.first() } }
        ShortcutActions.run(app, ShortcutPick(ShortcutAction.HOME))
        assertEquals("无法打开主屏幕", toast.await())
    }

    @Test fun oneThingHasOneName() {
        fun names(text: Int, thing: Int) = assertTrue("${str(text)} / ${str(thing)}", str(thing) in str(text))
        names(R.string.next_power_mode, R.string.power_mode)
        names(R.string.power_and_lights, R.string.power_2)
        names(R.string.the_root_helper_is_not_running, R.string.power_2)
        names(R.string.waiting_for_notification_access_only, R.string.notification_access)
        names(R.string.turn_off_location, R.string.location)
    }
}
