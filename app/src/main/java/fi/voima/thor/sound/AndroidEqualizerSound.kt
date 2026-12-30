package fi.voima.thor.sound

import android.content.BroadcastReceiver
import android.content.Context
import android.content.SharedPreferences
import android.media.audiofx.AudioEffect
import android.media.audiofx.Equalizer
import android.os.Handler
import android.os.SystemClock
import fi.voima.thor.core.Conflict
import fi.voima.thor.service.StandaloneWatch

/**
 * [EqualizerSound] on Android. All handles on the same effect and session share one engine, and the first in line has the control:
 * the highest priority, and among equals the newest. AYN's app holds one at -1. Used only on [handler]'s thread.
 */
internal class AndroidEqualizerSound(
    private val context: Context,
    private val handler: Handler,
    private val marker: (Boolean) -> Unit,
    private val logger: (String) -> Unit,
) : EqualizerSound {
    private val service = SoundServiceWatch(handler)
    private var apps: BroadcastReceiver? = null

    override fun exists() = hasEqualizer()
    override fun otherAppInstalled() = Conflict.SOUND.installed(context)

    override fun watch(changed: () -> Unit, died: () -> Unit, back: () -> Unit) {
        unwatch()
        apps = StandaloneWatch.register(context, Conflict.SOUND.pkgs) { handler.post(changed) }
        service.start(died, back)
    }

    override fun unwatch() {
        apps?.let(context::unregisterReceiver)
        apps = null
        service.stop()
    }

    override fun later(ms: Long, what: Runnable) {
        handler.removeCallbacks(what)
        handler.postDelayed(what, ms)
    }

    override fun cancel(what: Runnable) = handler.removeCallbacks(what)
    override fun now() = SystemClock.elapsedRealtime()
    override fun mark(ours: Boolean) = marker(ours)
    override fun log(line: String) = logger(line)

    override fun open(changed: () -> Unit): EqualizerEngine = Engine(changed)

    /** A handle behind AYN's in line, which hears what the one in control does and keeps the engine there when AYN's app stops. */
    private class Engine(changed: () -> Unit) : EqualizerEngine {
        private val listener = Equalizer(LISTENS, OUTPUT_MIX).apply {
            setParameterListener { _, _, _, _, _ -> changed() }
            setEnableStatusListener { _, _ -> changed() }
            setControlStatusListener { _, _ -> changed() }
        }

        override val centres = List(listener.numberOfBands.toInt()) { listener.getCenterFreq(it.toShort()) / 1_000 }
        override val alone get() = listener.hasControl()

        /** With a new handle: only then Android asks the engine itself whether it is on. */
        override fun read(): EqualizerLevels = Equalizer(READS, OUTPUT_MIX).run {
            try {
                EqualizerLevels(centres.indices.map { getBandLevel(it.toShort()) / 100 }, enabled)
            } finally {
                release()
            }
        }

        override fun take(control: (Boolean) -> Unit): EqualizerHold = Hold(control)

        override fun close() {
            listener.setParameterListener(null)
            listener.setEnableStatusListener(null)
            listener.setControlStatusListener(null)
            listener.release()
        }
    }

    private class Hold(control: (Boolean) -> Unit) : EqualizerHold {
        private val effect = Equalizer(WRITES, OUTPUT_MIX).apply { setControlStatusListener { _, granted -> control(granted) } }

        override val ours get() = effect.hasControl()

        override fun write(levels: EqualizerLevels) {
            levels.db.forEachIndexed { band, db -> effect.setBandLevel(band.toShort(), (db * 100).toShort()) }
            val result = effect.setEnabled(levels.on)
            check(result == AudioEffect.SUCCESS) { "turning it ${if (levels.on) "on" else "off"} returned $result" }
        }

        override fun close() {
            effect.setControlStatusListener(null)
            effect.release()
        }
    }

    private companion object {
        /** The session of what Android mixes for all apps. */
        const val OUTPUT_MIX = 0

        /** As AYN's, so the newest wins, and below the normal 0, so any other app that wants the equalizer keeps it. */
        const val WRITES = -1
        const val LISTENS = -2
        const val READS = -3
    }
}

internal fun hasEqualizer(): Boolean =
    runCatching { AudioEffect.queryEffects().any { it.type == AudioEffect.EFFECT_TYPE_EQUALIZER } }.getOrDefault(false)

/** [KeptEqualizer] on disk, written at once. */
internal class StoredEqualizer(context: Context) : KeptEqualizer {
    private val prefs: SharedPreferences = context.getSharedPreferences("voima_equalizer", Context.MODE_PRIVATE)

    override var theirs: EqualizerLevels?
        get() = prefs.getString(THEIRS, null)?.split(':')?.takeIf { it.size == 2 }?.let { (on, db) -> numbers(db)?.let { EqualizerLevels(it, on == "on") } }
        set(value) {
            prefs.edit().putString(THEIRS, value?.let { "${if (it.on) "on" else "off"}:${it.db.joinToString(",")}" }).commit()
        }

    override var ours: List<List<Int>>
        get() = prefs.getString(OURS, null)?.split(';')?.mapNotNull(::numbers).orEmpty()
        set(value) {
            prefs.edit().putString(OURS, value.joinToString(";") { it.joinToString(",") }).commit()
        }

    override fun clear() {
        prefs.edit().clear().commit()
    }

    private fun numbers(text: String): List<Int>? = text.split(',').map { it.toIntOrNull() ?: return null }

    private companion object {
        const val THEIRS = "ayn"
        const val OURS = "ours"
    }
}
