package fi.voima.thor.panel.root

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.PanelEvents
import fi.voima.thor.core.Thor
import fi.voima.thor.core.ThorModel
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.timeToGoWrong
import fi.voima.thor.waitUntil
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** The daemon outlives an app update, and only one can listen at a time. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanelDaemonClientTest {
    @get:Rule val folder = TemporaryFolder()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val install = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime.toString()

    /** Answers like the real one. [install] is null for a daemon from before it reported one. */
    private inner class FakeDaemon(val install: String?, val refuses: Int? = null, val stockRunning: Boolean = true) {
        val ops = CopyOnWriteArrayList<Int>()
        /** The last switch it was told for an operation; the real one keeps these between two connections. */
        val told = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()
        /** Drops the connection once instead of answering this operation. */
        @Volatile var breaksOn: Int? = null

        private val hangUps = CopyOnWriteArrayList<() -> Unit>()

        /** Every connection ends, as when it is killed or drops them. */
        fun hangUp() = hangUps.forEach { it() }

        fun connect(): DaemonConnection {
            val end = CountDownLatch(1)
            val toDaemon = PipedOutputStream()
            val fromApp = PipedInputStream(toDaemon)
            val toApp = PipedOutputStream()
            val fromDaemon = PipedInputStream(toApp)
            thread(isDaemon = true) { runCatching { serve(fromApp, toApp) } }
            hangUps.add { fromApp.close(); end.countDown() }
            return DaemonConnection(fromDaemon, toDaemon, awaitEnd = { end.await() }) { toDaemon.close(); fromDaemon.close(); end.countDown() }
        }

        private fun serve(input: InputStream, output: OutputStream) {
            val data = DataInputStream(input)
            while (true) {
                val header = ByteArray(DaemonProtocol.HEADER_SIZE).also(data::readFully)
                val h = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                val op = h.getInt()
                val id = h.getInt()
                val payload = ByteArray(h.getInt()).also(data::readFully)
                if (op == breaksOn) {
                    breaksOn = null
                    output.close()
                    return
                }
                ops += op
                if (op == DaemonOp.SET_DEVICE_INTERACTIVE || op == DaemonOp.SET_STOCK_SUPPRESSION_ACTIVE) told[op] = payload[0] != 0.toByte()
                val reply = PayloadWriter()
                when (op) {
                    DaemonOp.REGISTER_CLIENT -> {
                        reply.writeI32(DaemonProtocol.PROTOCOL_VERSION)
                        install?.let(reply::writeString)
                    }
                    DaemonOp.PING -> reply.writeI32(DaemonProtocol.PROTOCOL_VERSION).writeI32(1)
                    DaemonOp.RESUME_STOCK_ASSISTANT -> reply.writeBool(stockRunning)
                    DaemonOp.SHUTDOWN -> if (op != refuses) running = null
                    DaemonOp.OPEN_KEYBOARD -> reply.writeBool(false)  // It couldn't write the key map.
                }
                val body = reply.toByteArray()
                val status = if (op == refuses) DaemonStatus.ERR_IO else DaemonStatus.OK
                output.write(PayloadWriter().writeI32(id).writeI32(status).writeI32(body.size).toByteArray() + body)
                output.flush()
            }
        }
    }

    @Volatile private var running: FakeDaemon? = null
    private var launches = 0
    private var rootFails = false

    private fun client(): PanelDaemonClient {
        app.applicationInfo.nativeLibraryDir = folder.root.path
        File(folder.root, PanelDaemonClient.DAEMON_BINARY_NAME).writeText("")
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        val root = RootClient(transport = { command ->
            if (rootFails) throw IllegalStateException("root is not answering")
            if (PanelDaemonClient.LAUNCHER_SCRIPT_NAME in command) {
                launches++
                // The socket can't be taken from a daemon that still listens.
                if (running == null) running = FakeDaemon(install)
            }
            null
        })
        return PanelDaemonClient(app, root, connect = { running?.connect() })
    }

    @Test fun aDaemonFromBeforeAnUpdateIsReplacedOnce() {
        val old = FakeDaemon(install = null).also { running = it }
        val c = client()

        assertTrue(c.ensureConnected())
        assertEquals(
            "the stock panel is given back before the daemon goes",
            listOf(DaemonOp.REGISTER_CLIENT, DaemonOp.RESUME_STOCK_ASSISTANT, DaemonOp.SHUTDOWN), old.ops.toList(),
        )
        assertEquals(1, launches)
        assertEquals(install, running!!.install)

        assertTrue(c.ensureConnected())
        assertEquals("the new one stays", 1, launches)
        c.disconnect()
    }

    @Test fun aDaemonOfThisInstallIsKept() {
        val own = FakeDaemon(install).also { running = it }
        val c = client()
        assertTrue(c.ensureConnected())
        assertFalse(DaemonOp.SHUTDOWN in own.ops)
        assertEquals(0, launches)
        c.disconnect()
    }

    @Test fun onlyLineageGetsItsOwnSocketAndLeavesTheStockPanel() {
        fun script(): String {
            running = null
            client().apply { ensureConnected(); disconnect() }
            return File(app.createDeviceProtectedStorageContext().filesDir, PanelDaemonClient.LAUNCHER_SCRIPT_NAME).readText()
        }
        ShadowBuild.setModel("AYN Thor")
        ShadowBuild.setSystemOnChipModel(ThorModel.THOR.soc)
        val stock = script()
        assertFalse(stock, "--thor-os-socket" in stock || "--leave-stock-alone" in stock)

        val own = Thor.lineage
        ShadowBuild.setModel("Thor")
        Thor.lineage = lazyOf(true)
        try {
            val lineage = script()
            assertTrue(lineage, " --leave-stock-alone --thor-os-socket" in lineage)
        } finally {
            Thor.lineage = own
        }
    }

    /** Never seen; without the limit every start of the service would end and start a daemon. */
    @Test fun aDaemonThatKeepsReportingAnotherInstallIsUsedAfterOneTry() {
        running = FakeDaemon("1")
        val root = RootClient(transport = { launches++; running = FakeDaemon("1"); null })
        client()
        val c = PanelDaemonClient(app, root, connect = { running?.connect() })
        assertTrue(c.ensureConnected())
        c.disconnect()
        assertTrue(c.ensureConnected())
        assertFalse(DaemonOp.SHUTDOWN in running!!.ops)
        c.disconnect()
    }

    /** Otherwise a frozen stock panel would be left without anything that thaws it. */
    @Test fun theOldDaemonStaysWhenItCannotGiveTheStockPanelBackOrExit() {
        for (op in listOf(DaemonOp.RESUME_STOCK_ASSISTANT, DaemonOp.SHUTDOWN)) {
            launches = 0
            val old = FakeDaemon(install = null, refuses = op).also { running = it }
            val c = client()
            assertTrue(c.ensureConnected())
            assertTrue(c.isConnected)
            assertEquals(0, launches)
            assertEquals(old, running)
            c.disconnect()
        }
    }

    @Test fun aSuccessfulReplyWithNoRunningStockServiceKeepsTheOldDaemon() {
        val old = FakeDaemon(install = null, stockRunning = false).also { running = it }
        val c = client()
        assertTrue(c.ensureConnected())
        assertFalse(DaemonOp.SHUTDOWN in old.ops)
        assertEquals(old, running)
        assertEquals(0, launches)
        c.disconnect()
    }

    @Test fun aRefusedShutdownRestoresTakeoverOnTheReconnectedSocket() {
        val c = client()
        running = FakeDaemon(install)
        assertTrue(c.ensureConnected())
        assertTrue(c.setStockSuppressionActive(true))
        c.disconnect()

        val old = FakeDaemon(install = null, refuses = DaemonOp.SHUTDOWN).also { running = it }
        assertTrue(c.ensureConnected())
        assertEquals(
            listOf(DaemonOp.REGISTER_CLIENT, DaemonOp.SET_STOCK_SUPPRESSION_ACTIVE),
            old.ops.takeLast(2),
        )
        c.disconnect()
    }

    @Test fun aReplacementThatDoesNotStartIsStartedByTheNextTry() {
        running = FakeDaemon(install = null)
        val c = client()
        rootFails = true
        assertFalse(c.ensureConnected())
        assertFalse(c.isConnected)

        rootFails = false
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        assertTrue(c.ensureConnected())
        assertEquals(install, running!!.install)
        c.disconnect()
    }

    /** A daemon starts with the takeover off and the screen on. */
    @Test fun aRestartedDaemonHearsAboutTheTakeoverAndTheScreenAgain() {
        running = FakeDaemon(install)
        val c = client()
        assertTrue(c.ensureConnected())
        c.setStockSuppressionActive(true)
        c.setDeviceInteractive(false)

        running = null
        c.disconnect()
        assertTrue(c.ensureConnected())
        assertEquals(
            listOf(DaemonOp.REGISTER_CLIENT, DaemonOp.SET_DEVICE_INTERACTIVE, DaemonOp.SET_STOCK_SUPPRESSION_ACTIVE),
            running!!.ops.toList(),
        )

        // Handed back: the next one leaves the stock panel alone.
        assertTrue(c.resumeStockAssistant())
        c.setDeviceInteractive(true)
        running = null
        c.disconnect()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        assertTrue(c.ensureConnected())
        assertFalse(DaemonOp.SET_STOCK_SUPPRESSION_ACTIVE in running!!.ops)
        c.disconnect()
    }

    /** Bottom screen shows this, and offers Reconnect only while it is false. */
    /** The daemon lives on and keeps what it knew, so a change lost with the socket would leave it wrong. */
    @Test fun aChangeLostWithTheSocketReachesTheSameDaemon() {
        val daemon = FakeDaemon(install).also { running = it }
        val client = client()
        assertTrue(client.ensureConnected())
        client.setStockSuppressionActive(true)
        client.setDeviceInteractive(false)

        daemon.breaksOn = DaemonOp.SET_DEVICE_INTERACTIVE
        client.setDeviceInteractive(true)
        assertTrue(client.isConnected)
        assertEquals(true, daemon.told[DaemonOp.SET_DEVICE_INTERACTIVE])

        daemon.breaksOn = DaemonOp.SET_STOCK_SUPPRESSION_ACTIVE
        client.setStockSuppressionActive(false)
        assertEquals(false, daemon.told[DaemonOp.SET_STOCK_SUPPRESSION_ACTIVE])
        assertEquals(0, launches)

        // It got through, and every "off" starts the stock service, so the next reconnect doesn't say it again.
        daemon.ops.clear()
        daemon.breaksOn = DaemonOp.PING
        client.ping()
        assertTrue(DaemonOp.REGISTER_CLIENT in daemon.ops)
        assertFalse(DaemonOp.SET_STOCK_SUPPRESSION_ACTIVE in daemon.ops)
    }

    /** A new app process knows nothing yet, and "takeover off" would start the stock panel beside this one. */
    @Test fun aNewProcessTellsARunningDaemonNothingByItself() {
        val daemon = FakeDaemon(install).also { running = it }
        assertTrue(client().ensureConnected())
        assertEquals(emptyMap<Int, Boolean>(), daemon.told.toMap())
    }

    @Test fun aKeyboardWithoutItsKeyMapIsInTheBugReport() {
        running = FakeDaemon(install)
        val connection = client().openKeyboard("fi.voima.thor/.Ime", "com.example.board/.Ime")
        assertTrue("it still opens", connection != null)
        connection!!.close()
        assertTrue(PanelEvents.all().any { it.kind == "Keyboard" && "key map" in it.detail })
    }

    /** With the panel closed nothing asks the daemon anything for a long time. */
    @Test fun itsEndIsHeardWithoutARequestAndALostSocketIsNoEnd() {
        val c = client()
        val ends = AtomicInteger()
        assertFalse("no daemon yet", c.watchEnd { ends.incrementAndGet() })

        val daemon = FakeDaemon(install).also { running = it }
        assertTrue(c.ensureConnected())
        assertTrue(c.watchEnd { ends.incrementAndGet() })
        daemon.ops.clear()
        daemon.hangUp()
        waitUntil("the same daemon to be registered with again") { DaemonOp.REGISTER_CLIENT in daemon.ops && c.isConnected }
        timeToGoWrong(100)
        assertEquals(0, ends.get())

        running = null
        daemon.hangUp()
        waitUntil("its end") { ends.get() == 1 }
        assertFalse(c.isConnected)

        running = FakeDaemon(install)
        assertTrue(c.ensureConnected())
        assertTrue(c.watchEnd { ends.incrementAndGet() })
        assertTrue(c.watchEnd(null))
        c.disconnect()
        timeToGoWrong(100)
        assertEquals("nobody wants to know any more", 1, ends.get())
    }

    @Test fun theConnectionFollowsADaemonThatEndsAndComesBack() {
        running = FakeDaemon(install)
        val c = client()
        val seen = mutableListOf<Boolean>()
        kotlinx.coroutines.runBlocking {
            val job = launch(kotlinx.coroutines.Dispatchers.Unconfined) { c.connection.collect { seen += it } }
            assertTrue(c.ensureConnected())
            running = null
            c.disconnect()
            assertTrue(c.ensureConnected())
            job.cancel()
        }
        assertEquals(listOf(false, true, false, true), seen)
        c.disconnect()
    }
}
