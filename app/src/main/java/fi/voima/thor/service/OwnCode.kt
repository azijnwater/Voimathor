package fi.voima.thor.service

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.util.Log
import fi.voima.thor.core.TopScreen
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootExec
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Has Android compile Voimathor's code, once for every installed build.
 *
 * Android leaves an app that comes from outside a store uncompiled until it finds an idle night on the charger, and the
 * sleep page's deep sleep holds that work back. Until then its screens miss about twice as many frames.
 *
 * Compiled code counts from the next start of the process. Right after an update that start is made at once, before
 * Voimathor's own work begins. At any other time the code waits for the next start, as a restart would show.
 *
 * Without root, or when it fails or takes longer than [LIMIT_S], everything goes on as before and it isn't tried again for
 * this build. [quiet] is asked first, and a no keeps the try for later.
 */
internal class OwnCode(
    private val pkg: String,
    /** The installed build and firmware: an update of either throws the compiled code away. */
    private val build: String,
    private val prefs: SharedPreferences,
    private val quiet: () -> Boolean,
    private val root: RootExec,
    private val pid: Int = Process.myPid(),
) {
    val tried: Boolean get() = prefs.getString(KEY_TRIED, null) == build

    /** Blocks for a second or so. True when the code is compiled. */
    fun compile(): Boolean {
        if (tried || !quiet()) return false
        // Written first and at once: whatever happens next, this build is never tried again.
        if (!prefs.edit().putString(KEY_TRIED, build).commit()) return false
        val answer = root.exec("timeout $LIMIT_S cmd package compile -m speed -f $pkg 2>&1")
        val done = answer.getOrNull()?.contains("Success") == true
        if (done) Log.i(TAG, "compiled") else Log.w(TAG, "not compiled: ${answer.exceptionOrNull()?.message ?: answer.getOrNull()?.take(200)}")
        return done
    }

    /** Ends this process and has [BootReceiver] called again in a new one. False when root doesn't take the command. */
    fun restart(): Boolean = root.exec(
        "(kill -9 $pid; am broadcast -a android.intent.action.MY_PACKAGE_REPLACED -n $pkg/${BootReceiver::class.java.name}) >/dev/null 2>&1 &",
    ).isSuccess

    companion object {
        const val LIMIT_S = 5
        private const val KEY_TRIED = "tried"
        private const val PREFS = "voima_code"
        private const val TAG = "VoimaCode"
        private const val RESTART_WAIT_MS = 3_000L
        private const val FIRST_LOOK_MS = 60_000L
        private const val NEXT_LOOK_MS = 10 * 60_000L
        private val waiting = AtomicBoolean(false)

        private fun of(context: Context): OwnCode {
            val app = context.applicationContext
            val installed = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime
            return OwnCode(
                pkg = app.packageName,
                build = "$installed ${Build.FINGERPRINT}",
                prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE),
                quiet = {
                    // A closed lid turns the screen off.
                    app.getSystemService(PowerManager::class.java).isInteractive && TopScreen.app(app).let { it.isSuccess && it.getOrNull() == null }
                },
                // A client of its own: power and sleep never wait behind this command.
                root = RootClient(RootClient.shared.transport),
            )
        }

        private fun appOpen(context: Context): Boolean =
            context.getSystemService(ActivityManager::class.java).appTasks.any { runCatching { it.taskInfo.isRunning }.getOrDefault(true) }

        /** After an update, before anything starts: [start] runs in a new process with compiled code, or here when that fails. */
        fun beforeStart(context: Context, start: () -> Unit) {
            val code = runCatching { of(context) }.getOrNull()
            // Opened meanwhile, it stays open, and the code counts from the next start.
            if (code != null && code.compile() && !appOpen(context) && code.restart()) Thread.sleep(RESTART_WAIT_MS)
            start()
        }

        /** For a first install, or an update that found a game open: looks for a quiet moment until it has tried once. */
        fun later(context: Context) {
            if (!waiting.compareAndSet(false, true)) return
            Thread({
                runCatching {
                    val code = of(context)
                    var wait = FIRST_LOOK_MS
                    while (!code.tried) {
                        Thread.sleep(wait)
                        code.compile()
                        wait = NEXT_LOOK_MS
                    }
                }.onFailure { Log.w(TAG, "not compiled", it) }
            }, "voima-code").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
        }
    }
}
