package fi.voima.thor.lights

import fi.voima.thor.core.str
import android.content.SharedPreferences
import org.json.JSONObject
import java.util.UUID

/** The colour key and the brightness as read on the device now; null means the key was absent. */
data class DeviceLights(val colour: String?, val brightness: String?)

/** Power's stick-light values in `voima_power`, as stored; null means the key was absent. */
data class PowerLights(
    val mode: String? = null,
    val leftRgb: Int? = null,
    val leftPercent: Int? = null,
    val rightRgb: Int? = null,
    val rightPercent: Int? = null,
    /** Power's ledger had a `lights` entry: power changed the lights. */
    val ledger: PowerLightsEntry? = null,
)

data class PowerLightsEntry(val colour: String?, val brightness: String?)

/** What the first start makes: the settings, the ledger, a brightness to write back once (or null), and a log line. */
data class Moved(val settings: LightsSettings, val ledger: LightsLedger, val writeBrightness: String?, val log: String)

/** Moves the light settings power used to keep into lights' own store, once. */
object LightsMigration {
    private val POWER_DEFAULT = Rgb.of(0x3F6BFF)

    fun map(power: PowerLights, device: DeviceLights): Moved {
        val deviceLook = Look.staticOf(StickPair.parse(device.colour) ?: StickPair.both(Look.THOR_BLUE))
        // The owner's colours: the old Manual look when power ran it; else the colour from before power changed the
        // lights (the key may show power's last Battery or Heat frame, or what an older hand-back put back); else the key.
        val mine = if (power.mode == "MANUAL") {
            Look.staticOf(StickPair(manual(power.leftRgb, power.leftPercent), manual(power.rightRgb, power.rightPercent)))
        } else {
            StickPair.parse(power.ledger?.colour)?.let(Look::staticOf) ?: deviceLook
        }
        val (manage, look) = when (power.mode) {
            "BATTERY" -> true to mine.copy(effect = Effect.BATTERY)
            "HEAT" -> true to mine.copy(effect = Effect.TEMPERATURE)
            "MANUAL" -> true to mine
            else -> false to deviceLook
        }
        val myColours = Preset(UUID.randomUUID().toString(), Presets.MY_COLOURS, mine)
        val ledger = power.ledger?.let { LightsLedger().colour(it.colour) } ?: LightsLedger()
        val writeBrightness = power.ledger?.brightness?.takeUnless { sameNumber(it, device.brightness) }
        val log = "Lights moved over: power mode ${power.mode ?: "none"}, manage $manage, effect ${look.effect.label}, " +
            "My colours ${mine.colours.keyValue}" +
            (if (power.ledger != null) ", ledger colour ${power.ledger.colour}" else "") +
            (writeBrightness?.let { ", brightness back to $it" } ?: "")
        return Moved(LightsSettings(manage = manage, look = look, presets = listOf(myColours)), ledger, writeBrightness, log)
    }

    /** Reads power's light keys; power's file is never written. */
    fun read(power: SharedPreferences): PowerLights {
        fun int(key: String) = if (power.contains(key)) power.getInt(key, 0) else null
        val entry = power.getString("ledger", null)
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.optJSONObject("lights")
            ?.let { PowerLightsEntry(it.str("color"), it.str("brightness")) }
        return PowerLights(
            mode = power.getString("lights", null),
            leftRgb = int("left_rgb"),
            leftPercent = int("left_brightness"),
            rightRgb = int("right_rgb"),
            rightPercent = int("right_brightness"),
            ledger = entry,
        )
    }

    /** Old Manual: the per-stick brightness (10 to 100 %) baked into the colour. */
    private fun manual(rgb: Int?, percent: Int?): Rgb =
        (rgb?.let(Rgb::of) ?: POWER_DEFAULT).scaled((percent ?: 100).coerceIn(10, 100) / 100.0)

    /** Two brightness values as numbers (`1` and `1.0` are the same), else as text. */
    internal fun sameNumber(a: String?, b: String?): Boolean {
        val x = a?.trim()?.toDoubleOrNull()
        val y = b?.trim()?.toDoubleOrNull()
        return if (x != null && y != null) x == y else a?.trim() == b?.trim()
    }

    private fun JSONObject.str(key: String): String? = if (has(key) && !isNull(key)) optString(key) else null
}
