package fi.voima.thor.panel.root

import android.content.Context
import android.os.Binder
import android.os.Bundle
import android.os.DeadObjectException
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.os.Process
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.helper.FakeClock
import fi.voima.thor.core.helper.FakeDevice
import fi.voima.thor.core.helper.Helper
import fi.voima.thor.core.helper.Request
import fi.voima.thor.core.helper.noInput
import fi.voima.thor.core.helper.quietLights
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.power.overlay.WindowSpec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBinder
import org.robolectric.shadows.ShadowSystemClock
import java.lang.reflect.Proxy
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Windows opened through the real session proxy, worker client and relays. Only the system's window session and the start
 * of the two root processes are fakes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class HelperWindowRelayTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val session = Session()
    private val workers = CopyOnWriteArrayList<Relayer>()
    private var onWorkerStart: () -> Unit = {}
    private val client = PanelWorkerClient(ctx, RootClient(transport = {
        onWorkerStart()
        Relayer("worker").also { workers += it; PanelWorkerClient.onBinderReceived(it) }
        null
    }))
    private val windows: Any = WindowSessionProxy.relayed(
        Class.forName("android.view.IWindowSession\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, session) as IInterface,
        client,
    )

    init {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
    }

    @After fun clear() {
        client.shutdown()
        HelperRelay.live?.let(HelperRelay::drop)
    }

    /** The system's side: takes a window once, whoever brings it. */
    private class Session : Binder() {
        val added = CopyOnWriteArrayList<IBinder>()
        val threads = CopyOnWriteArrayList<String>()
        @Volatile var whileAdding: () -> Unit = {}

        init {
            attachInterface(null, WindowSessionRelay.SESSION_DESCRIPTOR)
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            data.enforceInterface(WindowSessionRelay.SESSION_DESCRIPTOR)
            val window = data.readStrongBinder()
            val result = if (window in added) DUPLICATE_ADD else 0
            if (result == 0) added += window
            whileAdding()
            reply?.writeNoException()
            reply?.writeInt(result)
            return true
        }
    }

    /** A root process: the real [HelperWindowRelay], and for the worker the handshake around it. */
    private inner class Relayer(val name: String, codes: Set<Int> = WindowSessionRelay.addCodes) : Binder() {
        private val relay = HelperWindowRelay(Process.myUid(), codes)
        private var death: IBinder.DeathRecipient? = null
        @Volatile var alive = true
        @Volatile var afterAdd: () -> Unit = {}
        val asked = CopyOnWriteArrayList<Int>()
        /** Holds the answer to a ping back, as a process that hangs does. */
        @Volatile var hangs: CountDownLatch? = null

        override fun pingBinder(): Boolean {
            hangs?.await(30, TimeUnit.SECONDS)
            return alive
        }

        override fun isBinderAlive() = alive
        override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) {
            if (!alive) throw DeadObjectException()
            death = recipient
        }

        fun die(heard: Boolean = true) {
            alive = false
            if (heard) death?.binderDied()
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            asked += code
            if (!alive) throw DeadObjectException()
            if (code == WorkerProtocol.TX_WINDOW_SESSION_TRANSACT) {
                val ok = relay.transact(code, data, reply, flags)
                afterAdd()
                if (!alive) throw DeadObjectException()
                return ok
            }
            reply?.writeNoException()
            reply?.writeInt(if (code == WorkerProtocol.TX_PING) WorkerProtocol.PROTOCOL_VERSION else 1)
            return true
        }
    }

    private fun helperUp(codes: Set<Int> = WindowSessionRelay.addCodes) =
        Relayer("helper", codes).also { assertTrue(HelperRelay.onReceived(it)) }

    /** WindowManagerGlobal's own call. Returns the system's answer: 0 is added. */
    private fun open(title: String = "VoimathorPanelOverlay", window: IBinder = Binder()): Int {
        val add = windows.javaClass.methods.first { it.name == "addToDisplayAsUser" }
        val iWindow = Class.forName("android.view.IWindow")
        val args = add.parameterTypes.map { type ->
            when {
                type == iWindow -> Proxy.newProxyInstance(iWindow.classLoader, arrayOf(iWindow)) { _, m, _ -> if (m.name == "asBinder") window else null }
                type == WindowManager.LayoutParams::class.java -> WindowManager.LayoutParams(2021).apply { this.title = title }
                type == Int::class.javaPrimitiveType -> 0
                type.isArray -> java.lang.reflect.Array.newInstance(type.componentType!!, 0)
                else -> null
            }
        }
        return add.invoke(windows, *args.toTypedArray()) as Int
    }

    @Test fun anOpeningWithTheHelperWaitsForNoWorker() {
        assertEquals(0, open())
        assertEquals("starts waited for without the helper", 1, workers.size)
        client.shutdown()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))

        val helper = helperUp()
        val window = Binder()
        assertEquals(0, open(window = window))
        assertEquals("starts waited for with the helper", 1, workers.size)
        assertEquals(listOf(WorkerProtocol.TX_WINDOW_SESSION_TRANSACT), helper.asked)
        assertSame(window, session.added.last())
    }

    /** Only the worker can hide a notice from captures, and it has to be there before the first frame. */
    @Test fun aNoticeStillGoesThroughTheWorker() {
        val helper = helperUp()
        assertEquals(0, open(title = WindowSpec.banner(0).title))
        assertEquals(1, workers.size)
        assertTrue(helper.asked.isEmpty())
    }

    @Test fun aHelperThatDiesBeforeTheAddLeavesItToTheWorker() {
        val helper = helperUp()
        helper.die(heard = false)
        assertEquals(0, open())
        assertTrue(helper.asked.isEmpty())
        assertEquals(1, workers.size)
        assertEquals(1, session.added.size)
    }

    @Test fun aHelperThatHangsLeavesItToTheWorker() {
        val release = CountDownLatch(1)
        val helper = helperUp().apply { hangs = release }
        try {
            assertEquals(0, open())
            assertTrue(helper.asked.isEmpty())
            assertEquals(1, workers.size)
        } finally {
            release.countDown()
        }
        helper.hangs = null
        assertEquals(0, open())
        assertEquals("asked again once it answers", 1, helper.asked.size)
    }

    /** As with a worker that dies there: Android says the window exists, and the panel falls back to a new one of type 2038. */
    @Test fun aHelperThatDiesHalfwayDoesNotHangTheOpening() {
        val helper = helperUp()
        helper.afterAdd = { helper.die(heard = false) }
        assertEquals(DUPLICATE_ADD, open())
        assertEquals(1, workers.size)
        assertNull("the dead helper is not asked again", HelperRelay.live)
        assertEquals(0, open())
        assertEquals(1, helper.asked.size)
    }

    @Test fun aNewHelperReplacesTheOldWhoseDeathIsHeardLater() {
        val old = helperUp()
        val new = helperUp()
        old.die()
        assertSame(new, HelperRelay.live)
        assertEquals(0, open())
        assertEquals(1, new.asked.size)
        assertTrue(workers.isEmpty())
    }

    @Test fun aHelperThatIsDeadOnArrivalIsNotTaken() {
        val dead = Relayer("helper").apply { alive = false }
        assertFalse(HelperRelay.onReceived(dead))
        assertNull(HelperRelay.live)
    }

    @Test fun aRefusingHelperLeavesItToTheWorker() {
        helperUp(codes = emptySet())
        assertEquals(0, open())
        assertEquals(1, workers.size)
    }

    @Test fun aThrowingHelperLeavesItToTheWorker() {
        helperUp().afterAdd = { throw OutOfMemoryError("helper") }
        session.added.clear()
        open()
        assertEquals(1, workers.size)
        assertTrue(workers.single().asked.contains(WorkerProtocol.TX_WINDOW_SESSION_TRANSACT))
    }

    @Test fun twoWindowsAtOnceBothGoThroughTheHelper() {
        helperUp()
        val both = CountDownLatch(2)
        session.whileAdding = { both.countDown(); assertTrue(both.await(10, TimeUnit.SECONDS)) }
        val pool = Executors.newFixedThreadPool(2)
        try {
            assertEquals(listOf(0, 0), List(2) { pool.submit<Int> { open() } }.map { it.get(20, TimeUnit.SECONDS) })
        } finally {
            pool.shutdownNow()
        }
        assertTrue(workers.isEmpty())
    }

    /** Power and lights are switched off: the helper goes for good, and windows open as they did without one. */
    @Test fun anOpeningAfterTheHelperHandedBackUsesTheWorker() {
        helperUp().die()
        assertNull(HelperRelay.live)
        assertEquals(0, open())
        assertEquals(1, workers.size)
    }

    @Test fun aHelperThatConnectsDuringAnOpeningServesTheNextOne() {
        lateinit var late: Relayer
        onWorkerStart = { late = helperUp() }
        assertEquals(0, open())
        assertEquals(1, workers.size)
        assertTrue(late.asked.isEmpty())
        assertEquals(0, open())
        assertEquals(1, workers.size)
        assertEquals(1, late.asked.size)
    }

    @Test fun theLidClosingDuringAnOpeningStartsNoWorker() {
        helperUp()
        session.whileAdding = { client.setInteractive(false) }
        assertEquals(0, open())
        assertTrue(workers.isEmpty())
    }

    @Test fun aWorkerKilledForMemoryIsNotStartedForAWindow() {
        assertTrue(client.ensureConnected() != null)
        workers.single().die()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        helperUp()
        assertEquals(0, open())
        assertEquals(1, workers.size)
    }

    /** The fan and the temperature checks are in the same process, and a window call can hang in Android for good. */
    @Test fun aWindowCallThatHangsLeavesTheFanAlone() {
        val hung = CountDownLatch(1)
        val release = CountDownLatch(1)
        session.whileAdding = { hung.countDown(); release.await(30, TimeUnit.SECONDS) }
        helperUp()
        val opening = Thread { open() }.apply { isDaemon = true; start() }
        val fan = Executors.newSingleThreadExecutor()
        try {
            assertTrue(hung.await(10, TimeUnit.SECONDS))
            val device = FakeDevice()
            val helper = Helper(device, { null }, FakeClock().now, quietLights(), noInput)
            fan.submit {
                assertEquals("ok", helper.handle(Request.Fan(40).encode()))
                repeat(3) { helper.tick() }
            }.get(10, TimeUnit.SECONDS)
            assertTrue(device.writes().toString(), device.writes().isNotEmpty())
            assertTrue(opening.isAlive)
        } finally {
            release.countDown()
            fan.shutdownNow()
            opening.join(10_000)
        }
    }

    /** An Error that leaves onTransact ends an Android process, and the fan with it. */
    @Test fun nothingLeavesTheHelpersBinderAsAnException() {
        val relay = HelperWindowRelay(Process.myUid(), WindowSessionRelay.addCodes)
        val bad = object : Binder() {
            override fun getInterfaceDescriptor() = WindowSessionRelay.SESSION_DESCRIPTOR
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = throw StackOverflowError()
        }
        val data = Parcel.obtain().apply { writeInterfaceToken(WindowSessionRelay.SESSION_DESCRIPTOR) }
        val add = WindowSessionRelay.addCodes.first()
        assertEquals(false, WindowSessionRelay.send(relay, bad, add, data, Parcel.obtain(), 0))
        val garbage = Parcel.obtain().apply { writeInt(7) }
        assertFalse(relay.transact(WorkerProtocol.TX_WINDOW_SESSION_TRANSACT, garbage, Parcel.obtain(), 0))
    }

    @Test fun theHelperServesTheAppAloneAndNoOtherCalls() {
        val relay = HelperWindowRelay(Process.myUid() + 1, WindowSessionRelay.addCodes)
        val data = Parcel.obtain().apply { writeInterfaceToken(WindowSessionRelay.SESSION_DESCRIPTOR) }
        val add = WindowSessionRelay.addCodes.first()
        assertNull(WindowSessionRelay.send(relay, session, add, data, Parcel.obtain(), 0))
        assertTrue(session.added.isEmpty())
        val own = HelperWindowRelay(Process.myUid(), WindowSessionRelay.addCodes)
        for (code in listOf(WorkerProtocol.TX_PING, WorkerProtocol.TX_SHUTDOWN, WorkerProtocol.TX_PUT_SETTING)) {
            val ask = Parcel.obtain().apply { writeInterfaceToken(WorkerProtocol.DESCRIPTOR) }
            assertFalse(own.transact(code, ask, Parcel.obtain(), 0))
        }
    }

    @Test fun theProviderTakesTheRelayFromRootAndFromNoOtherApp() {
        val provider = PanelBinderProvider()
        val helper = Relayer("helper")
        val extras = Bundle().apply { putBinder(PanelBinderProvider.EXTRA_BINDER, helper) }
        ShadowBinder.setCallingUid(10_999)
        assertThrows(SecurityException::class.java) { provider.call(PanelBinderProvider.METHOD_REGISTER_HELPER, null, extras) }
        assertNull(HelperRelay.live)
        ShadowBinder.setCallingUid(0)
        assertTrue(provider.call(PanelBinderProvider.METHOD_REGISTER_HELPER, null, extras).getBoolean(PanelBinderProvider.EXTRA_ACCEPTED))
        assertSame(helper, HelperRelay.live)
    }

    private companion object {
        /** WindowManagerGlobal.ADD_DUPLICATE_ADD */
        const val DUPLICATE_ADD = -5
    }
}
