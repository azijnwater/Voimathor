package fi.voima.thor.panel.service

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.BroadcastReceiver
import android.os.BatteryManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.panel.root.ScreenRecordState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The status bar samples in the background while a recording can start or stop. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class StatusBarRecordingTest {
    /** Stops the recording at the last read of a sample: the battery's current, for the time-left line. */
    private class StoppingContext(base: Context) : ContextWrapper(base) {
        @Volatile var duringSample: (() -> Unit)? = null

        override fun getApplicationContext(): Context = this

        override fun getSystemService(name: String): Any? {
            if (name == Context.BATTERY_SERVICE) duringSample?.also { duringSample = null }?.invoke()
            return super.getSystemService(name)
        }

        override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter?): Intent? =
            if (receiver == null && filter?.hasAction(Intent.ACTION_BATTERY_CHANGED) == true) {
                Intent(Intent.ACTION_BATTERY_CHANGED)
                    .putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_DISCHARGING)
                    .putExtra(BatteryManager.EXTRA_LEVEL, 42)
                    .putExtra(BatteryManager.EXTRA_SCALE, 100)
            } else {
                super.registerReceiver(receiver, filter)
            }
    }

    @Test fun aRecordingThatStopsDuringASampleTakesItsBadgeWithIt() {
        val context = StoppingContext(ApplicationProvider.getApplicationContext())
        val runtime = PanelRuntime.get(context)
        fun bar() = shadowOf(Looper.getMainLooper()).idle().let { runtime.uiState.value.statusBar }

        runtime.updateRecordingState(ScreenRecordState(recording = true, elapsedMs = 5_000))
        assertTrue(bar().isRecording)
        context.duringSample = { runtime.updateRecordingState(ScreenRecordState(recording = false)) }

        runtime.onOverlayVisibilityChanged(true)
        try {
            val end = System.nanoTime() + 10_000_000_000L
            while (bar().batteryPercent != 42) {
                assertTrue("timed out waiting for a sample", System.nanoTime() < end)
                Thread.sleep(10)
            }
            assertFalse("the badge of a stopped recording", bar().isRecording)
        } finally {
            runtime.onOverlayVisibilityChanged(false)
        }
    }
}
