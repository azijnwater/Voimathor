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
data class Hardware(val sticks: String? = null, val colour: String? = null, val brightness: String? = null,
    /** Only the bottom screen is in use. */
    val bottomOnly: Boolean = false,
) {
    val lit: Sticks get() = Sticks.of(sticks)
    val sticksOn: Boolean get() = lit != Sticks.OFF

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

    /** A helper is connected, whichever owner holds it. It takes writes from lights only between [start] and [stop]. */
    fun connected(): Boolean
    fun look(look: Look, startMs: Long, beat: Boolean): Result<Unit>
    fun inputs(batteryPercent: Int, charging: Boolean, brightness: String?, sticks: String?, bottomOnly: Boolean): Result<Unit>
    fun stopPlaying(): Result<Unit>
    fun put(key: String, value: String?): Result<Unit>
    fun ledger(ledger: LightsLedger): Result<Unit>
    fun preview(pair: StickPair?): Result<Unit> = Result.success(Unit)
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
    val sticks: Sticks get() = hardware.lit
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
    /** Tells one run of an app from the next: its process ids now, or null when it doesn't run or can't be read. */
    private val runOf: (pkg: String) -> String? = { null },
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
    private var game: String? = null
    private val inGame: Boolean get() = game != null

    /** What the player set during a game that has the While gaming rule Dim or Turn off, as key values; null: untouched. */
    private data class Picked(val game: String, val run: String?, val sticks: Sticks? = null, val brightness: String? = null)
    private var picked: Picked? = null

    /** What was last asked of the sticks. [picked] is asked once, so a change from AYN's own controls after it stays. */
    private var askedSticks: Sticks? = null
    private var askedBrightness: String? = null

    /** What the switch key held after our last write. Something else in it is a change from AYN's own controls; null: none written yet. */
    private var leftSticks: Sticks? = null
    private var flashing = false
    private var cancelFlash: (() -> Unit)? = null
    private var battery = 100
    private var charging = false
    private var hardware = Hardware()
    private var inEffect: InEffect = InEffect.ThorsOwn
    private var problem: String? = null

    /** The [LightSettings] key [problem] is about; null: the helper or its look. */
    private var problemKey: String? = null

    /** What the player plays now; null while it plays nothing. */
    private data class Sent(val look: Look, val beat: Boolean, val startMs: Long)
    private var sent: Sent? = null

    /**
     * The colour the helper last drew for Temperature, as the colour key showed it; Pause animation holds it. Only the
     * helper reads the temperature, and it stops when the picture does. Null: none seen yet.
     */
    private var heatShown: StickPair? = null
    private data class SentInputs(val battery: Int, val charging: Boolean, val brightness: String?, val sticks: String?, val bottomOnly: Boolean)
    private var sentInputs: SentInputs? = null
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

    /** A colour from the panel, which has no effect or Manage lights to choose first: the look then becomes one that shows it. */
    fun pickColour(right: Boolean, rgb: Rgb) = stored { store.pickColour(right, rgb) }
    fun setSpeed(speed: Speed) = stored { store.setSpeed(speed) }
    fun setWhileCharging(rule: ChargingRule) = stored { store.setWhileCharging(rule) }
    fun setScreenArea(area: ScreenArea) = stored { store.setScreenArea(area) }
    fun setScreenSpots(left: ScreenSpot, right: ScreenSpot) = stored { store.setScreenSpots(left, right) }

    /** Live preview colours for the Custom spot picker; ignored when Manage lights or Sticks is off. */
    fun setScreenPreview(pair: StickPair?) = loop.post {
        val active = pair != null && supported && runnable && store.value.manage && hardware.sticksOn && screenOn && helperStatus is HelperStatus.Up
        if (active) {
            helper.preview(pair)
        } else if (helper.connected()) {
            helper.preview(null)
        }
    }
    fun setInGame(rule: InGameLights) {
        store.setInGame(rule)
        loop.post {
            // The new rule starts from the player's normal values, not from what they set under the old one.
            forgetPicked()
            apply(retryHelper = true)
        }
    }
    fun setFlashOnReplaySave(on: Boolean) = stored { store.setFlashOnReplaySave(on) }

    /** Copies the preset's look and turns Manage lights on; false when [id] isn't a preset. */
    fun pick(id: String): Boolean = store.pick(id).also { if (it) loop.post { apply(retryHelper = true) } }

    /** Null at [Presets.MAX_OWN]. */
    fun saveAsPreset(): Preset? = store.saveAsPreset().also { loop.post(::apply) }
    fun rename(id: String, name: String) = stored { store.rename(id, name) }
    fun delete(id: String) = stored { store.delete(id) }

    /** Replaces all lights settings at once (e.g. config import) and applies them on the loop. */
    fun replaceSettings(next: LightsSettings) {
        store.update { next }
        loop.post {
            forgetPicked()
            apply(retryHelper = true)
        }
    }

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
            game = null
            picked = null
            cancelFlash?.invoke()
            cancelFlash = null
            flashing = false
            cancelBrightness?.invoke()
            cancelBrightness = null
            pendingBrightness = null
            problem = null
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

    /**
     * Shared hardware value; works in every state, Manage lights or not. While the While gaming rule dims the sticks or turns
     * them off, [forThisGame] keeps the change to the game in front. Without it, it becomes the player's normal setting, and
     * the rule leaves it alone until the game goes away.
     */
    fun setSticks(sticks: Sticks, forThisGame: Boolean = false) = loop.post { switchTo(sticks, forThisGame) }

    /** On lights the sticks that were lit last. */
    fun setSticks(on: Boolean, forThisGame: Boolean = false) = loop.post { switchTo(if (on) store.lastLit else Sticks.OFF, forThisGame) }

    private fun switchTo(sticks: Sticks, forThisGame: Boolean) {
        if (ruled && forThisGame) {
            hardware = device.read()
            val normal = store.ledger.sticksOwed ?: hardware.lit
            store.editLedger { it.oweSticks(normal.takeIf { n -> n != sticks }) }
        } else {
            store.editLedger { it.oweSticks(null) }
        }
        if (ruled) {
            pickForGame(forThisGame) { it.copy(sticks = sticks) }
            askedSticks = sticks
        }
        putSticks(sticks)
        apply()
    }

    /**
     * Shared hardware value, with [forThisGame] as for [setSticks]. Without a helper, at most [BRIGHTNESS_PER_S] writes a
     * second, and the last value always lands.
     */
    fun setBrightness(percent: Int, forThisGame: Boolean = false) = loop.post {
        val value = Hardware.brightnessValue(percent)
        if (ruled && forThisGame) {
            val before = device.read().normalBrightness
            store.editLedger { it.dim(before, picked = true) }
        } else {
            store.editLedger { it.clearDim() }
        }
        if (ruled) {
            pickForGame(forThisGame) { it.copy(brightness = value) }
            askedBrightness = value
        }
        brightness(value)
    }

    /** The While gaming rule holds the sticks now. */
    private val ruled: Boolean
        get() = runnable && inGame && store.value.let { it.manage && (it.inGame == InGameLights.DIM || it.inGame == InGameLights.OFF) }

    /** With [keep] the choice comes back with the game; without, it lasts while the game stays in front. */
    private fun pickForGame(keep: Boolean, change: (Picked) -> Picked) {
        val now = game ?: return
        val before = picked?.takeIf { it.game == now } ?: Picked(now, run = null)
        picked = change(before.copy(run = if (keep) before.run ?: runOf(now) else null))
    }

    /** Puts the player's normal values back over what they set for the game, and forgets that. */
    private fun forgetPicked() {
        if (picked == null) return
        val front = game
        game = null
        apply()
        picked = null
        game = front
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

    /**
     * The game in front (from `VoimaPower`), or null. What the player set for a game waits while that game is away, as on
     * Home or with the screen off, and ends when it was closed meanwhile or another game comes in front.
     */
    fun setGame(pkg: String?) = loop.post {
        if (pkg == game) return@post
        picked?.let { p ->
            val same = p.run != null && (pkg == null || pkg == p.game && runOf(pkg) == p.run)
            if (!same) forgetPicked()
        }
        game = pkg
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
        publish()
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
        if (hardware.sticksOn) store.lastLit = hardware.lit
        val s = store.value
        // Not started yet (or before setup): the Thor shows its own colours, unless the sticks are off.
        val want = runnable && s.manage
        reconcileInGame(want, s)
        if (!want) {
            if (holding) handBack()
            solved(null)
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
        val rule = if (want && inGame) s.inGame else InGameLights.KEEP
        val own = picked?.takeIf { it.game == game && (rule == InGameLights.DIM || rule == InGameLights.OFF) }

        val sticks = own?.sticks ?: Sticks.OFF.takeIf { rule == InGameLights.OFF }
        if (sticks == null) {
            restoreSticks()
        } else if (sticks != hardware.lit && (sticks != askedSticks || own?.sticks == null && store.ledger.sticksOwed == null)) {
            val normal = store.ledger.sticksOwed ?: hardware.lit
            store.editLedger { it.oweSticks(normal.takeIf { n -> n != sticks }) }
            putSticks(sticks)
        }
        askedSticks = sticks

        val brightness = own?.brightness ?: DIMMED.takeIf { rule == InGameLights.DIM }
        if (brightness == null) {
            restoreBrightness()
        } else if (
            brightness != askedBrightness && (own?.brightness != null || hardware.brightnessPercent > IN_GAME_DIM_PERCENT)
        ) {
            val before = hardware.normalBrightness
            store.editLedger { it.dim(before, picked = own?.brightness != null) }
            put(LightSettings.KEY_BRIGHTNESS, brightness)
            hardware = device.read()
        }
        askedBrightness = brightness
        // Manage lights off ends the rule, and with it what was set under it.
        if (!want) picked = null
    }

    private val Hardware.normalBrightness: String get() = brightness ?: Hardware.brightnessValue(brightnessPercent)

    private fun restoreSticks() {
        val owed = store.ledger.sticksOwed ?: return
        // Already there, or switched since on AYN's own controls.
        val theirs = hardware.lit == owed || leftSticks != null && hardware.lit != leftSticks
        if (theirs || putSticks(owed)) store.editLedger { it.oweSticks(null) }
    }

    private fun putSticks(sticks: Sticks): Boolean {
        val ok = put(LightSettings.KEY_ENABLED, sticks.key)
        hardware = device.read()
        leftSticks = if (ok) sticks else hardware.lit
        return ok
    }

    private fun restoreBrightness() {
        val restore = store.ledger.brightnessBeforeDim ?: return
        // A step of the slider that still waits for its turn must not land over the normal value.
        val waiting = cancelBrightness != null
        cancelBrightness?.invoke()
        cancelBrightness = null
        pendingBrightness = null
        val ours = if (store.ledger.brightnessPickedInGame) picked?.brightness else DIMMED
        if (!waiting && ours != null && !LightsMigration.sameNumber(hardware.brightness, ours)) {
            // Something else changed brightness since: keep that choice.
            store.editLedger { it.clearDim() }
        } else if (put(LightSettings.KEY_BRIGHTNESS, restore)) {
            store.editLedger { it.clearDim() }
            hardware = device.read()
        }
    }

    /** Sends the ledger, the inputs and the look in effect, each only when it changed unless [force]. */
    private fun play(force: Boolean) {
        // Until the helper's first frame the key still holds the colour from before lights.
        if (sent?.let { it.look.effect == Effect.TEMPERATURE && !it.beat } == true && !sameColour(hardware.colour, store.ledger.colourBefore)) {
            StickPair.parse(hardware.colour)?.let { heatShown = it }
        }
        sendLedger()
        val inputs = SentInputs(battery, charging, hardware.brightness, hardware.sticks, hardware.bottomOnly)
        if (sentInputs != inputs) {
            if (helper.inputs(battery, charging, hardware.brightness, hardware.sticks, hardware.bottomOnly).isSuccess) sentInputs = inputs
        }
        val e = inEffect
        // Screen off: a moving look stops on its frame, so nothing ticks; a still one stays as written.
        if (e !is InEffect.Playing || !screenOn && fixedColour() == null) {
            if (sent != null) {
                helper.stopPlaying()
                sent = null
            }
            watchColour(false)
            solved(null)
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
                val frozenPair = when (e.look.effect) {
                    Effect.STATIC, Effect.BREATHE -> e.look.colours
                    // Its colour at full: the breathing starts at its darkest.
                    Effect.BATTERY -> StickPair.both(Scales.battery(battery))
                    Effect.TEMPERATURE -> heatShown ?: StickPair.both(Scales.BLUE)
                    // It is there for games, so pausing it means a light that stands still.
                    Effect.SCREEN -> ScreenColours.PROTECTED
                    Effect.CYCLE -> Effects.frame(e.look, Inputs(battery, charging, Heat.steady(0.0)), 0L)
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
                .onSuccess { sent = next; solved(null) }
                .onFailure { problem(str(R.string.could_not_send_the_look, it.message)) }
        }
        watchColour(!flashing && fixedColour() != null)
    }

    /** The colour key's value Lights keeps while the look in effect holds still and the app knows it; null while it moves. */
    private fun fixedColour(): String? {
        val e = inEffect as? InEffect.Playing ?: return null
        if (e.beat) return null
        val inputs = Inputs(battery, charging, Heat.steady(0.0))
        return when (e.look.effect) {
            Effect.STATIC -> e.look.colours.keyValue
            Effect.BATTERY -> if (Effects.animated(e.look, inputs, 0)) null else Effects.frame(e.look, inputs, 0).keyValue
            // Breathe and Cycle move; Temperature's colour is read in the helper, which writes it again itself.
            Effect.BREATHE, Effect.CYCLE, Effect.TEMPERATURE, Effect.SCREEN -> null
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
            if (fixedColour() != null && helperStatus is HelperStatus.Up) {
                play(force = true)
                publish()
            }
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
     * stopped: it shows the ledger's colour (the helper handed back), one the look may have left (nobody handed back), or
     * something else (the owner or the vendor changed it since). Only the second is put back; the others clear the
     * ledger, so the owner's colour stands and the next managed period records it.
     */
    private fun settleLeftLedger() {
        hardware = device.read()
        restoreSticks()
        restoreBrightness()
        val l = store.ledger
        if (!l.colourRecorded) return
        val key = hardware.colour
        when {
            sameColour(key, l.colourBefore) -> store.editLedger { it.clearColour() }
            // After a reset the chosen look isn't the one that was on the sticks.
            l.colourLeft != null && sameColour(key, l.colourLeft) -> handBack()
            !mayHaveLeft(store.value.look, key) -> store.editLedger { it.clearColour() }
            else -> handBack()
        }
    }

    /**
     * Whether [look] may have left [key] on the sticks. The battery level it was drawn at isn't known any more, but no
     * battery colour has blue in it, at any level or breath, and both sticks show the same one. The frames of the other
     * moving looks aren't told from a picked colour. A key without two colours is nobody's pick.
     */
    private fun mayHaveLeft(look: Look, key: String?): Boolean {
        val shown = StickPair.parse(key) ?: return true
        val battery = shown.left == shown.right && shown.left.b == 0
        return when (look.effect) {
            Effect.STATIC -> shown == look.colours || look.whileCharging == ChargingRule.BEAT && battery
            Effect.BATTERY -> battery
            Effect.BREATHE, Effect.CYCLE, Effect.TEMPERATURE, Effect.SCREEN -> true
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
        if (!on && helper.connected()) helper.preview(null)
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
        // After a reset the chosen look isn't the one that played.
        val played = sent?.look ?: store.value.look
        sent = null
        watchColour(false)
        val l = store.ledger
        val ok = !l.colourRecorded || put(LightSettings.KEY_COLOR, l.colourBefore)
        if (ok) {
            store.editLedger { it.clearColour() }
            sendLedger()
        } else {
            val left = device.read().colour
            // A colour the look never has was picked meanwhile and isn't ours. A note from an earlier try stays.
            if (mayHaveLeft(played, left)) store.editLedger { it.copy(colourLeft = left) }
            problem(str(R.string.could_not_put_back_the_thors_colours), LightSettings.KEY_COLOR)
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
        if (ok) solved(key) else problem(str(R.string.could_not_write_x, key), key)
        return ok
    }

    private fun brightness(value: String) {
        // A helper only power holds takes no write from lights, so each step would be a root command.
        if (holding && helper.connected()) {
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

    private fun problem(text: String, key: String? = null) {
        problem = text
        problemKey = key
        problems.add(Problem(wallClock(), text))
    }

    /** What [problem] was about works now, or nothing needs it any more. */
    private fun solved(key: String?) {
        if (problemKey != key) return
        problem = null
        // A failed write takes the place of the missing helper's error, and the look still doesn't play.
        if (key != null && holding && helperStatus is HelperStatus.NotRunning) {
            problem = str(R.string.lights_need_root)
            problemKey = null
        }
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
        private val DIMMED = Hardware.brightnessValue(IN_GAME_DIM_PERCENT)
        const val REPLAY_FLASH_MS = 400L
        val REPLAY_FLASH_GREEN = Rgb(0x2E, 0xCC, 0x71)
        val REPLAY_FLASH_LOOK = Look(effect = Effect.STATIC, same = true, left = REPLAY_FLASH_GREEN, right = REPLAY_FLASH_GREEN)
    }
}
