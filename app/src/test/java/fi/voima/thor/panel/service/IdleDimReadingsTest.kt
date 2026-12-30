package fi.voima.thor.panel.service

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.BinderTransport
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.panel.controls.TelemetryCollector
import fi.voima.thor.panel.controls.TelemetrySnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Dim when idle pauses the readings of an open panel. Only closing it clears them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class IdleDimReadingsTest {
    private lateinit var runtime: PanelRuntime

    @Before fun open() {
        // Nothing answers, so a poll changes none of the readings below.
        RootClient.shared.transport = RootTransport { null }
        runtime = PanelRuntime(appContext = ApplicationProvider.getApplicationContext<Context>())
        runtime.selectTab(1)
        runtime.onOverlayVisibilityChanged(true)
        idle()
        assertTrue(runtime.telemetry.isFpsRunning && runtime.telemetry.isHardwareRunning)
        show(TelemetrySnapshot(fps = 58, frameTimesMs = listOf(17f, 16f), cpuCurFreqMhz = 2400f, gpuCurFreqMhz = 680f, powerWatts = 6.5f))
    }

    @After fun close() {
        runtime.onOverlayVisibilityChanged(false)
        idle()
        RootClient.shared.transport = BinderTransport
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Suppress("UNCHECKED_CAST")
    private fun show(readings: TelemetrySnapshot) {
        val field = TelemetryCollector::class.java.getDeclaredField("_snapshot").apply { isAccessible = true }
        (field.get(runtime.telemetry) as MutableStateFlow<TelemetrySnapshot>).value = readings
    }

    private fun assertReadings(fps: Int, cpu: Float, gpu: Float, watts: Float) {
        idle()
        val now = runtime.telemetry.snapshot.value
        assertEquals(fps, now.fps)
        assertEquals(cpu, now.cpuCurFreqMhz, 0f)
        assertEquals(gpu, now.gpuCurFreqMhz, 0f)
        assertEquals(watts, now.powerWatts, 0f)
    }

    @Test fun readingsStayWhileDimmedAndGoOnAtWake() {
        runtime.onOverlayIdleDimChanged(true)
        assertFalse("nothing is read while dimmed", runtime.telemetry.isRunning)
        assertReadings(58, 2400f, 680f, 6.5f)

        runtime.updateTelemetryLifecycle()
        assertFalse(runtime.telemetry.isRunning)
        assertReadings(58, 2400f, 680f, 6.5f)

        runtime.onOverlayIdleDimChanged(false)
        assertTrue(runtime.telemetry.isFpsRunning && runtime.telemetry.isHardwareRunning)
        assertReadings(58, 2400f, 680f, 6.5f)
    }

    @Test fun closingADimmedPanelClearsThem() {
        runtime.onOverlayIdleDimChanged(true)
        runtime.onOverlayVisibilityChanged(false)
        assertReadings(0, 0f, 0f, 0f)
    }
}
