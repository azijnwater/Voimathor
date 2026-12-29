package fi.voima.thor.sound

import kotlinx.coroutines.flow.MutableStateFlow

enum class EqualizerState { OFF, ON, OTHER_APP, MISSING, FAILED }

/** What the engine has: a level for each of its bands in whole dB, and whether it is on. */
data class EqualizerLevels(val db: List<Int>, val on: Boolean) {
    override fun toString() = "${db.joinToString(" ")} ${if (on) "on" else "off"}"
}

/** Android's equalizer as [EqualizerTakeover] needs it. Calls and callbacks are all on one thread. */
interface EqualizerSound {
    fun exists(): Boolean
    fun otherAppInstalled(): Boolean

    /** See [SpeakerSound.watch]. [changed]: the installed apps may have changed. */
    fun watch(changed: () -> Unit, died: () -> Unit, back: () -> Unit)
    fun unwatch()

    /** Listens in without taking control. [changed]: another app wrote to the engine, came or went. Throws when Android refuses. */
    fun open(changed: () -> Unit): EqualizerEngine

    /** Runs [what] later on the same thread. A second call for the same [what] replaces the first. */
    fun later(ms: Long, what: Runnable)
    fun cancel(what: Runnable)

    fun now(): Long

    /** Leaves word outside the app that the engine has our levels, for when the app is uninstalled. */
    fun mark(ours: Boolean)
    fun log(line: String)
}

interface EqualizerEngine {
    /** The middle of each band, in Hz. */
    val centres: List<Int>

    /** What the engine has now, asked from Android and not remembered. */
    fun read(): EqualizerLevels

    /** False while another app, normally AYN's, has the control when we don't. */
    val alone: Boolean

    /** Takes the control from AYN's app, but not from others. [control] tells when it is taken or given back. */
    fun take(control: (Boolean) -> Unit): EqualizerHold
    fun close()
}

interface EqualizerHold {
    /** False while another app has the control: this then waits for it. */
    val ours: Boolean
    fun write(levels: EqualizerLevels)
    fun close()
}

/** What has to outlive the app's process: AYN's levels, and the last two of ours, to know them again. */
interface KeptEqualizer {
    var theirs: EqualizerLevels?
    var ours: List<List<Int>>
    fun clear()
}

/**
 * Puts the player's curve in the equalizer that AYN's app made, so there is only one. It has the control only while it writes:
 * AYN's equalizer screen crashes when it can't write. What AYN's app writes in between is noticed, remembered and written over.
 */
class EqualizerTakeover(
    private val sound: EqualizerSound,
    private val kept: KeptEqualizer,
    private val state: MutableStateFlow<EqualizerState>,
    /** The curve AYN's equalizer had when ours came on for the first time. Not called when it was off. */
    private val found: (List<Int>) -> Unit,
) {
    private var running = false
    private var curve = FLAT
    private var engine: EqualizerEngine? = null
    private var fit: EqualizerFit? = null
    private var hold: EqualizerHold? = null
    private var cameBack = false

    /** See [BetterSpeakers]. */
    private var down = false

    /** The engine has Android's own levels, after the sound service started again, or those of another app that left. */
    private var fresh = false

    /** When it had to write without the player asking for it, and how often in a row the engine didn't do what it was told. */
    private val rewrites = ArrayDeque<Long>()
    private var refused = 0

    private val look = Runnable(::check)
    private val letGo = Runnable {
        dropHold()
        // Whether it stays when AYN's app has the control again.
        check()
        engine?.let { sound.log("let go, ${if (it.alone) "no other app has it" else "AYN's app has it again"}, has ${it.read()}") }
    }

    fun turnOn(curve: List<Int>) {
        this.curve = curve
        running = true
        cameBack = false
        down = false
        refused = 0
        rewrites.clear()
        sound.watch(::check, ::died, ::back)
        check()
    }

    fun play(curve: List<Int>) {
        this.curve = curve
        check(byPlayer = true)
    }

    /** Also for what a killed process left behind. */
    fun turnOff() {
        if (!down) giveBack()
        stop(EqualizerState.OFF)
    }

    fun check() = check(byPlayer = false)

    private fun check(byPlayer: Boolean) {
        if (!running || down) return
        if (sound.otherAppInstalled()) {
            giveBack()
            close(EqualizerState.OTHER_APP)
            return
        }
        val open = engine ?: open() ?: return
        // Still waiting for another app, which has its own levels in the engine.
        if (hold?.ours == false) return
        val now = runCatching { open.read() }.getOrElse { return fail("can't be read: $it") }
        val wanted = EqualizerLevels(fit!!.levels(curve), true)
        if (now == wanted) {
            remember(now)
            refused = 0
            state.value = EqualizerState.ON
        } else if (byPlayer || mayRewrite()) {
            write(open, now, wanted)
        }
    }

    private fun open(): EqualizerEngine? {
        if (!sound.exists()) {
            stop(EqualizerState.MISSING)
            return null
        }
        return runCatching { sound.open { if (hold == null) sound.later(SETTLE_MS, look) } }.onSuccess {
            engine = it
            fit = EqualizerFit(it.centres)
            sound.log("${it.centres.size} bands, ${it.centres.joinToString(" ")} Hz")
        }.getOrElse {
            fail("Android refused it: $it")
            null
        }
    }

    /** Anything in the engine that we didn't write is AYN's, unless it was left there by Android or another app. */
    private fun remember(now: EqualizerLevels) {
        val before = kept.theirs
        when {
            fresh -> if (before == null) kept.theirs = EqualizerLevels(now.db.map { 0 }, false)
            before == null || now.db !in kept.ours -> {
                kept.theirs = now
                if (now != before) sound.log("AYN's is $now")
                if (before == null && now.on) found(fit!!.curve(now.db))
            }
            // Its switch was turned off with our levels in it.
            !now.on && before.on -> kept.theirs = before.copy(on = false)
        }
        fresh = false
    }

    /** AYN's screen writes again with every touch. Now and then is enough while it does. */
    private fun mayRewrite(): Boolean {
        val now = sound.now()
        while (rewrites.isNotEmpty() && now - rewrites.first() > BUSY_MS) rewrites.removeFirst()
        if (rewrites.size >= MANY) {
            sound.later(BUSY_MS, look)
            return false
        }
        rewrites.addLast(now)
        return true
    }

    private fun write(engine: EqualizerEngine, now: EqualizerLevels, wanted: EqualizerLevels) {
        val hold = hold ?: runCatching { engine.take(::control) }.getOrElse { return fail("can't be taken: $it") }.also { this.hold = it }
        if (!hold.ours) {
            sound.log("another app has it")
            state.value = EqualizerState.OTHER_APP
            return
        }
        remember(now)
        // Before the write: a process that dies in between must know its own levels again.
        kept.ours = (kept.ours - listOf(wanted.db)).takeLast(1) + listOf(wanted.db)
        val got = runCatching {
            hold.write(wanted)
            engine.read()
        }
        sound.log("wrote $wanted, has ${got.getOrElse { it }}")
        if (got.getOrNull() != wanted) {
            dropHold()
            if (++refused >= REFUSALS) fail("doesn't do what it is told") else sound.later(SETTLE_MS, look)
            return
        }
        refused = 0
        sound.mark(true)
        state.value = EqualizerState.ON
        sound.later(LINGER_MS, letGo)
    }

    private fun control(ours: Boolean) {
        if (ours) {
            fresh = true
            check(byPlayer = true)
        } else {
            // AYN's app started again, or another app came.
            dropHold()
            sound.later(SETTLE_MS, look)
        }
    }

    private fun giveBack() {
        val theirs = kept.theirs ?: return
        val engine = engine ?: runCatching { sound.open {} }.getOrNull()?.also { this.engine = it } ?: return
        runCatching {
            if (engine.read().db in kept.ours) {
                val hold = hold ?: engine.take {}.also { this.hold = it }
                if (hold.ours) hold.write(theirs)
            }
            sound.log("gave back $theirs, has ${engine.read()}")
        }.onFailure { sound.log("can't give it back: $it") }
        kept.clear()
        sound.mark(false)
    }

    /** Once only, as in [BetterSpeakers]. */
    private fun died() {
        down = true
        if (engine == null) return
        if (cameBack) return fail("the sound service crashed twice")
        cameBack = true
        fresh = true
        close(state.value)
    }

    private fun back() {
        down = false
        check()
    }

    private fun fail(why: String) {
        sound.log(why)
        if (!down) giveBack()
        stop(EqualizerState.FAILED)
    }

    private fun stop(next: EqualizerState) {
        running = false
        sound.unwatch()
        close(next)
    }

    private fun close(next: EqualizerState) {
        sound.cancel(look)
        dropHold()
        engine?.close()
        engine = null
        fit = null
        state.value = next
    }

    private fun dropHold() {
        sound.cancel(letGo)
        hold?.close()
        hold = null
    }

    private companion object {
        /** AYN's app writes its ten bands one by one. */
        const val SETTLE_MS = 500L
        /** A finger on a slider writes many times, with one handle. */
        const val LINGER_MS = 1_000L
        const val BUSY_MS = 20_000L
        const val MANY = 6
        const val REFUSALS = 3
    }
}
