package fi.voima.thor.sound

import android.os.Handler
import android.os.IBinder

/** Tells when Android's sound service crashed, and when it should be running again. Used only on [handler]'s thread. */
internal class SoundServiceWatch(private val handler: Handler) {
    private var service: IBinder? = null
    private var onDied: () -> Unit = {}
    private var onBack: () -> Unit = {}
    private val back = Runnable {
        follow()
        onBack()
    }
    private val died = Runnable {
        service = null
        // First, as onDied can end the watching, and that takes it off again.
        handler.postDelayed(back, RESTART_MS)
        onDied()
    }
    private val death = IBinder.DeathRecipient { handler.post(died) }

    fun start(died: () -> Unit, back: () -> Unit) {
        onDied = died
        onBack = back
        follow()
    }

    fun stop() {
        service?.unlinkToDeath(death, 0)
        service = null
        handler.removeCallbacks(died)
        handler.removeCallbacks(back)
    }

    /** Android tells only system apps that the sound service crashed, but any app can follow its binder. */
    private fun follow() {
        service = runCatching {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, "media.audio_flinger") as IBinder?
            binder?.apply { linkToDeath(death, 0) }
        }.getOrNull()
    }

    private companion object {
        /** Time for the sound service to start again and find its outputs. */
        const val RESTART_MS = 3_000L
    }
}
