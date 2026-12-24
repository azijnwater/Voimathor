package fi.voima.thor.lights

import fi.voima.thor.core.str
import fi.voima.thor.R
import android.content.SharedPreferences
import fi.voima.thor.core.Problem
import fi.voima.thor.core.ProblemLog
import fi.voima.thor.core.helper.HelperStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** The shared hardware values as read now; null is absent or unreadable. */
data class Hardware(val sticks: String? = null, val colour: String? = null, val brightness: String? = null) {
    /** The sticks are off only when the switch key reads `0,0`. */
    val sticksOn: Boolean get() = sticks?.filterNot { it.isWhitespace() } != STICKS_OFF

    /** 1 to 100; 100 when unreadable. */
    val brightnessPercent: Int
        get() = brightness?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { (it * 100).roundToInt().coerceIn(0, 100) } ?: 100

    companion object {
        const val STICKS_ON = "1,1"
        const val STICKS_OFF = "0,0"

        /** The brightness key's value for [percent]: a fraction, `0.8`, `1.0`. */
        fun brightnessValue(percent: Int): String = (percent.coerceIn(0, 100) / 100.0).toString()
    }
}

/** The app's own access to the lights: reads without root and the colour key's observer. */
interface LightsDevice {
    fun read(): Hardware

    /**
     * Watch the colour key or stop; a change calls [LightsCore.keyChanged]. [begun] runs once watching has started. The
     * other two keys are always watched.
     */
    fun watchColour(on: Boolean, begun: () -> Unit)
}

/** The root helper as lights use it. Calls block; make them from the lights loop. */
interface LightsHelper {
    fun start()
    fun stop()

    /** A helper is connected, whichever owner holds it: shared writes may go through it. */
    fun connected(): Boolean
    fun look(look: Look, startMs: Long, beat: Boolean): Result<Unit>
    fun inputs(batteryPercent: Int, charging: Boolean): Result<Unit>
    fun stopPlaying(): Result<Unit>
    fun put(key: String, value: String?): Result<Unit>
    fun ledger(ledger: LightsLedger): Result<Unit>
}

/** A `Settings.System` write through `RootClient`, for when no helper runs. A null value deletes the key. */
fun interface RootSettings {
    fun put(key: String, value: String?): Boolean
}

/** The lights loop: every task on one thread, in order. */
interface LightsLoop {
    fun post(task: () -> Unit) {
        schedule(0, task)
    }

    /** Returns a cancel function. */
    fun schedule(delayMs: Long, task: () -> Unit): () -> Unit
}

class ExecutorLightsLoop : LightsLoop {
    private val executor = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "lights-loop").apply { isDaemon = true } }

    override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
        val f = executor.schedule({ runCatching(task) }, delayMs, TimeUnit.MILLISECONDS)
        return { f.cancel(false) }
    }
}

/** The snapshot: everything the page, the wizard step and the panel show. */
data class LightsState(
    val supported: Boolean,
    val settings: LightsSettings,
    val hardware: Hardware,
    /** The look in effect and why. */
    val inEffect: InEffect,
    val helper: HelperStatus,
    val problem: String?,
    /** The playing look's start time on `SystemClock.elapsedRealtime()`, so the preview runs in phase; null: none plays. */
    val lookStartMs: Long? = null,
) {
    val manage: Boolean get() = settings.manage
    val sticksOn: Boolean get() = hardware.sticksOn
    val brightness: Int get() = hardware.brightnessPercent
    val look: Look get() = settings.look

    /** Null is Custom. */
    val selected: Preset? get() = settings.selected
    val presets: List<Preset> get() = Presets.all(settings.presets)
    val helperUp: Boolean get() = helper is HelperStatus.Up
}

/**
 * The lights loop's logic: decides what the helper plays, keeps the ledger, pauses a moving look
 * while the screen is off, writes the shared hardware values, and hands back. Setters store and post; everything
 * else runs on [loop]. Nothing runs until [start] or [startForSetup].
 */
class LightsCore(
    val store: LightsStore,
    private val device: LightsDevice,
    private val helper: LightsHelper,
    private val root: RootSettings,
    private val loop: LightsLoop,
    /** `SystemClock.elapsedRealtime()`, the clock a look's start time is on. */
    private val now: () -> Long,
    private val supported: Boolean,
    private val setupDone: () -> Boolean,
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow(LightsState(supported, store.value, Hardware(), InEffect.ThorsOwn, HelperStatus.Stopped, null))
    val state: StateFlow<LightsState> = _state.asStateFlow()
    val problems = ProblemLog()

    // ---- Loop state: touched on the loop only. ---------------------------------------------------------------------

    /** [start] or [startForSetup] ran. */
    @Volatile var started = false
        private set
    private var forSetup = false
    private var holding = false
    private var helperStatus: HelperStatus = HelperStatus.Stopped
    private var screenOn = true
    private var inGame = false
    private var flashing = false
    private var cancelFlash: (() -> Unit)? = null
    private var battery = 100
    private var charging = false
    private var hardware = Hardware()
    private var inEffect: InEffect = InEffect.ThorsOwn
    private var problem: String? = null

    /** What the player plays now; null while it plays nothing. */
    private data class Sent(val look: Look, val beat: Boolean, val startMs: Long)
    private var sent: Sent? = null
    private var sentInputs: Pair<Int, Boolean>? = null
    private var sentLedger: LightsLedger? = null
    private var watchingColour = false
    private var cancelRewrite: (() -> Unit)? = null

    private var lastBrightnessAt = Long.MIN_VALUE / 2
    private var pendingBrightness: String? = null
    private var cancelBrightness: (() -> Unit)? = null

    // ---- Called from anywhere. -------------------------------------------------------------------------------------

    /**
     * Runs once: while `voima_lights` holds nothing, moves power's light settings over from [power] (read
     * only) with the device's values now. Call it before anything writes the store. Null when there was nothing to do.
     */
    fun moveOver(power: SharedPreferences): Moved? {
        if (!supported) return null
        val now = device.read()
        val moved = store.migrateOnce(power, DeviceLights(now.colour, now.brightness)) ?: return null
        // Power wrote its own brightness for Battery, Heat and Manual; the owner's goes back, until a write lands.
        if (moved.writeBrightness != null) {
            loop.post {
                brightnessBack()
                apply()
            }
        }
        return moved
    }

    /** Runs lights once setup is finished; before, only a pending hand-back. Safe to call repeatedly. */
    fun start() = loop.post {
        if (!supported) return@post
        if (!started) {
            started = true
            if (!holding && !store.ledger.isEmpty) settleLeftLedger()
            brightnessBack()
        }
        apply()
    }

    /** Runs lights before setup is finished, for the wizard's step. */
    fun startForSetup() = loop.post {
        forSetup = true
        start()
    }

    fun setManage(on: Boolean) = stored { store.setManage(on) }
    fun setEffect(effect: Effect) = stored { store.setEffect(effect) }
    fun setColours(same: Boolean) = stored { store.setColours(same) }
    fun setLeft(rgb: Rgb) = stored { store.setLeft(rgb) }
    fun setRight(rgb: Rgb) = stored { store.setRight(rgb) }
    fun setSpeed(speed: Speed) = stored { store.setSpeed(speed) }
    fun setWhileCharging(rule: ChargingRule) = stored { store.setWhileCharging(rule) }
    fun setInGame(rule: InGameLights) = stored { store.setInGame(rule) }
    fun setFlashOnReplaySave(on: Boolean) = stored { store.setFlashOnReplaySave(on) }

    /** Copies the preset's look and turns Manage lights on; false when [id] isn't a preset. */
    fun pick(id: String): Boolean = store.pick(id).also { if (it) loop.post { apply(retryHelper = true) } }

    /** Null at [Presets.MAX_OWN]. */
    fun saveAsPreset(): Preset? = store.saveAsPreset().also { loop.post(::apply) }
    fun rename(id: String, name: String) = stored { store.rename(id, name) }
    fun delete(id: String) = stored { store.delete(id) }

    /** Replaces all lights settings at once (e.g. config import) and applies them on the loop. */
    fun replaceSettings(next: LightsSettings) = stored { store.update { next } }

    /** Resets lights settings to defaults, emits defaults immediately, and hands back active control on the loop. */
    fun reset() {
        store.reset(clearLedger = !(started && holding))
        _state.value = _state.value.copy(
            settings = LightsSettings(),
            inEffect = InEffect.ThorsOwn,
            problem = null,
            lookStartMs = null,
        )
        loop.post {
            forSetup = false
            inGame = false
            cancelFlash?.invoke()
            cancelFlash = null
            flashing = false
            cancelBrightness?.invoke()
            cancelBrightness = null
            pendingBrightness = null
            apply()
        }
    }

    /** Reads the hardware again and publishes; also how the state gets its first reading before [start]. */
    fun refresh() = loop.post(::apply)

    /**
     * Reads the hardware again and hands [then] the fresh state with the colour the Thor shows on its own: the
     * ledger's colour from before lights wrote one, else the colour key now. Runs on the loop.
     */
    fun refresh(then: (state: LightsState, thorsOwn: String?) -> Unit) = loop.post {
        apply()
        val l = store.ledger
        then(_state.value, if (l.colourRecorded) l.colourBefore else hardware.colour)
    }

    /** Stores at once, on the caller's thread, so the page reads its change back; applies on the loop. */
    private inline fun stored(change: () -> Unit) {
        change()
        loop.post { apply(retryHelper = true) }
    }

    /** Shared hardware value; works in every state, Manage lights or not. */
    fun setSticks(on: Boolean) = loop.post {
        store.editLedger { it.clearOffInGame() }
        put(LightSettings.KEY_ENABLED, if (on) Hardware.STICKS_ON else Hardware.STICKS_OFF)
        apply()
    }

    /** Shared hardware value. Without a helper, at most [BRIGHTNESS_PER_S] writes a second, and the last value always lands. */
    fun setBrightness(percent: Int) = loop.post {
        store.editLedger { it.clearDim() }
        brightness(Hardware.brightnessValue(percent))
    }

    /**
     * The wizard's Skip: after every change posted before it, puts back [was]'s Manage lights, look, switch
     * key and brightness. A brightness write still waiting for its turn is dropped first, so none lands after.
     */
    fun restore(was: LightsState) = loop.post {
        cancelBrightness?.invoke()
        cancelBrightness = null
        pendingBrightness = null
        store.update {
            it.copy(
                manage = was.manage,
                look = was.look,
                inGame = was.settings.inGame,
                flashOnReplaySave = was.settings.flashOnReplaySave,
            )
        }
        hardware = device.read()
        if (hardware.sticks != was.hardware.sticks && was.hardware.sticks != null) put(LightSettings.KEY_ENABLED, was.hardware.sticks)
        val before = was.hardware.brightness
        if (before != null && !LightsMigration.sameNumber(before, hardware.brightness)) brightness(before)
        apply()
    }

    fun setScreen(on: Boolean) = loop.post { screen(on) }

    /** Updates whether a game is currently in the foreground (from `VoimaPower`). */
    fun setInGame(active: Boolean) = loop.post {
        if (active == inGame) return@post
        inGame = active
        apply()
    }

    /** Triggers a brief green confirmation flash on both sticks when Instant Replay saves a clip. */
    fun onReplaySaved() = loop.post {
        if (!supported || !runnable || !screenOn) return@post
        val s = store.value
        if (!s.manage || !s.flashOnReplaySave) return@post
        if (helperStatus !is HelperStatus.Up) return@post
        hardware = device.read()
        if (!hardware.sticksOn) return@post
        cancelFlash?.invoke()
        flashing = true
        play(force = true)
        cancelFlash = loop.schedule(REPLAY_FLASH_MS) {
            cancelFlash = null
            flashing = false
            apply()
        }
    }

    /** The sticky battery broadcast's level and plug state. */
    fun setBattery(percent: Int, plugged: Boolean) = loop.post {
        if (percent == battery && plugged == charging) return@post
        battery = percent
        charging = plugged
        if (!supported || !runnable || !store.value.manage) return@post
        apply()
    }

    fun helperChanged(status: HelperStatus) = loop.post {
        val reconnected = status is HelperStatus.Up && status != helperStatus
        helperStatus = status
        if (reconnected) {
            // A new helper knows nothing: send the ledger, the inputs and the look again.
            sent = null
            sentInputs = null
            sentLedger = null
        }
        if (status is HelperStatus.NotRunning) problem(str(R.string.lights_need_root))
        if (reconnected) brightnessBack()
        apply()
    }

    /** One of the three keys changed; [key] is a [LightSettings] key. */
    fun keyChanged(key: String) = loop.post {
        if (key == LightSettings.KEY_COLOR) colourChanged() else apply()
    }

    // ---- On the loop. ----------------------------------------------------------------------------------------------

    private val runnable: Boolean get() = started && (setupDone() || forSetup)

    /** Converges the helper, the observer and the state on the settings, the screen and the inputs. Idempotent. */
    private fun apply(retryHelper: Boolean = false) {
        if (!supported) return publish()
        hardware = device.read()
        val s = store.value
        // Not started yet (or before setup): the Thor shows its own colours, unless the sticks are off.
        val want = runnable && s.manage
        reconcileInGame(want, s)
        if (!want) {
            if (holding) handBack()
            inEffect = InEffect.of(hardware.sticksOn, manage = false, charging, s.look)
            return publish()
        }
        if (!holding) {
            holding = true
            helper.start()
        } else if (retryHelper && helperStatus is HelperStatus.NotRunning) {
            helperStatus = HelperStatus.Starting
            helper.start()
        }
        inEffect = InEffect.of(hardware.sticksOn, manage = true, charging, s.look)
        if (helperStatus is HelperStatus.Up) play(force = false)
        publish()
    }

    private fun reconcileInGame(want: Boolean, s: LightsSettings) {
        val activeRule = if (want && inGame) s.inGame else InGameLights.KEEP
        if (activeRule == InGameLights.OFF) {
            if (!store.ledger.sticksOffInGame && hardware.sticksOn) {
                store.editLedger { it.offInGame() }
                put(LightSettings.KEY_ENABLED, Hardware.STICKS_OFF)
                hardware = device.read()
            }
        } else if (store.ledger.sticksOffInGame) {
            restoreInGameOff()
        }

        if (activeRule == InGameLights.DIM) {
            if (store.ledger.brightnessBeforeDim == null && hardware.brightnessPercent > IN_GAME_DIM_PERCENT) {
                val before = hardware.brightness ?: Hardware.brightnessValue(hardware.brightnessPercent)
                store.editLedger { it.dim(before) }
                put(LightSettings.KEY_BRIGHTNESS, Hardware.brightnessValue(IN_GAME_DIM_PERCENT))
                hardware = device.read()
            }
        } else if (store.ledger.brightnessBeforeDim != null) {
            restoreInGameDim()
        }
    }

    private fun restoreInGameOff() {
        if (!store.ledger.sticksOffInGame) return
        if (hardware.sticksOn) {
            // The owner already turned sticks back on externally.
            store.editLedger { it.clearOffInGame() }
        } else if (put(LightSettings.KEY_ENABLED, Hardware.STICKS_ON)) {
            store.editLedger { it.clearOffInGame() }
            hardware = device.read()
        }
    }

    private fun restoreInGameDim() {
        val restore = store.ledger.brightnessBeforeDim ?: return
        val dimmed = Hardware.brightnessValue(IN_GAME_DIM_PERCENT)
        if (!LightsMigration.sameNumber(hardware.brightness, dimmed)) {
            // Something else changed brightness since Dim ran: keep that choice.
            store.editLedger { it.clearDim() }
        } else if (put(LightSettings.KEY_BRIGHTNESS, restore)) {
            store.editLedger { it.clearDim() }
            hardware = device.read()
        }
    }

    /** Sends the ledger, the inputs and the look in effect, each only when it changed unless [force]. */
    private fun play(force: Boolean) {
        sendLedger()
        if (sentInputs != battery to charging) {
            if (helper.inputs(battery, charging).isSuccess) sentInputs = battery to charging
        }
        val e = inEffect
        // Screen off: a moving look stops on its frame, so nothing ticks; a still one stays as written.
        if (e !is InEffect.Playing || !screenOn && fixedColour() == null) {
            if (sent != null) {
                helper.stopPlaying()
                sent = null
            }
            watchColour(false)
            return
        }
        // The colour before the first colour write of this managed period, saved before the write.
        if (!store.ledger.colourRecorded) {
            store.editLedger { it.colour(hardware.colour) }
            sendLedger()
        }
        val before = sent
        val targetLook: Look
        val targetBeat: Boolean
        when {
            flashing -> {
                targetLook = REPLAY_FLASH_LOOK
                targetBeat = false
            }
            inGame && store.value.inGame == InGameLights.PAUSE && fixedColour() == null -> {
                // Freeze animated effects to a single static frame while gaming (0% system_server CPU, 0 flash writes).
                val frozenPair = if (e.look.effect.usesColours) {
                    e.look.colours
                } else {
                    Effects.frame(e.look, Inputs(battery, charging, Heat.steady(35.0)), 0L, beat = false)
                }
                targetLook = Look.staticOf(frozenPair)
                targetBeat = false
            }
            else -> {
                targetLook = e.look
                targetBeat = e.beat
            }
        }
        // The phase carries over a colour or speed change; a new effect or the beat starts it again.
        val startMs = if (before != null && before.look.effect == targetLook.effect && before.beat == targetBeat) before.startMs else now()
        val next = Sent(targetLook, targetBeat, startMs)
        if (force || next != before) {
            helper.look(next.look, next.startMs, next.beat)
                .onSuccess { sent = next; problem = null }
                .onFailure { problem(str(R.string.could_not_send_the_look, it.message)) }
        }
        watchColour(!flashing && fixedColour() != null)
    }

    /** The colour key's value Lights keeps while [effect] holds still and the app knows it; null while it moves. */
    private fun fixedColour(effect: InEffect = inEffect): String? {
        val e = effect as? InEffect.Playing ?: return null
        if (e.beat) return null
        val inputs = Inputs(battery, charging, Heat.steady(0.0))
        return when (e.look.effect) {
            Effect.STATIC -> e.look.colours.keyValue
            Effect.BATTERY -> if (Effects.animated(e.look, inputs, 0)) null else Effects.frame(e.look, inputs, 0).keyValue
            // Breathe and Cycle move; Temperature's colour is read in the helper, which writes it again itself.
            Effect.BREATHE, Effect.CYCLE, Effect.TEMPERATURE -> null
        }
    }

    /** A colour Lights didn't write is written over after [REWRITE_MS]. */
    private fun colourChanged() {
        val keep = fixedColour() ?: return
        if (!watchingColour) return
        val now = StickPair.parse(device.read().colour)
        if (now == StickPair.parse(keep)) return
        cancelRewrite?.invoke()
        cancelRewrite = loop.schedule(REWRITE_MS) {
            cancelRewrite = null
            if (fixedColour() != null && helperStatus is HelperStatus.Up) play(force = true)
        }
    }

    private fun watchColour(on: Boolean) {
        if (on == watchingColour) return
        watchingColour = on
        if (!on) {
            cancelRewrite?.invoke()
            cancelRewrite = null
        }
        // After a restart the old helper can put the Thor's colour back after our write but before watching begins.
        device.watchColour(on) { keyChanged(LightSettings.KEY_COLOR) }
    }

    /**
     * What to do at start with a ledger a dead process left. The colour key says what happened while Voimathor was
     * stopped: it shows the ledger's colour (the helper handed back), the still look's colour (nobody handed back), or
     * something else (the owner or the vendor changed it since). Only the second is put back; the others clear the
     * ledger, so the owner's colour stands and the next managed period records it. A moving look's last frame is
     * unknown, so with one the colour is put back unless the key shows the ledger's colour.
     */
    private fun settleLeftLedger() {
        hardware = device.read()
        restoreInGameOff()
        restoreInGameDim()
        val l = store.ledger
        if (!l.colourRecorded) return
        val key = hardware.colour
        val ours = fixedColour(InEffect.of(sticksOn = true, manage = true, charging, store.value.look))
        when {
            sameColour(key, l.colourBefore) -> store.editLedger { it.clearColour() }
            ours != null && !sameColour(key, ours) -> store.editLedger { it.clearColour() }
            else -> handBack()
        }
    }

    /** The brightness from before power, while the key still shows what power left; kept until it lands. */
    private fun brightnessBack() {
        val back = store.brightnessBack ?: return
        if (!LightsMigration.sameNumber(back.over, device.read().brightness)) {
            // Something else set it since: that choice stands.
            store.setBrightnessBack(null)
        } else if (put(LightSettings.KEY_BRIGHTNESS, back.value)) {
            store.setBrightnessBack(null)
        }
    }

    private fun sendLedger() {
        val l = store.ledger
        if (l == sentLedger || helperStatus !is HelperStatus.Up) return
        if (helper.ledger(l).isSuccess) sentLedger = l
    }

    /** The firmware turns the sticks off with the screen; lights only pause a moving look meanwhile. */
    private fun screen(on: Boolean) {
        if (on == screenOn) return
        screenOn = on
        if (!on && flashing) {
            cancelFlash?.invoke()
            cancelFlash = null
            flashing = false
        }
        apply()
    }

    /**
     * Stop playing, put back the colour, clear the ledger, let go of the helper. A failed write keeps the
     * ledger, so the helper's own hand-back or the next start tries again.
     */
    private fun handBack() {
        cancelFlash?.invoke()
        cancelFlash = null
        flashing = false
        if (helper.connected()) helper.stopPlaying()
        sent = null
        watchColour(false)
        val l = store.ledger
        val ok = !l.colourRecorded || put(LightSettings.KEY_COLOR, l.colourBefore)
        if (ok) {
            store.editLedger { it.clearColour() }
            sendLedger()
        } else {
            problem(str(R.string.could_not_put_back_the_thors_colours))
        }
        if (holding) {
            holding = false
            helper.stop()
        }
        sentInputs = null
        sentLedger = null
        hardware = device.read()
    }

    /** Through the helper when one is connected, else (or when it fails) one `RootClient` call. */
    private fun put(key: String, value: String?): Boolean {
        val ok = helper.connected() && helper.put(key, value).isSuccess || root.put(key, value)
        if (!ok) problem(str(R.string.could_not_write_x, key))
        return ok
    }

    private fun brightness(value: String) {
        if (helper.connected()) {
            cancelBrightness?.invoke()
            cancelBrightness = null
            put(LightSettings.KEY_BRIGHTNESS, value)
            return apply()
        }
        val wait = lastBrightnessAt + BRIGHTNESS_GAP_MS - now()
        if (wait <= 0 && cancelBrightness == null) {
            lastBrightnessAt = now()
            put(LightSettings.KEY_BRIGHTNESS, value)
            return apply()
        }
        pendingBrightness = value
        if (cancelBrightness == null) {
            cancelBrightness = loop.schedule(wait.coerceAtLeast(0)) {
                cancelBrightness = null
                lastBrightnessAt = now()
                pendingBrightness?.let { put(LightSettings.KEY_BRIGHTNESS, it) }
                pendingBrightness = null
                apply()
            }
        }
    }

    private fun problem(text: String) {
        problem = text
        problems.add(Problem(wallClock(), text))
    }

    private fun publish() {
        _state.value = LightsState(supported, store.value, hardware, inEffect, helperStatus, problem, sent?.startMs)
    }

    companion object {
        /** The same two stick colours (any case), or the same raw value when either doesn't parse. */
        internal fun sameColour(a: String?, b: String?): Boolean {
            val x = StickPair.parse(a)
            val y = StickPair.parse(b)
            return if (x != null && y != null) x == y else a?.trim() == b?.trim()
        }

        const val REWRITE_MS = 300L
        const val BRIGHTNESS_PER_S = 4
        const val BRIGHTNESS_GAP_MS = 1_000L / BRIGHTNESS_PER_S
        const val IN_GAME_DIM_PERCENT = 20
        const val REPLAY_FLASH_MS = 400L
        val REPLAY_FLASH_GREEN = Rgb(0x2E, 0xCC, 0x71)
        val REPLAY_FLASH_LOOK = Look(effect = Effect.STATIC, same = true, left = REPLAY_FLASH_GREEN, right = REPLAY_FLASH_GREEN)
    }
}
