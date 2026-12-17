package fi.voima.thor.core

import android.content.Context
import fi.voima.thor.core.settings.VoimaSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The runtime hub for what Voimathor itself owns: its settings and a serial worker for root work. CPU/GPU caps, the
 * fan, Auto and per-game settings belong to power (power/facade/VoimaPower.kt); sleep and wake to sleep
 * (sleep/VoimaSleep.kt). Root work runs on one serial worker so the main thread never blocks.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VoimaCore private constructor(private val app: Context) {
    val settings: VoimaSettings get() = VoimaSettings.get(app)
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /** Runs [block] on the serial root worker. */
    fun io(block: suspend () -> Unit) { worker.launch { block() } }

    companion object {
        @Volatile private var instance: VoimaCore? = null
        @Volatile private var instanceApp: Context? = null
        fun get(context: Context): VoimaCore {
            val app = context.applicationContext
            instance?.takeIf { instanceApp === app }?.let { return it }
            return synchronized(this) {
                instance?.takeIf { instanceApp === app } ?: VoimaCore(app).also {
                    instance = it
                    instanceApp = app
                }
            }
        }
    }
}
