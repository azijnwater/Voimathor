package fi.voima.thor.sleep

import android.content.Context
import android.content.SharedPreferences

/** Commands to BasicSync and waits for its reports, on the calling thread. */
class BasicSyncLink(
    private val broadcaster: Broadcaster,
    val states: BasicSyncStates,
    private val now: () -> Long,
    private val pause: Pause,
) {
    fun send(action: String): Boolean = broadcaster.send(BasicSync.PACKAGE, action)

    /** The first report heard from now on that [accept]s, asking for one every second, or null after [timeoutMs]. */
    fun await(timeoutMs: Long, accept: (BasicSyncState) -> Boolean = { true }): BasicSyncState? {
        val mark = states.mark()
        val start = now()
        var nextRequest = start
        while (true) {
            states.since(mark)?.takeIf(accept)?.let { return it }
            if (now() - start >= timeoutMs) return null
            if (now() >= nextRequest) {
                send(BasicSync.REQUEST_STATE)
                nextRequest = now() + REQUEST_EVERY_MS
            }
            pause.ms(POLL_MS)
        }
    }

    companion object {
        const val REQUEST_EVERY_MS = 1_000L
        const val POLL_MS = 100L
    }
}

enum class SyncEnd { SYNCED, NO_NETWORK, NOT_STARTED, TIMED_OUT, CANCELLED }

/**
 * One BasicSync sync (section 9): wait for a validated network, START, wait until finished, STOP. STOP is sent
 * however it ends, so BasicSync is always left manually stopped. [cancelled] is checked at least once a second.
 */
class BasicSyncRun(
    private val link: BasicSyncLink,
    private val network: NetworkCheck,
    private val wakeLock: WakeLock,
    private val now: () -> Long,
    private val pause: Pause,
) {
    fun run(cancelled: () -> Boolean): SyncEnd {
        val lock = wakeLock.hold(LOCK_MS)
        try {
            return sync(cancelled).also { link.send(BasicSync.STOP) }
        } finally {
            lock.cancel()
        }
    }

    private fun sync(cancelled: () -> Boolean): SyncEnd {
        val waitFrom = now()
        while (!network.validated()) {
            if (cancelled()) return SyncEnd.CANCELLED
            if (now() - waitFrom >= NETWORK_WAIT_MS) return SyncEnd.NO_NETWORK
            pause.ms(POLL_MS)
        }
        if (cancelled()) return SyncEnd.CANCELLED
        if (!link.send(BasicSync.START)) return SyncEnd.NOT_STARTED
        val start = now()
        var started = false
        var finishedSince: Long? = null
        while (true) {
            val mark = link.states.mark()
            link.send(BasicSync.REQUEST_STATE)
            pause.ms(POLL_MS)
            if (cancelled()) return SyncEnd.CANCELLED
            val state = link.states.since(mark)
            if (state?.mode == BasicSyncMode.STARTED || state?.run == RunState.RUNNING) started = true
            if (state?.finished == true) {
                val since = finishedSince ?: now().also { finishedSince = it }
                if (now() - since >= STABLE_MS) return SyncEnd.SYNCED
            } else {
                finishedSince = null
            }
            if (!started && now() - start >= START_WAIT_MS) return SyncEnd.NOT_STARTED
            if (now() - start >= CAP_MS) return SyncEnd.TIMED_OUT
        }
    }

    companion object {
        const val POLL_MS = 1_000L
        const val NETWORK_WAIT_MS = 60_000L
        const val STABLE_MS = 3_000L
        /** BasicSync must report it started within this, or the sync ends as "BasicSync did not start". */
        const val START_WAIT_MS = 30_000L
        const val CAP_MS = 10 * 60_000L
        const val LOCK_MS = 11 * 60_000L
    }
}

/**
 * The mode BasicSync had when "Sync before sleep and after wake" took effect, given back when it stops. Null means
 * nothing captured.
 */
interface SyncModeStore {
    fun load(): BasicSyncMode?
    fun save(mode: BasicSyncMode?)
}

class PrefsSyncModeStore(private val prefs: SharedPreferences) : SyncModeStore {
    override fun load() = BasicSyncMode.of(prefs.getString(KEY, null))
    override fun save(mode: BasicSyncMode?) {
        prefs.edit().putString(KEY, mode?.wire).commit()
    }

    companion object {
        private const val KEY = "give_back_mode"

        fun open(context: Context) =
            PrefsSyncModeStore(context.applicationContext.getSharedPreferences("voima_sleep_sync", Context.MODE_PRIVATE))
    }
}
