package fi.voima.thor.power.facade

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Thor
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.device.PowerPlans
import fi.voima.thor.power.store.FrameShare
import fi.voima.thor.power.store.PowerStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDisplay
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter.from

@RunWith(RobolectricTestRunner::class)
class ScreenRateTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    // The clock stands still, so only an announced change can end the cache.
    private val rate = ScreenRate(context) { 1_000L }

    private lateinit var core: PowerCore

    @Before fun start() {
        ShadowDisplayManager.setSupportedModes(Thor.TOP_DISPLAY, mode(1, 60f), mode(2, 120f))
        setRate("60.0")
        core = PowerCore(
            PowerStore(context.getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE)), FakeEngine(),
            object : PowerEnv {
                override fun blocked(): Blocked? = null
                override fun grants() = Grants()
                override fun screenHz() = rate.hz()
                override fun screenOn() = true
            },
            MutableStateFlow(HelperStatus.Stopped), MutableStateFlow(null), MutableStateFlow(null), MutableStateFlow(null),
            MutableStateFlow(PowerSample()), CoroutineScope(Dispatchers.Unconfined),
        )
        rate.watch(Handler(Looper.getMainLooper()), core::onScreenChanged)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun setRate(hz: String) {
        Settings.System.putString(context.contentResolver, PowerPlans.REFRESH_MIN, hz)
        Settings.System.putString(context.contentResolver, PowerPlans.REFRESH_PEAK, hz)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun offers() = core.state.value.offers.map { it.share }

    @Test fun aSwitchOfTheScreensRateChangesTheTargetsByItself() {
        assertEquals(60, core.state.value.screenHz)
        assertEquals(setOf(FrameShare.HALF, FrameShare.QUARTER), offers().toSet())

        setRate("120.0")
        assertEquals(120, core.state.value.screenHz)
        assertEquals(4, offers().size)

        setRate("60.0")
        assertEquals(60, core.state.value.screenHz)
        assertEquals(60, core.state.value.frameTarget.screenHz)
    }

    @Test fun aChangeOfTheDisplayAloneCountsToo() {
        // Without both settings the display's own rate decides.
        Settings.System.putString(context.contentResolver, PowerPlans.REFRESH_MIN, null)
        display { it.setRefreshRate(60f) }
        assertEquals(60, core.state.value.screenHz)
        display { it.setRefreshRate(120f) }
        assertEquals(120, core.state.value.screenHz)
    }

    private fun display(change: (ShadowDisplay) -> Unit) {
        change(shadowOf(context.getSystemService(DisplayManager::class.java).getDisplay(Thor.TOP_DISPLAY)))
        // Robolectric announces only a change of size, so the size changes back and forth with the rate.
        wide = !wide
        ShadowDisplayManager.changeDisplay(Thor.TOP_DISPLAY, if (wide) "w900dp-h420dp" else "w832dp-h420dp")
        shadowOf(Looper.getMainLooper()).idle()
    }

    private var wide = false

    private fun mode(id: Int, hz: Float): Display.Mode = ReflectionHelpers.callConstructor(
        Display.Mode::class.java,
        from(Int::class.javaPrimitiveType, id), from(Int::class.javaPrimitiveType, 1920),
        from(Int::class.javaPrimitiveType, 1080), from(Float::class.javaPrimitiveType, hz),
    )
}
