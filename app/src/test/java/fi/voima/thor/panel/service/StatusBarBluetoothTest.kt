package fi.voima.thor.panel.service

import android.app.Application
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.waitUntil
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The status bar's Bluetooth icon shows for whatever is connected, also when it makes no sound. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class StatusBarBluetoothTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val runtime = PanelRuntime.get(app)

    @Test fun aControllerAloneTurnsTheIconOn() {
        val adapter = shadowOf(app.getSystemService(BluetoothManager::class.java).adapter)
        adapter.setEnabled(true)
        fun connected() = shadowOf(Looper.getMainLooper()).idle().let { runtime.uiState.value.statusBar.bluetoothConnected }
        assertFalse(connected())

        // BluetoothProfile.HID_HOST: what controllers, mice and keyboards connect with.
        adapter.setProfileConnectionState(4, BluetoothProfile.STATE_CONNECTED)
        runtime.onOverlayVisibilityChanged(true)
        try {
            waitUntil("the Bluetooth icon") { connected() }
        } finally {
            runtime.onOverlayVisibilityChanged(false)
        }
    }
}
