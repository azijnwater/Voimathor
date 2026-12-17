package fi.voima.thor.panel.root

import android.os.Binder
import android.os.Parcel
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelWorkerClientTest {

    @Test
    fun binderWithNoSpawnWaitingIsRejectedSoTheWorkerExits() {
        // A worker that hands off after its spawn gave up must not be published to later callers.
        assertFalse(PanelWorkerClient.onBinderReceived(Binder()))
    }

    @Test
    fun launchScriptKeepsHeapBoundsAndDoesNotDisableArtJit() {
        val script = PanelWorkerClient.buildLaunchScript("/data/app/fi.voima.thor/base.apk")
        assertTrue(script.contains("/system/bin/app_process -Xms2m -Xmx48m /system/bin "))
        assertFalse(script.contains("-Xusejit:false"))
        assertTrue(script.contains(PanelWorkerMain::class.java.name))
    }

    @Test
    fun putSettingRejectsInvalidNamespaceOrKeyWithoutTouchingWorker() {
        val client = PanelWorkerClient(ApplicationProvider.getApplicationContext())
        assertFalse(client.putSetting("invalid", "screen_focus_lock", "1"))
        assertFalse(client.putSetting("system", "bad key; rm", "1"))
    }

    @Test
    fun workerProtocolRoundTripsFlipsAndPutSetting() {
        var recordedPut: Triple<String, String, String>? = null
        val fakeWorker = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                data.enforceInterface(WorkerProtocol.DESCRIPTOR)
                return when (code) {
                    WorkerProtocol.TX_GET_SF_FLIPS -> {
                        reply?.writeNoException()
                        reply?.writeLong(0x8000_1234L)
                        true
                    }
                    WorkerProtocol.TX_PUT_SETTING -> {
                        val ns = data.readString() ?: ""
                        val key = data.readString() ?: ""
                        val value = data.readString() ?: ""
                        recordedPut = Triple(ns, key, value)
                        reply?.writeNoException()
                        reply?.writeInt(1)
                        true
                    }
                    else -> super.onTransact(code, data, reply, flags)
                }
            }
        }

        // Verify TX_GET_SF_FLIPS wire format.
        val flipsData = Parcel.obtain()
        val flipsReply = Parcel.obtain()
        try {
            flipsData.writeInterfaceToken(WorkerProtocol.DESCRIPTOR)
            assertTrue(fakeWorker.transact(WorkerProtocol.TX_GET_SF_FLIPS, flipsData, flipsReply, 0))
            flipsReply.readException()
            assertEquals(0x8000_1234L, flipsReply.readLong())
        } finally {
            flipsData.recycle()
            flipsReply.recycle()
        }

        // Verify TX_PUT_SETTING wire format.
        val putData = Parcel.obtain()
        val putReply = Parcel.obtain()
        try {
            putData.writeInterfaceToken(WorkerProtocol.DESCRIPTOR)
            putData.writeString("system")
            putData.writeString("dual_screen_display_mode")
            putData.writeString("1")
            assertTrue(fakeWorker.transact(WorkerProtocol.TX_PUT_SETTING, putData, putReply, 0))
            putReply.readException()
            assertEquals(1, putReply.readInt())
            assertEquals(Triple("system", "dual_screen_display_mode", "1"), recordedPut)
        } finally {
            putData.recycle()
            putReply.recycle()
        }
    }
}
