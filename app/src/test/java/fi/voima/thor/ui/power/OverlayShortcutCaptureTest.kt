package fi.voima.thor.ui.power

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.facade.FakeEngine
import fi.voima.thor.power.facade.FakeEnv
import fi.voima.thor.power.facade.PowerCore
import fi.voima.thor.power.facade.PowerSample
import fi.voima.thor.power.store.PowerStore
import fi.voima.thor.ui.theme.VoimaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class OverlayShortcutCaptureTest {
    @get:Rule val rule = createComposeRule()

    @Test fun leavingStoppingOrDisablingQuickMenuCancelsActiveShortcutCapture() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val store = PowerStore(ctx.getSharedPreferences("overlay_shortcut_capture_test", Context.MODE_PRIVATE).apply { edit().clear().commit() })
        store.setQuickMenu(true)
        val core = PowerCore(
            store, FakeEngine(), FakeEnv(), MutableStateFlow(HelperStatus.Up(1)),
            MutableStateFlow(null), MutableStateFlow(null), MutableStateFlow(null),
            MutableStateFlow(PowerSample()), CoroutineScope(Dispatchers.Unconfined),
        )
        val capturing = MutableStateFlow(false)
        var cancels = 0
        var shown by mutableStateOf(true)
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        rule.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }

        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                VoimaTheme {
                    val st by core.state.collectAsState()
                    if (shown) {
                        QuickMenuSection(
                            core = core,
                            st = st,
                            capturingFlow = capturing,
                            onCapture = { capturing.value = true; true },
                            onCancelCapture = {
                                if (capturing.compareAndSet(true, false)) cancels++
                            },
                        )
                    }
                }
            }
        }

        rule.onNodeWithText("Set").performClick()
        rule.waitForIdle()
        assertTrue(capturing.value)

        rule.onNodeWithText("In-game quick menu").performClick()
        rule.waitForIdle()
        assertFalse(capturing.value)
        assertEquals(1, cancels)

        rule.onNodeWithText("In-game quick menu").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Set").performClick()
        rule.waitForIdle()
        assertTrue(capturing.value)

        // Home stops the activity without removing the page from composition.
        rule.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.CREATED }
        rule.waitForIdle()
        assertFalse(capturing.value)
        assertEquals(2, cancels)

        rule.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        rule.waitForIdle()
        rule.onNodeWithText("Set").performClick()
        rule.waitForIdle()
        assertTrue(capturing.value)
        rule.runOnUiThread { shown = false }
        rule.waitForIdle()
        assertFalse(capturing.value)
        assertEquals(3, cancels)
    }
}
