package fi.voima.thor.panel.service

import android.app.Application
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.Thor
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.panel.controls.ThorSystemControls
import fi.voima.thor.panel.model.PanelTile
import fi.voima.thor.panel.model.TileOrder
import fi.voima.thor.panel.overlay.ExtraDim
import fi.voima.thor.panel.overlay.ExtraDimHost
import fi.voima.thor.panel.root.DaemonConnection
import fi.voima.thor.panel.root.DaemonOp
import fi.voima.thor.panel.root.DaemonProtocol
import fi.voima.thor.panel.root.DaemonStatus
import fi.voima.thor.panel.root.PanelDaemonClient
import fi.voima.thor.panel.root.PanelWorkerClient
import fi.voima.thor.panel.root.PayloadWriter
import fi.voima.thor.panel.root.WorkerProtocol
import fi.voima.thor.timeToGoWrong
import fi.voima.thor.waitUntil
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.shadows.ShadowSystemClock

/** The Extra Dim tile with the service and both of the panel's root helpers. The panel stays closed all the time. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ExtraDimTileTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val runtime = PanelRuntime.get(app)
    private val before = RootClient.shared.transport
    private val daemon = Daemon()
    @Volatile private var worker: Worker? = null
    @Volatile private var workersStart = true
    private val levels = mutableMapOf(Thor.TOP_DISPLAY to 0.5f, Thor.BOTTOM_DISPLAY to 0.5f)
    private lateinit var service: ServiceController<ThorPanelService>

    /** Answers inside the caller's own write. Once it isn't [alive], its connections end and nobody gets a new one. */
    private inner class Daemon {
        @Volatile var alive = true
        private val install = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime.toString()

        fun connect(): DaemonConnection? {
            if (!alive) return null
            var reply: InputStream = ByteArrayInputStream(ByteArray(0))
            val closed = AtomicBoolean()
            return DaemonConnection(
                object : InputStream() {
                    override fun read() = reply.read()
                    override fun read(b: ByteArray, off: Int, len: Int) = reply.read(b, off, len)
                },
                object : OutputStream() {
                    override fun write(b: Int) = throw UnsupportedOperationException()
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        if (!alive) throw IOException("the daemon ended")
                        val header = ByteBuffer.wrap(b, off, len).order(ByteOrder.LITTLE_ENDIAN)
                        val op = header.getInt()
                        val id = header.getInt()
                        val body = when (op) {
                            DaemonOp.REGISTER_CLIENT -> PayloadWriter().writeI32(DaemonProtocol.PROTOCOL_VERSION).writeString(install)
                            DaemonOp.PING -> PayloadWriter().writeI32(DaemonProtocol.PROTOCOL_VERSION).writeI32(1)
                            DaemonOp.GET_SYSTEM_PROP -> PayloadWriter().writeString("")
                            else -> PayloadWriter().writeBool(true)
                        }.toByteArray()
                        reply = ByteArrayInputStream(
                            PayloadWriter().writeI32(id).writeI32(DaemonStatus.OK).writeI32(body.size).toByteArray() + body,
                        )
                    }
                },
                awaitEnd = { while (alive && !closed.get()) Thread.sleep(10) },
            ) { closed.set(true) }
        }
    }

    /** Has the brightness of both screens and tells about a change. */
    private inner class Worker : Binder() {
        @Volatile var alive = true
        @Volatile var watching: IBinder? = null
        private var death: IBinder.DeathRecipient? = null

        override fun isBinderAlive() = alive
        override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) { death = recipient }

        fun end() {
            alive = false
            death?.binderDied()
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            data.enforceInterface(WorkerProtocol.DESCRIPTOR)
            reply?.writeNoException()
            when (code) {
                WorkerProtocol.TX_PING -> reply?.writeInt(WorkerProtocol.PROTOCOL_VERSION)
                WorkerProtocol.TX_GET_BRIGHTNESS -> {
                    val level = levels.getValue(data.readInt())
                    reply?.writeInt(1)
                    reply?.writeFloatArray(floatArrayOf(level, 0f, 1f, level))
                }
                WorkerProtocol.TX_SET_BRIGHTNESS_CALLBACK -> {
                    watching = data.readStrongBinder()
                    reply?.writeInt(1)
                }
                else -> reply?.writeInt(1)
            }
            return true
        }

        fun turnUp(display: Int) {
            levels[display] = 0.9f
            val data = Parcel.obtain()
            data.writeInterfaceToken(WorkerProtocol.BRIGHTNESS_CALLBACK_DESCRIPTOR)
            data.writeInt(display)
            checkNotNull(watching) { "nothing listens to the brightness" }
                .transact(WorkerProtocol.TX_ON_BRIGHTNESS_CHANGED, data, null, IBinder.FLAG_ONEWAY)
            data.recycle()
        }
    }

    @Before fun start() {
        var id = 0
        while (id < Thor.BOTTOM_DISPLAY) id = ShadowDisplayManager.addDisplay("w1240dp-h1080dp")
        RootClient.shared.transport = RootTransport { command ->
            if (workersStart && "launch_panel_worker" in command) Worker().also { worker = it; PanelWorkerClient.onBinderReceived(it) }
            null
        }
        val connect: (Int) -> DaemonConnection? = { daemon.connect() }
        PanelDaemonClient::class.java.getDeclaredField("connect").apply { isAccessible = true }.set(runtime.bridge.daemon, connect)
        // The runtime outlives a test and the clock starts over: these times would lie ahead.
        PanelWorkerClient::class.java.getDeclaredField("lastSpawnElapsedMs").apply { isAccessible = true }.setLong(runtime.bridge.worker, 0L)
        (ThorSystemControls::class.java.getDeclaredField("lastSelfBrightnessWriteMs").apply { isAccessible = true }.get(runtime.controls) as AtomicLong).set(0L)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5)) // a worker starts at most every 1.5 s
        service = Robolectric.buildService(ThorPanelService::class.java).create()
        until("the helper") { runtime.bridge.isDaemonConnected }
        settle()
    }

    @After fun stop() {
        runtime.controls.setExtraDim(false)
        service.destroy()
        settle()
        runtime.bridge.shutdown()
        RootClient.shared.transport = before
    }

    private fun until(what: String, done: () -> Boolean) =
        waitUntil(what, seconds = 5, between = { shadowOf(Looper.getMainLooper()).idle() }, done = done)

    /** Lets everything that waits on the panel's own thread finish. */
    private fun settle() {
        val done = AtomicBoolean()
        runtime.prefs.writeAsync { done.set(true) }
        until("the panel's thread") { done.get() }
    }

    private fun host(): ExtraDimHost =
        ThorPanelService::class.java.getDeclaredField("dimHost").apply { isAccessible = true }.get(service.get()) as ExtraDimHost

    /** How dark the layer over the top and the bottom screen is; null without one. */
    private fun layers() = listOf(Thor.TOP_DISPLAY, Thor.BOTTOM_DISPLAY).map { host().paramsOf(it)?.alpha }

    private fun press() {
        runtime.pressTile(checkNotNull(PanelTile.fromKey(KEY)))
        settle()
    }

    private fun dim() {
        press()
        until("a dark layer on both screens") { layers() == listOf(ExtraDim.DARKEST, ExtraDim.DARKEST) }
        settle()
    }

    private fun assertItEnds(why: String) {
        until(why) { layers() == listOf(null, null) }
        assertFalse(why, runtime.controls.state.value.extraDim)
    }

    @Test fun aPressDimsBothScreensAndTheNextEndsIt() {
        runtime.prefs.writeAsync { runtime.controls.refreshDisplayAndBrightness() } // as an opened panel does
        settle()
        val brightness = { runtime.controls.state.value.run { listOf(topBrightness, bottomBrightness, dualBrightness) } }
        val now = brightness()
        dim()
        assertEquals("the sliders stay where they are", now, brightness())
        press()
        assertItEnds("pressed again")
    }

    @Test fun itEndsWhenTheHelperEnds() {
        dim()
        daemon.alive = false
        assertItEnds("the helper ended and nothing asks it anything")
    }

    @Test fun itEndsWhenTheHelperForTheBrightnessEnds() {
        dim()
        checkNotNull(worker).end()
        assertItEnds("the worker ended")
    }

    @Test fun itEndsWhenSomethingElseTurnsTheBottomScreenUp() {
        dim()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        checkNotNull(worker).turnUp(Thor.BOTTOM_DISPLAY)
        assertItEnds("turned up elsewhere")
    }

    @Test fun itStaysWhileTheThorSleepsAndTheWorkerWithIt() {
        dim()
        runtime.bridge.setInteractive(false)
        worker?.end()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        runtime.bridge.setInteractive(true)
        settle()
        timeToGoWrong(300)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(ExtraDim.DARKEST, ExtraDim.DARKEST), layers())
        assertNotNull("the new worker tells about the brightness again", worker?.watching)
    }

    /** Wakes the Thor, which starts a worker, and lets it sleep and wake again 1 s later: too soon for another start. */
    private fun wakeTwice() {
        runtime.bridge.setInteractive(false)
        checkNotNull(worker).end()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        runtime.bridge.setInteractive(true)
        runtime.bridge.setInteractive(false)
        checkNotNull(worker).end()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        runtime.bridge.setInteractive(true)
        settle()
    }

    @Test fun itStaysWhenTheThorWakesTwiceInQuickSuccession() {
        dim()
        wakeTwice()
        timeToGoWrong(300)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(ExtraDim.DARKEST, ExtraDim.DARKEST), layers())
        val last = checkNotNull(worker)
        assertTrue("a new worker came", last.alive)
        assertNotNull("and tells about the brightness", last.watching)
    }

    /** The second wake waits for a worker, and until that one is there nobody tells about the brightness. */
    @Test fun itEndsWhenAScreenWasTurnedUpWhileTheSecondWakeWaited() {
        dim()
        levels[Thor.BOTTOM_DISPLAY] = 0.9f
        wakeTwice()
        assertItEnds("turned up before the worker was there")
    }

    @Test fun aResetEndsIt() {
        dim()
        PanelRuntime.reset(app)
        assertItEnds("setup starts over")
    }

    /** The worker watches the brightness for the open panel too, and stops when that closes. */
    @Test fun aPanelThatOpenedAndClosedLeavesTheWayBack() {
        dim()
        runtime.onOverlayVisibilityChanged(true)
        settle()
        runtime.onOverlayVisibilityChanged(false)
        settle()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        checkNotNull(worker).turnUp(Thor.TOP_DISPLAY)
        assertItEnds("turned up after the panel closed")
        settle()
        assertNull("nothing is watched for a closed panel and a screen that isn't dimmed", worker?.watching)
    }

    @Test fun itEndsWhenNoWorkerComesAfterSleep() {
        dim()
        runtime.bridge.setInteractive(false)
        checkNotNull(worker).end()
        workersStart = false
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        runtime.bridge.setInteractive(true)
        assertItEnds("nothing would tell about the brightness")
    }

    @Test fun withoutTheHelperItDoesNotStart() {
        daemon.alive = false
        runtime.bridge.daemon.ping()
        assertFalse(runtime.bridge.isDaemonConnected)
        press()
        assertItEnds("no helper")
    }

    @Test fun itDoesNotComeBackWithTheService() {
        dim()
        val first = host()
        service.destroy()
        assertEquals(null, first.paramsOf(Thor.TOP_DISPLAY))
        assertEquals(null, first.paramsOf(Thor.BOTTOM_DISPLAY))
        service = Robolectric.buildService(ThorPanelService::class.java).create()
        settle()
        assertItEnds("a new service")
    }

    @Test fun anOldLayoutKeepsItsTilesAndDoesNotGetIt() {
        val known = PanelTile.allKeys - KEY
        val order = listOf("sleep", "wifi") + (known - setOf("sleep", "wifi"))
        val disabled = known - setOf("sleep", "wifi")
        val after = TileOrder.normalize(TileOrder.toCsv(order), TileOrder.toCsv(disabled), TileOrder.toCsv(known))
        assertTrue(KEY in after.order)
        assertEquals(listOf("sleep", "wifi"), after.enabledKeys())
        assertEquals(false, PanelTile.fromKey(KEY)?.defaultOn)
    }

    private companion object {
        const val KEY = "extra_dim"
    }
}
