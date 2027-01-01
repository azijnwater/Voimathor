package fi.voima.thor.lights

import fi.voima.thor.core.str
import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Lights' own settings. [presets] are the owner's only; [Presets.BUILT_INS] follow them. */
data class LightsSettings(
    val manage: Boolean = false,
    val look: Look = Look(),
    val presets: List<Preset> = emptyList(),
    val inGame: InGameLights = InGameLights.KEEP,
    val flashOnReplaySave: Boolean = true,
) {
    /** The first preset showing the global look; null is Custom. */
    val selected: Preset? get() = Presets.selected(presets, look)
}

/** A brightness to put back: write [value] while the key still reads [over], the value power left (null: absent). */
data class BrightnessBack(val value: String, val over: String?)

/**
 * Lights' store, the SharedPreferences file `voima_lights`: the settings, the owner's presets as a JSON string, and
 * the ledger. Setters only store; applying is the lights loop's job.
 */
class LightsStore(private val prefs: SharedPreferences) {
    init {
        upgrade()
    }

    private val _state = MutableStateFlow(read())
    val state: StateFlow<LightsSettings> = _state.asStateFlow()
    val value: LightsSettings get() = _state.value

    @Volatile var ledger: LightsLedger = readLedger()
        private set

    /** The brightness to put back over power's; null once it landed or something else changed it. */
    @Volatile var brightnessBack: BrightnessBack? = readBrightnessBack()
        private set

    @Synchronized fun setBrightnessBack(back: BrightnessBack?) {
        if (back == brightnessBack) return
        prefs.edit().putString(K_BRIGHTNESS_BACK, back?.value).putString(K_BRIGHTNESS_OVER, back?.over).commit()
        brightnessBack = back
    }

    /** The sticks that were on last, for a shortcut that only knows on and off. Never [Sticks.OFF]. */
    @Volatile var lastLit: Sticks = readLit(K_LAST_LIT)
        set(value) {
            if (value == field) return
            field = value
            prefs.edit().putString(K_LAST_LIT, value.name).apply()
        }

    @Synchronized fun update(transform: (LightsSettings) -> LightsSettings) {
        val next = transform(_state.value)
        if (next == _state.value) return
        write(next)
        _state.value = next
    }

    /** Clears persisted lights settings and emits defaults immediately. */
    @Synchronized fun reset(clearLedger: Boolean = true) {
        val keepLedger = if (!clearLedger && !ledger.isEmpty) ledger else null
        prefs.edit().clear().apply {
            if (keepLedger != null) {
                putBoolean(K_LEDGER_COLOUR, keepLedger.colourRecorded)
                putString(K_LEDGER_COLOUR_BEFORE, keepLedger.colourBefore)
                putString(K_LEDGER_COLOUR_LEFT, keepLedger.colourLeft)
                putString(K_LEDGER_BRIGHTNESS_BEFORE, keepLedger.brightnessBeforeDim)
                putBoolean(K_LEDGER_BRIGHTNESS_PICKED, keepLedger.brightnessPickedInGame)
                putBoolean(K_LEDGER_STICKS_OFF, keepLedger.sticksOffInGame)
                putBoolean(K_LEDGER_STICKS_ON, keepLedger.sticksOnInGame)
                putString(K_LEDGER_STICKS_BEFORE, keepLedger.sticksBefore.name)
            }
        }.commit()
        lastLit = Sticks.BOTH
        if (clearLedger) ledger = LightsLedger()
        brightnessBack = null
        _state.value = LightsSettings()
    }

    private fun updateLook(transform: (Look) -> Look) = update { it.copy(look = transform(it.look)) }

    fun setManage(on: Boolean) = update { it.copy(manage = on) }
    fun setEffect(effect: Effect) = updateLook { it.copy(effect = effect) }

    /** Same for both keeps the right colour, so Each stick shows it again. */
    fun setColours(same: Boolean) = updateLook { it.copy(same = same) }
    fun setLeft(rgb: Rgb) = updateLook { it.copy(left = rgb) }
    fun setRight(rgb: Rgb) = updateLook { it.copy(right = rgb) }

    /** Like a preset it turns Manage lights on; an effect without colours becomes Static. */
    fun pickColour(right: Boolean, rgb: Rgb) = update { s ->
        val look = if (right) s.look.copy(right = rgb) else s.look.copy(left = rgb)
        s.copy(manage = true, look = if (look.effect.usesColours) look else look.copy(effect = Effect.STATIC))
    }

    fun setSpeed(speed: Speed) = updateLook { it.copy(speed = speed) }
    fun setWhileCharging(rule: ChargingRule) = updateLook { it.copy(whileCharging = rule) }
    fun setScreenArea(area: ScreenArea) = updateLook { it.copy(screenArea = area) }
    fun setScreenSpots(left: ScreenSpot, right: ScreenSpot) = updateLook { it.copy(leftSpot = left.clamped, rightSpot = right.clamped) }
    fun setInGame(rule: InGameLights) = update { it.copy(inGame = rule) }
    fun setFlashOnReplaySave(on: Boolean) = update { it.copy(flashOnReplaySave = on) }

    /** Copies the preset's look into the global look and turns Manage lights on; false when [id] isn't a preset. */
    fun pick(id: String): Boolean {
        var found = false
        update { s ->
            val preset = Presets.all(s.presets).firstOrNull { it.id == id } ?: return@update s
            found = true
            s.copy(manage = true, look = s.look.picking(preset.look))
        }
        return found
    }

    /** Saves the global look as "Preset N"; null at [Presets.MAX_OWN]. */
    @Synchronized fun saveAsPreset(): Preset? {
        val s = value
        if (s.presets.size >= Presets.MAX_OWN) return null
        val preset = Preset(UUID.randomUUID().toString(), Presets.nextName(s.presets), s.look)
        update { it.copy(presets = it.presets + preset) }
        return preset
    }

    /** Built-ins and blank names are left alone. */
    fun rename(id: String, name: String) {
        val clean = name.trim().ifEmpty { return }
        update { s -> s.copy(presets = s.presets.map { if (it.id == id) it.renamed(clean) else it }) }
    }

    /** Built-ins can't be deleted: they aren't in the owner's list. */
    fun delete(id: String) = update { s -> s.copy(presets = s.presets.filterNot { it.id == id }) }

    /** Changes the ledger and writes it to disk before returning, so it is saved before the change it records. */
    @Synchronized fun editLedger(transform: (LightsLedger) -> LightsLedger): LightsLedger {
        val next = transform(ledger)
        if (next != ledger) {
            prefs.edit()
                .putBoolean(K_LEDGER_COLOUR, next.colourRecorded)
                .putString(K_LEDGER_COLOUR_BEFORE, next.colourBefore)
                .putString(K_LEDGER_COLOUR_LEFT, next.colourLeft)
                .putString(K_LEDGER_BRIGHTNESS_BEFORE, next.brightnessBeforeDim)
                .putBoolean(K_LEDGER_BRIGHTNESS_PICKED, next.brightnessPickedInGame)
                .putBoolean(K_LEDGER_STICKS_OFF, next.sticksOffInGame)
                .putBoolean(K_LEDGER_STICKS_ON, next.sticksOnInGame)
                .putString(K_LEDGER_STICKS_BEFORE, next.sticksBefore.name)
                .commit()
            ledger = next
        }
        return next
    }

    /**
     * First start only: when `voima_lights` holds nothing yet, moves power's light settings from
     * [power] (`voima_power`, read only) with the device's values now. Returns null when the store already existed.
     */
    @Synchronized fun migrateOnce(power: SharedPreferences, device: DeviceLights): Moved? {
        if (prefs.contains(K_SCHEMA)) return null
        val moved = LightsMigration.map(LightsMigration.read(power), device)
        // A reset that couldn't put the Thor's colour back leaves only the ledger; it still has to go back.
        if (ledger.isEmpty) editLedger { moved.ledger }
        setBrightnessBack(moved.writeBrightness?.let { BrightnessBack(it, over = device.brightness) })
        write(moved.settings)
        _state.value = moved.settings
        return moved
    }

    /**
     * Schema 1 stored the battery-colour charging rule under an earlier name. It was the only rule besides
     * [ChargingRule.KEEP], so any other value there becomes [ChargingRule.BEAT], in the look and in every preset.
     */
    private fun upgrade() {
        if (prefs.getInt(K_SCHEMA, SCHEMA) >= SCHEMA) return
        fun rule(old: String?) = if (old == null || old == ChargingRule.KEEP.name) old else ChargingRule.BEAT.name
        val presets = prefs.getString("presets", null)?.let { text ->
            runCatching { JSONArray(text) }.getOrNull()?.also { a ->
                for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    if (o.has("while_charging")) o.put("while_charging", rule(o.optString("while_charging")))
                }
            }?.toString() ?: text
        }
        prefs.edit()
            .putInt(K_SCHEMA, SCHEMA)
            .putString("while_charging", rule(prefs.getString("while_charging", null)))
            .putString("presets", presets)
            .commit()
    }

    private fun write(s: LightsSettings) {
        prefs.edit()
            .putInt(K_SCHEMA, SCHEMA)
            .putBoolean("manage", s.manage)
            .putLook(s.look)
            .putString("presets", presetsJson(s.presets))
            .putString("in_game", s.inGame.name)
            .putBoolean("flash_on_replay_save", s.flashOnReplaySave)
            .apply()
    }

    private fun read(): LightsSettings {
        val d = LightsSettings()
        return LightsSettings(
            manage = prefs.getBoolean("manage", d.manage),
            look = readLook(),
            presets = presets(prefs.getString("presets", null)),
            inGame = prefs.getString("in_game", null)?.let { enumOrNull<InGameLights>(it) } ?: d.inGame,
            flashOnReplaySave = prefs.getBoolean("flash_on_replay_save", d.flashOnReplaySave),
        )
    }

    private fun readLedger() = LightsLedger(
        colourRecorded = prefs.getBoolean(K_LEDGER_COLOUR, false),
        colourBefore = prefs.getString(K_LEDGER_COLOUR_BEFORE, null),
        brightnessBeforeDim = prefs.getString(K_LEDGER_BRIGHTNESS_BEFORE, null),
        brightnessPickedInGame = prefs.getBoolean(K_LEDGER_BRIGHTNESS_PICKED, false),
        sticksOffInGame = prefs.getBoolean(K_LEDGER_STICKS_OFF, false),
        sticksOnInGame = prefs.getBoolean(K_LEDGER_STICKS_ON, false),
        sticksBefore = readLit(K_LEDGER_STICKS_BEFORE),
        colourLeft = prefs.getString(K_LEDGER_COLOUR_LEFT, null),
    )

    private fun readLit(key: String) = prefs.getString(key, null)?.let { enumOrNull<Sticks>(it) } ?: Sticks.BOTH

    private fun readBrightnessBack() = prefs.getString(K_BRIGHTNESS_BACK, null)?.let { BrightnessBack(it, prefs.getString(K_BRIGHTNESS_OVER, null)) }

    private fun SharedPreferences.Editor.putLook(l: Look) = this
        .putString("effect", l.effect.name)
        .putBoolean("same", l.same)
        .putString("left", l.left.hex)
        .putString("right", l.right.hex)
        .putString("speed", l.speed.name)
        .putString("while_charging", l.whileCharging.name)
        .putBoolean("screen_custom", l.screenArea == ScreenArea.CUSTOM)
        .putBoolean("screen_dynamic", l.screenArea == ScreenArea.DYNAMIC)
        .putString("left_spot", l.leftSpot.encoded)
        .putString("right_spot", l.rightSpot.encoded)

    private fun readLook(): Look {
        val d = Look()
        fun str(key: String) = prefs.getString(key, null)
        return Look(
            effect = str("effect")?.let { enumOrNull<Effect>(it) } ?: d.effect,
            same = prefs.getBoolean("same", d.same),
            left = Rgb.parse(str("left")) ?: d.left,
            right = Rgb.parse(str("right")) ?: d.right,
            speed = str("speed")?.let { enumOrNull<Speed>(it) } ?: d.speed,
            whileCharging = str("while_charging")?.let { enumOrNull<ChargingRule>(it) } ?: d.whileCharging,
            screenArea = ScreenArea.of(prefs.getBoolean("screen_custom", false), prefs.getBoolean("screen_dynamic", false)),
            leftSpot = ScreenSpot.parse(str("left_spot")) ?: d.leftSpot,
            rightSpot = ScreenSpot.parse(str("right_spot")) ?: d.rightSpot,
        )
    }

    companion object {
        const val FILE = "voima_lights"
        private const val K_SCHEMA = "schema"
        private const val SCHEMA = 2
        private const val K_LEDGER_COLOUR = "ledger_colour"
        private const val K_LEDGER_COLOUR_BEFORE = "ledger_colour_before"
        private const val K_LEDGER_COLOUR_LEFT = "ledger_colour_left"
        private const val K_LEDGER_BRIGHTNESS_BEFORE = "ledger_brightness_before"
        private const val K_LEDGER_BRIGHTNESS_PICKED = "ledger_brightness_picked"
        private const val K_LEDGER_STICKS_OFF = "ledger_sticks_off"
        private const val K_LEDGER_STICKS_ON = "ledger_sticks_on"
        private const val K_LEDGER_STICKS_BEFORE = "ledger_sticks_before"
        private const val K_LAST_LIT = "last_lit"
        private const val K_BRIGHTNESS_BACK = "brightness_back"
        private const val K_BRIGHTNESS_OVER = "brightness_back_over"

        fun open(context: Context): LightsStore =
            LightsStore(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE))

        internal fun presetsJson(presets: List<Preset>): String = JSONArray().apply {
            presets.forEach { p ->
                put(JSONObject().apply {
                    put("id", p.id)
                    put("name", p.storedName)
                    put("effect", p.look.effect.name)
                    put("same", p.look.same)
                    put("left", p.look.left.hex)
                    put("right", p.look.right.hex)
                    put("speed", p.look.speed.name)
                    put("while_charging", p.look.whileCharging.name)
                    put("screen_custom", p.look.screenArea == ScreenArea.CUSTOM)
                    put("screen_dynamic", p.look.screenArea == ScreenArea.DYNAMIC)
                    put("left_spot", p.look.leftSpot.encoded)
                    put("right_spot", p.look.rightSpot.encoded)
                })
            }
        }.toString()

        /** Unreadable entries are skipped; at most [Presets.MAX_OWN] are kept. */
        internal fun presets(text: String?): List<Preset> {
            val a = text?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
            val d = Look()
            return (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id").ifEmpty { return@mapNotNull null }
                val look = Look(
                    effect = enumOrNull<Effect>(o.optString("effect")) ?: d.effect,
                    same = o.optBoolean("same", d.same),
                    left = Rgb.parse(o.optString("left")) ?: d.left,
                    right = Rgb.parse(o.optString("right")) ?: d.right,
                    speed = enumOrNull<Speed>(o.optString("speed")) ?: d.speed,
                    whileCharging = enumOrNull<ChargingRule>(o.optString("while_charging")) ?: d.whileCharging,
                    screenArea = ScreenArea.of(o.optBoolean("screen_custom"), o.optBoolean("screen_dynamic")),
                    leftSpot = ScreenSpot.parse(o.optString("left_spot")) ?: d.leftSpot,
                    rightSpot = ScreenSpot.parse(o.optString("right_spot")) ?: d.rightSpot,
                )
                Preset(id, o.optString("name").ifEmpty { "Preset" }, look)
            }.take(Presets.MAX_OWN)
        }
    }
}

internal inline fun <reified E : Enum<E>> enumOrNull(name: String): E? = enumValues<E>().firstOrNull { it.name == name }
