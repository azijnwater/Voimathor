package fi.voima.thor.panel.service

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.panel.ui.PanelSlider
import fi.voima.thor.power.facade.FakeEngine
import fi.voima.thor.power.facade.FakeEnv
import fi.voima.thor.power.facade.PanelDelegate
import fi.voima.thor.power.facade.PowerCore
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.power.store.PowerStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The fan follows the finger, and the settings file is written once, when it lifts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w827dp-h720dp-land-hdpi")
class FanSliderSaveTest {
    @get:Rule val rule = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val runtime = PanelRuntime.get(app)
    private val file = app.getSharedPreferences(PowerStore.FILE, Context.MODE_PRIVATE)
    private var writes = 0
    private val store = PowerStore(object : SharedPreferences by file {
        override fun edit() = file.edit().also { writes++ }
    })
    private val engine = FakeEngine()
    private val core = PowerCore(
        store, engine, FakeEnv(), MutableStateFlow(HelperStatus.Stopped), MutableStateFlow(null), MutableStateFlow(null),
        MutableStateFlow(null), MutableStateFlow(PowerSample()), CoroutineScope(Dispatchers.Unconfined),
    )
    private val panel = PanelDelegate(core, flowOf(null), CoroutineScope(Dispatchers.Unconfined))
    private var open by mutableStateOf(true)
    private val saved get() = PowerStore(file).value

    @Before fun install() {
        core.start()
        panel.install()
        writes = 0
        engine.calls.clear()
    }

    @After fun uninstall() {
        panel.uninstall()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun drag(lift: Boolean) {
        rule.setContent {
            if (open) Box(Modifier.testTag("slider").width(400.dp).height(60.dp)) {
                PanelSlider(50, runtime.callbacks.onCustomFanSpeedChange, minValue = 20)
            }
        }
        rule.onNodeWithTag("slider").performTouchInput {
            down(center)
            repeat(40) { moveBy(Offset(5f, 0f)) }
            if (lift) up()
        }
        rule.waitForIdle()
    }

    @Test fun aDragIsSavedOnceWhenTheFingerLifts() {
        drag(lift = true)
        val steps = engine.calls.count { it == "changed" }
        assertTrue("the fan got every step: $steps", steps > 20)
        assertEquals("writes for one drag", 1, writes)
        assertTrue(store.value.fanSlider > 60)
        assertEquals(store.value, saved)
    }

    @Test fun thePanelClosingUnderTheFingerSavesTheLastSpeed() {
        drag(lift = false)
        assertEquals("nothing is written while the finger is down", 0, writes)
        open = false
        rule.waitForIdle()
        assertEquals(1, writes)
        assertTrue(store.value.fanSlider > 60)
        assertEquals(store.value, saved)
    }

    @Test fun anotherChangeDuringTheDragSavesTheSpeedWithIt() {
        runtime.callbacks.onCustomFanSpeedChange(70, true)
        core.setBanner(!store.value.banner)
        assertEquals(store.value, saved)
        assertEquals(70, saved.fanSlider)
    }

    @Test fun aTapIsSavedAtOnce() {
        runtime.callbacks.onCustomFanSpeedChange(70, false)
        assertEquals(1, writes)
        assertEquals(70, saved.fanSlider)
    }
}
