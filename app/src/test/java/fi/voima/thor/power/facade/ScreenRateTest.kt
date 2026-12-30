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
import fi.voima.thor.power.auto.MainDisplay
import fi.voima.thor.power.auto.RefreshReader
import fi.voima.thor.power.device.PowerPlans
import fi.voima.thor.power.device.RefreshRates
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
        ShadowDisplayManager.setSupportedModes(Thor.TOP_DISPLAY, mode(0, 60f), mode(1, 120f))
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

    @Test fun unwatchedCacheStillExpiresAfterThreeSeconds() {
        var clock = 1_000L
        var refreshReads = 0
        var currentHzReads = 0
        val displays = context.getSystemService(DisplayManager::class.java)
        val unwatched = ScreenRate(
            context,
            now = { clock },
            settingsReader = RefreshReader {
                refreshReads++
                RefreshRates(
                    Settings.System.getString(context.contentResolver, PowerPlans.REFRESH_PEAK),
                    Settings.System.getString(context.contentResolver, PowerPlans.REFRESH_MIN),
                )
            },
            mainDisplay = object : MainDisplay {
                override fun modesHz() = displays.getDisplay(Thor.TOP_DISPLAY)?.supportedModes?.map { it.refreshRate }.orEmpty()
                override fun currentHz(): Float? {
                    currentHzReads++
                    return displays.getDisplay(Thor.TOP_DISPLAY)?.refreshRate
                }
            },
        )

        setRate("120.0")
        assertEquals(120, unwatched.hz())
        assertEquals(1, refreshReads)
        assertEquals(1, currentHzReads)

        // Before 3_000 ms, the unwatched cache stays warm even if settings change underneath.
        setRate("60.0")
        clock = 3_999L
        assertEquals(120, unwatched.hz())
        assertEquals(1, refreshReads)
        assertEquals(1, currentHzReads)

        // At 3_000 ms elapsed, the unwatched cache expires and picks up the new rate.
        clock = 4_000L
        assertEquals(60, unwatched.hz())
        assertEquals(2, refreshReads)
        assertEquals(2, currentHzReads)
    }

    @Test fun watchedCacheHoldsOverSixtySecondsAndInvalidatesImmediatelyOnChange() {
        var clock = 0L
        var refreshReads = 0
        var currentHzReads = 0
        val displays = context.getSystemService(DisplayManager::class.java)
        val watched = ScreenRate(
            context,
            now = { clock },
            settingsReader = RefreshReader {
                refreshReads++
                RefreshRates(
                    Settings.System.getString(context.contentResolver, PowerPlans.REFRESH_PEAK),
                    Settings.System.getString(context.contentResolver, PowerPlans.REFRESH_MIN),
                )
            },
            mainDisplay = object : MainDisplay {
                override fun modesHz() = displays.getDisplay(Thor.TOP_DISPLAY)?.supportedModes?.map { it.refreshRate }.orEmpty()
                override fun currentHz(): Float? {
                    currentHzReads++
                    return displays.getDisplay(Thor.TOP_DISPLAY)?.refreshRate
                }
            },
        )
        setRate("60.0")
        watched.watch(Handler(Looper.getMainLooper())) {}
        try {
            // 20 refresh intervals of 3 s across 60 s (0..57 s) hit Binder once instead of 20 times.
            for (interval in 0 until 20) {
                clock = interval * 3_000L
                assertEquals(60, watched.hz())
            }
            assertEquals("1 RefreshReader.read() set over 60 s while watched", 1, refreshReads)
            assertEquals("1 MainDisplay.currentHz() call over 60 s while watched", 1, currentHzReads)
            assertEquals("3 total Binder calls (2 Settings + 1 Display)", 3, refreshReads * 2 + currentHzReads)

            // Safety TTL expires at 60 s.
            clock = ScreenRate.WATCHED_CACHE_MS
            assertEquals(60, watched.hz())
            assertEquals(2, refreshReads)
            assertEquals(2, currentHzReads)

            // ContentObserver invalidates immediately within the TTL.
            clock = ScreenRate.WATCHED_CACHE_MS + 1_000L
            setRate("120.0")
            assertEquals(120, watched.hz())
            assertEquals(3, refreshReads)
            assertEquals(3, currentHzReads)

            // DisplayListener alone invalidates immediately within the TTL.
            Settings.System.putString(context.contentResolver, PowerPlans.REFRESH_MIN, null)
            display { it.setRefreshRate(60f) }
            clock = ScreenRate.WATCHED_CACHE_MS + 2_000L
            assertEquals(60, watched.hz())
            val readsBeforeDisplaySwitch = refreshReads
            display { it.setRefreshRate(120f) }
            clock = ScreenRate.WATCHED_CACHE_MS + 3_000L
            assertEquals(120, watched.hz())
            assertEquals(readsBeforeDisplaySwitch + 1, refreshReads)

            // close() resets watching = false and restores the 3_000 ms unwatched TTL.
            watched.close()
            clock = ScreenRate.WATCHED_CACHE_MS + 4_000L
            assertEquals(120, watched.hz())
            val readsAfterClose = refreshReads
            clock = ScreenRate.WATCHED_CACHE_MS + 7_000L
            assertEquals(120, watched.hz())
            assertEquals(readsAfterClose + 1, refreshReads)
        } finally {
            watched.close()
        }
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
