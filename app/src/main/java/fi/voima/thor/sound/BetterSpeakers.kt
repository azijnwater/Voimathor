package fi.voima.thor.sound

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow

enum class SpeakersState { OFF, OTHER_OUTPUT, ON, OTHER_APP, FAILED }

/** Android's sound service as [BetterSpeakers] needs it. Calls and callbacks are all on one thread. */
interface SpeakerSound {
    fun otherAppInstalled(): Boolean

    /** True while games and media play on the built-in speakers and nowhere else. */
    fun onSpeakers(): Boolean

    /**
     * [changed]: the output or the installed apps may have changed. [died]: the sound service crashed just now. [back]: it
     * should be running again.
     */
    fun watch(changed: () -> Unit, died: () -> Unit, back: () -> Unit)
    fun unwatch()

    /** [control] tells when another app takes the effect or gives it back. Throws when Android refuses the effect. */
    fun open(control: (Boolean) -> Unit): SpeakerEffect
}

interface SpeakerEffect {
    /** False when another app had the effect already: this one then only waits for it. */
    val ours: Boolean
    fun close()
}

/** Decides when the speakers' effect is on. */
class BetterSpeakers(private val sound: SpeakerSound, private val state: MutableStateFlow<SpeakersState>) {
    private var effect: SpeakerEffect? = null
    private var cameBack = false

    /** The sound service crashed and isn't back yet: what it says about outputs is wrong, and it may refuse the effect. */
    private var down = false

    fun turnOn() {
        cameBack = false
        down = false
        state.value = SpeakersState.OTHER_OUTPUT
        sound.watch(::check, ::died, ::back)
        check()
    }

    fun turnOff() = stop(SpeakersState.OFF)

    fun check() {
        if (down || state.value == SpeakersState.OFF || state.value == SpeakersState.FAILED) return
        when {
            sound.otherAppInstalled() -> close(SpeakersState.OTHER_APP)
            !sound.onSpeakers() -> close(SpeakersState.OTHER_OUTPUT)
            effect == null -> open()
        }
    }

    private fun open() {
        val opened = runCatching { sound.open(::control) }.getOrElse {
            Log.w("VoimaSpeakers", "Android refused the effect", it)
            stop(SpeakersState.FAILED)
            return
        }
        effect = opened
        state.value = if (opened.ours) SpeakersState.ON else SpeakersState.OTHER_APP
    }

    private fun control(ours: Boolean) {
        if (!ours) {
            state.value = SpeakersState.OTHER_APP
        } else if (state.value == SpeakersState.OTHER_APP) {
            // The effect still has the other app's settings, so start over with ours.
            close(SpeakersState.OTHER_OUTPUT)
            check()
        }
    }

    /** Once only: if the effect itself crashes the sound service, coming back each time would never end. */
    private fun died() {
        down = true
        if (effect == null) return
        if (cameBack) return stop(SpeakersState.FAILED)
        cameBack = true
        close(SpeakersState.OTHER_OUTPUT)
    }

    private fun back() {
        down = false
        check()
    }

    private fun close(next: SpeakersState) {
        effect?.close()
        effect = null
        state.value = next
    }

    private fun stop(next: SpeakersState) {
        sound.unwatch()
        close(next)
    }
}
