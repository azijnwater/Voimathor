package fi.voima.thor.panel.root

import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Thor
import fi.voima.thor.core.root.RootClient
import java.time.Duration
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelWorkerClientTest {

    /** A worker that answers the handshake and keeps the brightness callback it is given. */
    private class FakeWorker : Binder() {
        @Volatile var alive = true
        var brightnessCallback: IBinder? = null
        var brightnessCallbackSets = 0

        override fun isBinderAlive(): Boolean = alive

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            data.enforceInterface(WorkerProtocol.DESCRIPTOR)
            reply?.writeNoException()
            when (code) {
                WorkerProtocol.TX_PING -> reply?.writeInt(WorkerProtocol.PROTOCOL_VERSION)
                WorkerProtocol.TX_REGISTER_CLIENT -> reply?.writeInt(1)
                WorkerProtocol.TX_SET_BRIGHTNESS_CALLBACK -> {
                    brightnessCallback = data.readStrongBinder()
                    brightnessCallbackSets++
                    reply?.writeInt(1)
                }
                WorkerProtocol.TX_SET_INTERACTIVE, WorkerProtocol.TX_SHUTDOWN -> Unit
                else -> return super.onTransact(code, data, reply, flags)
            }
            return true
        }

        fun reportBrightness(displayId: Int) {
            val data = Parcel.obtain()
            try {
                data.writeInterfaceToken(WorkerProtocol.BRIGHTNESS_CALLBACK_DESCRIPTOR)
                data.writeInt(displayId)
                assertTrue(brightnessCallback!!.transact(WorkerProtocol.TX_ON_BRIGHTNESS_CHANGED, data, null, IBinder.FLAG_ONEWAY))
            } finally {
                data.recycle()
            }
        }
    }

    private val spawned = mutableListOf<FakeWorker>()
    private var client: PanelWorkerClient? = null

    private fun newSpawningClient(): PanelWorkerClient {
        val root = RootClient(transport = {
            val worker = FakeWorker()
            spawned += worker
            PanelWorkerClient.onBinderReceived(worker)
            null
        })
        return PanelWorkerClient(ApplicationProvider.getApplicationContext(), root).also { client = it }
    }

    private fun passSpawnCooldown() = ShadowSystemClock.advanceBy(Duration.ofSeconds(2))

    @After
    fun dropWorker() {
        client?.shutdown()
    }

    @Test
    fun brightnessWatchForwardsReportsFollowsRespawnAndUnpinsOnClear() {
        val c = newSpawningClient()
        val reported = mutableListOf<Int>()
        passSpawnCooldown()

        // Clearing with no worker running does not spawn one.
        assertTrue(c.watchBrightness(null))
        assertEquals(0, spawned.size)

        assertTrue(c.watchBrightness { reported += it })
        assertEquals(1, spawned.size)
        spawned[0].reportBrightness(Thor.BOTTOM_DISPLAY)
        spawned[0].reportBrightness(Thor.TOP_DISPLAY)
        assertEquals(listOf(Thor.BOTTOM_DISPLAY, Thor.TOP_DISPLAY), reported)

        // Screen off + worker exit -> screen on respawns and resends callback while watch is active.
        c.setInteractive(false)
        spawned[0].alive = false
        passSpawnCooldown()
        c.setInteractive(true)
        assertEquals(2, spawned.size)
        assertNotNull(spawned[1].brightnessCallback)
        spawned[1].reportBrightness(Thor.TOP_DISPLAY)
        assertEquals(listOf(Thor.BOTTOM_DISPLAY, Thor.TOP_DISPLAY, Thor.TOP_DISPLAY), reported)

        // Clearing watch unregisters callback on live worker so it can exit after 30 s idle.
        assertTrue(c.watchBrightness(null))
        assertNull(spawned[1].brightnessCallback)
    }

    @Test
    fun brightnessWatchStartedWithTheScreenOffSpawnsNothingUntilTheScreenComesOn() {
        val c = newSpawningClient()
        passSpawnCooldown()
        c.setInteractive(false)

        assertTrue(c.watchBrightness {})
        assertEquals(0, spawned.size)

        c.setInteractive(true)
        assertEquals(1, spawned.size)
        assertNotNull(spawned[0].brightnessCallback)
    }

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

    @Test
    fun fpsPollSchedulerKeepsSingleChainAcrossRapidToggleAndWake() {
        val looper = Looper.getMainLooper()
        val shadowLooper = shadowOf(looper)
        var ticks = 0
        var stops = 0
        val scheduler = FpsPollScheduler(
            handler = Handler(looper),
            intervalMs = 1_000L,
            onTick = { ticks++ },
            onStop = { stops++ },
        )

        // Start -> 1 immediate tick.
        scheduler.setActive(true)
        shadowLooper.idle()
        assertEquals(1, ticks)

        // Rapid off/on within 500 ms (Mode -> Settings tab bounce) + repeated interactive wake.
        shadowLooper.idleFor(500, TimeUnit.MILLISECONDS)
        scheduler.setActive(false)
        scheduler.setActive(true)
        scheduler.setInteractive(true)
        scheduler.setInteractive(true)
        shadowLooper.idle()
        val afterRestart = ticks

        // Over the next 5 seconds, exactly 5 ticks (1 Hz), not 2x or 3x duplicate chains.
        shadowLooper.idleFor(5_000, TimeUnit.MILLISECONDS)
        assertEquals(5, ticks - afterRestart)

        // Stop cancels pending callbacks and fires onStop; advancing time produces 0 ticks.
        val beforeStop = ticks
        scheduler.setActive(false)
        shadowLooper.idle()
        assertTrue(stops >= 1)
        shadowLooper.idleFor(5_000, TimeUnit.MILLISECONDS)
        assertEquals(beforeStop, ticks)
    }

    @Test
    fun fpsPollSchedulerDoesNotRescheduleWhenStoppedDuringInFlightTick() {
        val looper = Looper.getMainLooper()
        val shadowLooper = shadowOf(looper)
        var ticks = 0
        var stops = 0
        lateinit var scheduler: FpsPollScheduler
        scheduler = FpsPollScheduler(
            handler = Handler(looper),
            intervalMs = 1_000L,
            onTick = {
                ticks++
                // Simulate a stop arriving while the task lookup is in flight.
                scheduler.setActive(false)
            },
            onStop = { stops++ },
        )

        scheduler.setActive(true)
        shadowLooper.idle()
        assertEquals(1, ticks)
        assertEquals(1, stops)

        shadowLooper.idleFor(5_000, TimeUnit.MILLISECONDS)
        assertEquals(1, ticks)
    }
}
