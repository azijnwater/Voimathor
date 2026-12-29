package fi.voima.thor.panel.service

import android.content.Context
import android.database.ContentObserver
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.host.PowerPanelContract
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The fan slider while AYN's own service runs the fan: every speed is an Android setting, which that service follows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class StockFanSliderTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val sent = CopyOnWriteArrayList<Int>()
    private val observer = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) {
            sent += Settings.System.getInt(app.contentResolver, PanelRuntime.KEY_FAN_SPEED)
        }
    }
    private lateinit var runtime: PanelRuntime

    @Before fun setUp() {
        PowerPanelContract.delegate = null
        Settings.System.putInt(app.contentResolver, PanelRuntime.KEY_FAN_SPEED, 40)
        runtime = PanelRuntime.get(app)
        written()
        app.contentResolver.registerContentObserver(Settings.System.getUriFor(PanelRuntime.KEY_FAN_SPEED), false, observer)
    }

    @After fun tearDown() = app.contentResolver.unregisterContentObserver(observer)

    private fun written() {
        val done = CountDownLatch(1)
        runtime.prefs.writeAsync { done.countDown() }
        assertTrue(done.await(20, TimeUnit.SECONDS))
    }

    @Test fun aFanThatIsBehindGoesStraightToTheLastSpeed() {
        val slow = CountDownLatch(1)
        runtime.prefs.writeAsync { slow.await(20, TimeUnit.SECONDS) }
        for (percent in 41..80) runtime.callbacks.onCustomFanSpeedChange(percent, true)
        runtime.callbacks.onCustomFanSpeedChange(80, false)
        slow.countDown()
        written()
        assertEquals(listOf(80), sent)
    }

    @Test fun aFanThatKeepsUpGetsEveryStep() {
        for (percent in 41..45) {
            runtime.callbacks.onCustomFanSpeedChange(percent, true)
            written()
        }
        assertEquals((41..45).toList(), sent)
    }
}
