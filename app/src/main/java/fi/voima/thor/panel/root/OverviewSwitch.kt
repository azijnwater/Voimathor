package fi.voima.thor.panel.root

import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Log

/**
 * Android's own switch for "this swipe can't end in recent apps". While it is held, its launcher does everything it always does with a
 * swipe up, but a pause leads back to the app instead of to its menu. So whatever goes wrong with ours, the menu can't come up late.
 *
 * Held for one swipe only, from the moment Android takes the touch: a busy app would ask too late. An app that didn't answer the swipe
 * before gets no such trust, so while it hangs Android's own opens. Android lets go by itself when the helper is gone.
 */
internal class OverviewSwitch(
    private val set: (Boolean) -> Unit,
    /** Android's side of the swipe can still be seen. */
    private val goesOn: () -> Boolean,
    private val later: (Long, () -> Unit) -> Unit,
) {
    private var held = false
    private var finger = false
    /** Counts swipes, so a check of the one before does nothing to this one. */
    private var swipe = 0
    private var answered = true

    @Synchronized fun taken() {
        finger = true
        swipe++
        val trusted = answered
        answered = false
        if (trusted) on()
    }

    private fun on(): Boolean {
        if (!held) held = runCatching { set(true) }.isSuccess
        return held
    }

    /** Also right when the finger has left already: a busy app asks late, and Android's launcher can be later still. */
    @Synchronized fun hold(): Boolean {
        answered = true
        if (!on()) return false
        if (!finger) settle(SETTLE_MS)
        return true
    }

    @Synchronized fun left() {
        if (!finger) return
        finger = false
        if (held) settle(SETTLE_MS)
    }

    /** Android's own may open after all. */
    @Synchronized fun release() {
        if (!held) return
        held = false
        runCatching { set(false) }
    }

    private fun settle(waited: Long) {
        val of = swipe
        later(if (waited == SETTLE_MS) SETTLE_MS else STEP_MS) { check(of, waited) }
    }

    @Synchronized private fun check(of: Int, waited: Long) {
        if (of != swipe || finger || !held) return
        if (waited < MOST_MS && runCatching(goesOn).getOrDefault(false)) settle(waited + STEP_MS) else release()
    }

    companion object {
        /** The launcher decides on its main thread as the finger leaves, and then moves the app for up to 0.35 s. */
        const val SETTLE_MS = 500L
        const val STEP_MS = 100L
        const val MOST_MS = 4_000L
        private const val TAG = "VoimaOverview"
        private const val DISABLE_RECENT = 0x01000000

        val android: OverviewSwitch by lazy {
            val token = Binder()
            val handler = Handler(HandlerThread("voima-overview").apply { isDaemon = true; start() }.looper)
            OverviewSwitch(
                set = { on ->
                    val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "statusbar") as IBinder
                    val bar = Class.forName("com.android.internal.statusbar.IStatusBarService\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
                    runCatching {
                        bar.javaClass.getMethod("disable", Int::class.javaPrimitiveType, IBinder::class.java, String::class.java)
                            .invoke(bar, if (on) DISABLE_RECENT else 0, token, "android")
                    }.onFailure { Log.w(TAG, "switch $on", it) }.getOrThrow()
                },
                goesOn = { RecentTasks.android.overview().showing },
                later = { ms, act -> handler.postDelayed(act, ms) },
            )
        }
    }
}
