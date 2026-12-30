package fi.voima.thor.ui

import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Looper
import android.os.Parcel
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.panel.host.HostTilesContract
import fi.voima.thor.panel.host.ReplayPanelContract
import fi.voima.thor.panel.root.DaemonConnection
import fi.voima.thor.panel.root.DaemonOp
import fi.voima.thor.panel.root.DaemonProtocol
import fi.voima.thor.panel.root.DaemonStatus
import fi.voima.thor.panel.root.PanelDaemonClient
import fi.voima.thor.panel.root.PanelWorkerClient
import fi.voima.thor.panel.root.PayloadWriter
import fi.voima.thor.panel.root.WorkerProtocol
import fi.voima.thor.panel.service.PanelRuntime
import fi.voima.thor.panel.service.ThorPanelService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlinx.coroutines.Job
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The daemon and the worker answer on the thread that asks, up to 3 and 10 s. Both are up here and note who asks, so a
 * control that makes the main thread wait for them names itself.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class HelpersOffMainTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val before = RootClient.shared.transport
    private val main = Looper.getMainLooper().thread
    private val asked = CopyOnWriteArrayList<String>()
    private val shells = CopyOnWriteArrayList<String>()
    private val onMain = CopyOnWriteArrayList<String>()

    private val daemonOps = DaemonOp::class.java.declaredFields.filter { it.type == Int::class.java }
        .associate { it.isAccessible = true; it.getInt(null) to it.name }
    private val workerOps = WorkerProtocol::class.java.declaredFields.filter { it.type == Int::class.java && it.name.startsWith("TX_") }
        .associate { it.isAccessible = true; it.getInt(null) to it.name }

    private val hostDelegateBefore = HostTilesContract.delegate
    private val replayDelegateBefore = ReplayPanelContract.delegate

    @After fun restore() {
        val runtime = PanelRuntime.get(ctx)
        stopOverlayAndWait(runtime)
        HostTilesContract.delegate = hostDelegateBefore
        ReplayPanelContract.delegate = replayDelegateBefore
        runtime.bridge.shutdown()
        RootClient.shared.transport = before
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Hides the panel and waits for every in-flight polling job and queued write to finish. */
    private fun stopOverlayAndWait(runtime: PanelRuntime) {
        val jobs = listOfNotNull(
            PanelRuntime::class.java.getDeclaredField("statusPollJob").apply { isAccessible = true }.get(runtime) as? Job,
            runtime.telemetry.javaClass.getDeclaredField("fpsJob").apply { isAccessible = true }.get(runtime.telemetry) as? Job,
            runtime.telemetry.javaClass.getDeclaredField("metricsJob").apply { isAccessible = true }.get(runtime.telemetry) as? Job,
        )
        runtime.onOverlayVisibilityChanged(false)
        val flushed = CountDownLatch(1)
        runtime.prefs.writeAsync { flushed.countDown() }
        assertTrue("panel writes did not flush", flushed.await(20, TimeUnit.SECONDS))
        fi.voima.thor.waitUntil("panel polling jobs to stop", seconds = 5, pollMs = 10, between = shadowOf(Looper.getMainLooper())::idle) {
            jobs.all { it.isCompleted }
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun note(what: String) {
        asked += what
        if (Thread.currentThread() !== main) return
        val caller = main.stackTrace.firstOrNull { "fi.voima" in it.className && ".panel.root." !in it.className && "HelpersOffMain" !in it.className }
        onMain += "$what <- ${caller?.className?.substringAfterLast('.')}.${caller?.methodName}"
    }

    private inner class Worker : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            note(workerOps[code] ?: "worker $code")
            reply?.writeNoException()
            if (code == WorkerProtocol.TX_GET_GAME_FPS) reply?.writeFloat(57f)
            else reply?.writeInt(if (code == WorkerProtocol.TX_PING) WorkerProtocol.PROTOCOL_VERSION else 1)
            return true
        }
    }

    /** Answers inside the caller's own write, so the thread that asks is the thread that is noted. */
    private inner class Daemon {
        private var reply: InputStream = ByteArrayInputStream(ByteArray(0))

        fun connection() = DaemonConnection(
            object : InputStream() {
                override fun read() = reply.read()
                override fun read(b: ByteArray, off: Int, len: Int) = reply.read(b, off, len)
            },
            object : OutputStream() {
                override fun write(b: Int) = throw UnsupportedOperationException()
                override fun write(b: ByteArray, off: Int, len: Int) {
                    val header = ByteBuffer.wrap(b, off, len).order(ByteOrder.LITTLE_ENDIAN)
                    val op = header.getInt()
                    val id = header.getInt()
                    note(daemonOps[op] ?: "daemon $op")
                    val body = when (op) {
                        DaemonOp.REGISTER_CLIENT -> PayloadWriter().writeI32(DaemonProtocol.PROTOCOL_VERSION).writeString(install)
                        DaemonOp.PING -> PayloadWriter().writeI32(DaemonProtocol.PROTOCOL_VERSION).writeI32(1)
                        DaemonOp.GET_SYSTEM_PROP -> PayloadWriter().writeString("")
                        DaemonOp.READ_FILE -> PayloadWriter().writeString("1000")
                        DaemonOp.READ_FILES_BATCH -> PayloadWriter().also { reply ->
                            repeat(header.getInt(off + DaemonProtocol.HEADER_SIZE)) { reply.writeBool(true).writeString("1000") }
                        }
                        else -> PayloadWriter().writeBool(op != DaemonOp.IS_STOCK_ASSISTANT_ACTIVE)
                    }.toByteArray()
                    reply = ByteArrayInputStream(
                        PayloadWriter().writeI32(id).writeI32(DaemonStatus.OK).writeI32(body.size).toByteArray() + body,
                    )
                }
            },
        ) {}
    }

    private val install = ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime.toString()

    /** Both helpers up and registered, asked for off the main thread as the service does. */
    private fun runtimeWithHelpers(): PanelRuntime {
        RootClient.shared.transport = RootTransport { command ->
            // Tests before this one leave retries behind: for the Wi-Fi logger, up to 35 s long, and for a helper that ran
            // from their own data folder.
            val leftBehind = "cnss_diag" in command || ("helper.sh" in command && ctx.filesDir.path !in command)
            if (!leftBehind) shells += command
            if ("worker" in command) PanelWorkerClient.onBinderReceived(Worker())
            null
        }
        val runtime = PanelRuntime.get(ctx)
        val connect: (Int) -> DaemonConnection? = { Daemon().connection() }
        PanelDaemonClient::class.java.getDeclaredField("connect").apply { isAccessible = true }.set(runtime.bridge.daemon, connect)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        val up = CountDownLatch(1)
        runtime.prefs.writeAsync {
            runtime.bridge.initialize(true)
            runtime.bridge.worker.ensureConnected()
            up.countDown()
        }
        assertTrue(up.await(20, TimeUnit.SECONDS))
        assertTrue("daemon", runtime.bridge.isDaemonConnected)
        assertTrue("worker", runtime.bridge.worker.isConnected)
        return runtime
    }

    private fun waitsOf(runtime: PanelRuntime, steps: Map<String, () -> Unit>): Map<String, List<String>> {
        shadowOf(Looper.getMainLooper()).idle()
        return steps.mapValues { (_, act) ->
            onMain.clear()
            act()
            val written = CountDownLatch(1)
            runtime.prefs.writeAsync { written.countDown() }
            assertTrue(written.await(20, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
            onMain.toList()
        }.filterValues { it.isNotEmpty() }
    }

    @Test fun noPanelControlWaitsForAHelperOnTheMainThread() {
        fi.voima.thor.dual.HostPanelTiles.install(ctx)
        fi.voima.thor.dual.ReplayPanel.install(ctx)
        val runtime = runtimeWithHelpers()
        val found = waitsOf(runtime, panelControls(runtime))
        assertTrue("the controls reached a helper only ${asked.size} times: $asked", asked.size >= 40)
        assertEquals(emptyMap<String, List<String>>(), found)
    }

    /** Beside a game the panel may read from the helpers, but not start a shell for it, and closed it does nothing. */
    @Test fun anOpenPanelStartsNoShellsAndAClosedOneAsksNothing() {
        val runtime = runtimeWithHelpers()
        fun during(ms: Long, act: () -> Unit) {
            asked.clear()
            shells.clear()
            act()
            val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ms)
            // The panel asks for its readings on its own threads, by the real clock.
            while (System.nanoTime() < end) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(15)
            }
        }
        asked.clear()
        shells.clear()
        runtime.prepareForOverlayOpen(forcedTab = 1)
        runtime.onOverlayVisibilityChanged(true)
        fi.voima.thor.waitUntil("panel readings", seconds = 5, pollMs = 15, between = shadowOf(Looper.getMainLooper())::idle) {
            "READ_FILES_BATCH" in asked && "TX_GET_GAME_FPS" in asked
        }
        assertEquals(emptyList<String>(), shells.toList())

        stopOverlayAndWait(runtime)
        during(500) {}
        assertEquals(emptyList<String>(), asked.toList() + shells)
    }

    @Test fun theServiceWaitsForAHelperOnlyAroundScreenBroadcasts() {
        val runtime = runtimeWithHelpers()
        val service = org.robolectric.Robolectric.buildService(ThorPanelService::class.java)
        fi.voima.thor.panel.service.DirectBootOnboarding.setDone(ctx, true)
        fun key(down: Boolean) {
            val event = Intent(ctx, ThorPanelService::class.java).setAction(ThorPanelService.ACTION_HARDWARE_KEY)
                .putExtra(ThorPanelService.EXTRA_KEY_ACTION_DOWN, down)
            service.get().onStartCommand(event, 0, 2)
        }
        try {
            val found = waitsOf(runtime, mapOf(
                "create" to { service.create() },
                "start" to { service.startCommand(0, 1) },
                "key down" to { key(true) },
                "key up" to { key(false) },
                "key down again" to { key(true) },
                "key up again" to { key(false) },
                "screen off" to { ctx.sendOrderedBroadcast(Intent(Intent.ACTION_SCREEN_OFF), null) },
                "screen on" to { ctx.sendOrderedBroadcast(Intent(Intent.ACTION_SCREEN_ON), null) },
                "volume" to { ctx.sendBroadcast(Intent("android.media.VOLUME_CHANGED_ACTION")) },
            ))
            // Android 13 delivers these one app at a time, so the stock panel is thawed before it and frozen after it.
            assertEquals(setOf("screen off", "screen on"), found.keys)
            assertEquals(setOf("SET_STOCK_FROZEN_FOR_BROADCAST"), found.values.flatten().map { it.substringBefore(" <-") }.toSet())
        } finally {
            service.destroy()
            fi.voima.thor.panel.service.DirectBootOnboarding.setDone(ctx, false)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
