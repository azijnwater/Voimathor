package fi.voima.thor.panel.root

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Adds type 2021 windows for the app from the root helper, which runs already, so that opening one doesn't wait for a
 * new [PanelWorkerMain]. It speaks the worker's [WorkerProtocol.TX_WINDOW_SESSION_TRANSACT] and nothing else.
 *
 * The helper also drives the fan. So this keeps no state, takes no lock and runs only on Binder's own threads: a call
 * that hangs in Android holds one of those and nothing the fan needs. Nothing may leave [onTransact] as an exception,
 * because an Error there ends the process.
 */
internal class HelperWindowRelay(
    private val appUid: Int,
    private val allowedCodes: Set<Int> = WindowSessionRelay.addCodes,
) : Binder() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = try {
        if (code != WorkerProtocol.TX_WINDOW_SESSION_TRANSACT || getCallingUid() != appUid) {
            false
        } else {
            data.enforceInterface(WorkerProtocol.DESCRIPTOR)
            WindowSessionRelay.forward(data.readStrongBinder(), data.readInt(), data.readInt(), data, reply, allowedCodes)
            true
        }
    } catch (t: Throwable) {
        runCatching { Log.w(TAG, "Window call failed", t) }
        false
    }

    companion object {
        private const val TAG = "HelperWindowRelay"

        /** Helper side. Returns at once: the system and the app are waited for on a thread of its own. */
        fun offer(appUid: Int) {
            runCatching {
                Thread({
                    runCatching {
                        if (WindowSessionRelay.addCodes.isEmpty()) error("no window transactions found")
                        val taken = BinderHandoff.deliver(HelperWindowRelay(appUid), PanelBinderProvider.METHOD_REGISTER_HELPER)
                        Log.i(TAG, if (taken) "The app opens its windows through this helper" else "The app didn't take the window relay")
                    }.onFailure { Log.w(TAG, "No window relay; windows wait for the panel worker", it) }
                }, "helper-window-relay").apply { isDaemon = true; start() }
            }
        }
    }
}

/** App side: the relay of the helper that runs now. */
internal object HelperRelay {
    private const val ANSWER_MS = 200L
    private val current = AtomicReference<IBinder?>(null)

    val live: IBinder? get() = current.get()?.takeIf { it.isBinderAlive }

    /**
     * [live], when it answers right now. Windows open on the main thread and a Binder call has no time limit, so a helper
     * that hangs would freeze the panel until the app replaces it, about 35 s later.
     */
    fun answering(): IBinder? {
        val helper = live ?: return null
        val answered = CountDownLatch(1)
        Thread({ if (runCatching { helper.pingBinder() }.getOrDefault(false)) answered.countDown() }, "helper-ping")
            .apply { isDaemon = true; start() }
        return helper.takeIf { answered.await(ANSWER_MS, TimeUnit.MILLISECONDS) }
    }

    /** A new helper replaces the one before it, whose death may only be heard later. */
    fun onReceived(binder: IBinder): Boolean {
        current.set(binder)
        return runCatching { binder.linkToDeath({ drop(binder) }, 0) }.onFailure { drop(binder) }.isSuccess
    }

    fun drop(binder: IBinder) {
        current.compareAndSet(binder, null)
    }
}
