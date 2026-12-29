package fi.voima.thor.power.gyro

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.util.Log
import fi.voima.thor.core.Thor
import fi.voima.thor.core.helper.HelperClient
import fi.voima.thor.core.helper.HelperOwner
import fi.voima.thor.core.helper.HelperStatus
import fi.voima.thor.power.facade.VoimaPower
import fi.voima.thor.power.store.PowerSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Pure lifecycle decision for per-game gyro aiming: starts the helper and sensor only while a game with gyro aiming
 * enabled is in the foreground and the screen is on, and stops cleanly otherwise so it costs nothing when off.
 */
internal class GyroLifecycle(
    private val startHelper: () -> Unit,
    private val stopHelper: () -> Unit,
    private val startFeed: (GyroConfig) -> String?,
    private val stopFeed: () -> Unit,
    private val scheduleRetry: (() -> Unit) -> Unit = {},
) {
    private var foregroundPkg: String? = null
    private var screenOn: Boolean = true
    private var settings: PowerSettings = PowerSettings()
    private var helperUp: Boolean = false
    private var helperConnection: Int = -1

    private var holdingHelper: Boolean = false
    private var running: GyroConfig? = null
    private var runningConnection: Int = -1
    private var startRetries: Int = 0

    @Synchronized fun onForegroundApp(pkg: String?) {
        if (pkg == foregroundPkg) return
        foregroundPkg = pkg
        startRetries = 0
        reconcile()
    }

    @Synchronized fun onScreen(on: Boolean) {
        if (on == screenOn) return
        screenOn = on
        startRetries = 0
        reconcile()
    }

    @Synchronized fun onSettings(next: PowerSettings) {
        if (next.perGame == settings.perGame && next.games == settings.games) return
        settings = next
        startRetries = 0
        reconcile()
    }

    @Synchronized fun onHelperStatus(status: HelperStatus) {
        val up = status as? HelperStatus.Up
        helperUp = up != null
        helperConnection = up?.connection ?: -1
        if (!helperUp && running != null) {
            stopFeed()
            running = null
            runningConnection = -1
        }
        startRetries = 0
        reconcile()
    }

    @Synchronized fun retryStart() {
        reconcile()
    }

    @Synchronized fun stopAll() {
        startRetries = 0
        if (running != null) {
            stopFeed()
            running = null
            runningConnection = -1
        }
        if (holdingHelper) {
            holdingHelper = false
            stopHelper()
        }
    }

    private fun wanted(): GyroConfig? {
        if (!screenOn || !settings.perGame) return null
        val pkg = foregroundPkg ?: return null
        return settings.games[pkg]?.gyro?.takeIf { it.active }?.normalized()
    }

    private fun reconcile() {
        val want = wanted()
        if (want == null) {
            stopAll()
            return
        }
        if (!holdingHelper) {
            holdingHelper = true
            startHelper()
        }
        if (!helperUp) return
        if (running == want && runningConnection == helperConnection) return
        val err = startFeed(want)
        if (err == null) {
            running = want
            runningConnection = helperConnection
            startRetries = 0
        } else {
            running = null
            runningConnection = -1
            runCatching { Log.w(TAG, "gyro did not start: $err") }
            // AYN's mapping service briefly destroys and recreates the gamepad on a per-game layout switch.
            if (startRetries < MAX_START_RETRIES) {
                startRetries++
                scheduleRetry { retryStart() }
            }
        }
    }

    private companion object {
        const val TAG = "VoimaGyro"
        const val MAX_START_RETRIES = 6
    }
}

/** App-wide coordinator for per-game gyro aiming. Does nothing until a game with gyro aiming is in front. */
object GyroController {
    @Volatile private var instance: Host? = null

    fun onForegroundAppChanged(context: Context, pkg: String?) {
        if (!Thor.supported()) return
        val host = host(context)
        host.lifecycle.onForegroundApp(pkg)
    }

    private fun host(context: Context): Host = instance ?: synchronized(this) {
        instance ?: Host(context.applicationContext).also { instance = it }
    }

    private class Host(app: Context) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val client = HelperClient.of(app)
        private val feed = GyroFeed(app, client)
        private val pm = app.getSystemService(PowerManager::class.java)
        private var retryJob: Job? = null

        val lifecycle = GyroLifecycle(
            startHelper = { client.start(HelperOwner.GYRO) },
            stopHelper = {
                retryJob?.cancel()
                retryJob = null
                client.stop(HelperOwner.GYRO)
            },
            startFeed = { cfg ->
                feed.start(
                    speed = cfg.sensitivity,
                    flip = cfg.invertY,
                    hold = if (cfg.mode == GyroMode.WHILE_HELD) cfg.hold.code else null,
                )
            },
            stopFeed = { feed.stop() },
            scheduleRetry = { action ->
                retryJob?.cancel()
                retryJob = scope.launch {
                    delay(350L)
                    action()
                }
            },
        )

        init {
            lifecycle.onScreen(pm?.isInteractive != false)
            lifecycle.onSettings(VoimaPower.of(app).store.value)
            val screenFilter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            app.registerReceiver(
                object : BroadcastReceiver() {
                    override fun onReceive(c: Context, intent: Intent) {
                        lifecycle.onScreen(pm?.isInteractive != false)
                    }
                },
                screenFilter,
                Context.RECEIVER_NOT_EXPORTED,
            )
            scope.launch {
                VoimaPower.of(app).store.state.collect { lifecycle.onSettings(it) }
            }
            scope.launch {
                client.status(HelperOwner.GYRO).collect { lifecycle.onHelperStatus(it) }
            }
        }
    }
}
