package fi.voima.thor.power.store

import fi.voima.thor.panel.controls.ControllerStyle
import fi.voima.thor.core.str
import fi.voima.thor.power.device.FanMode
import fi.voima.thor.power.device.PowerMode
import fi.voima.thor.power.device.PowerPlans
import fi.voima.thor.power.gyro.GyroConfig
import fi.voima.thor.power.gyro.GyroHoldButton
import fi.voima.thor.power.gyro.GyroMode
import org.json.JSONArray
import org.json.JSONObject

/** The JSON and text forms `voima_power` keeps per-game entries, saved setups, the ledger and lists in. */
internal object PowerJson {
    private const val STOCK = "STOCK"
    private const val SETUP = "setup:"

    fun games(games: Collection<GameSettings>): String = JSONArray().apply {
        games.forEach { g ->
            put(JSONObject().apply {
                put("pkg", g.pkg)
                g.mode?.let { put("mode", modeText(it)) }
                g.fan?.let { put("fan", it.name) }
                g.share?.let { put("share", it.name) }
                g.park?.let { put("park", it) }
                g.priority?.let { put("priority", it.name) }
                g.overlay?.let { put("overlay", it) }
                g.wattLimit?.let { put("wattLimit", it) }
                g.buttons?.let { put("buttons", it.name) }
                g.fanSpeed?.let { put("fanSpeed", it) }
                g.gyro?.takeIf { it.active }?.let { gyro ->
                    put("gyro", JSONObject().apply {
                        put("mode", gyro.mode.name)
                        put("hold", gyro.hold.name)
                        put("sensitivity", gyro.sensitivity)
                        put("invertY", gyro.invertY)
                    })
                }
            })
        }
    }.toString()

    fun games(text: String?): List<GameSettings> = objects(text).mapNotNull { o ->
        val pkg = o.optString("pkg").ifEmpty { return@mapNotNull null }
        val gyro = o.optJSONObject("gyro")?.let { g ->
            val mode = g.str("mode")?.let { enumOrNull<GyroMode>(it) } ?: GyroMode.OFF
            if (mode == GyroMode.OFF) null else GyroConfig(
                mode = mode,
                hold = GyroHoldButton.of(g.str("hold")) ?: GyroHoldButton.L2,
                sensitivity = g.optInt("sensitivity", GyroConfig.DEFAULT_SENSITIVITY),
                invertY = g.optBoolean("invertY", false),
            ).normalized()
        }
        GameSettings(
            pkg = pkg,
            mode = o.str("mode")?.let(::mode),
            fan = o.str("fan")?.let { FanMode.fromName(it) },
            share = o.str("share")?.let { enumOrNull<FrameShare>(it) },
            park = if (o.has("park")) o.optBoolean("park") else null,
            priority = o.str("priority")?.let { enumOrNull<Priority>(it) },
            overlay = if (o.has("overlay")) o.optBoolean("overlay") else null,
            wattLimit = if (o.has("wattLimit")) o.optInt("wattLimit") else null,
            buttons = o.str("buttons")?.let { enumOrNull<ControllerStyle>(it) },
            fanSpeed = if (o.has("fanSpeed")) o.optInt("fanSpeed") else null,
            gyro = gyro,
        )
    }

    fun setups(setups: List<SavedSetup>): String = JSONArray().apply {
        setups.forEach { s ->
            put(JSONObject().apply {
                put("id", s.id)
                put("name", s.name)
                put("cpu", JSONObject().apply { s.cpuKhz.toSortedMap().forEach { (id, khz) -> put(id.toString(), khz) } })
                s.gpuKhz?.let { put("gpu", it) }
            })
        }
    }.toString()

    fun setups(text: String?): List<SavedSetup> = objects(text).mapNotNull { o ->
        val id = o.optString("id").ifEmpty { return@mapNotNull null }
        val cpu = o.optJSONObject("cpu")
        SavedSetup(
            id = id,
            name = o.optString("name"),
            cpuKhz = cpu?.keys()?.asSequence()?.mapNotNull { k -> k.toIntOrNull()?.let { it to cpu.optInt(k) } }?.toMap().orEmpty(),
            gpuKhz = if (o.has("gpu")) o.optInt("gpu") else null,
        )
    }

    fun ledger(l: Ledger): String = JSONObject().apply {
        put("governors", JSONObject().apply { l.governors.toSortedMap().forEach { (id, g) -> put(id.toString(), g) } })
        put("frames", JSONArray(l.framePackages.sorted()))
        if (l.fanDriven) put("fanDriven", true)
        l.fanBefore?.let { put("fanBefore", it) }
        put("offline", JSONArray(l.offlineCores.sorted()))
        l.perfModeBefore?.let {
            put("perfModeBefore", it)
            put(PERF_AT_START, true)
        }
        l.layout?.let { put("layout", JSONObject().put("before", it.before.name).put("set", it.set.name).put("boot", it.boot)) }
    }.toString()

    fun ledger(text: String?): Ledger {
        val o = text?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return Ledger()
        val governors = o.optJSONObject("governors")
        val frames = o.optJSONArray("frames")
        val offline = o.optJSONArray("offline")
        return Ledger(
            governors = governors?.keys()?.asSequence()?.mapNotNull { k -> k.toIntOrNull()?.let { it to governors.optString(k) } }?.toMap().orEmpty(),
            framePackages = frames?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() }.toSet() }.orEmpty(),
            fanDriven = o.optBoolean("fanDriven"),
            fanBefore = if (o.has("fanBefore")) o.optInt("fanBefore") else null,
            offlineCores = offline?.let { a -> (0 until a.length()).map { a.optInt(it, -1) }.filter { it >= 0 }.toSet() }.orEmpty(),
            perfModeBefore = when {
                !o.has("perfModeBefore") -> null
                o.optBoolean(PERF_AT_START) -> o.optInt("perfModeBefore")
                // Builds before PERF_AT_START recorded the first mode above Standard seen while managing, which may be
                // one the vendor set meanwhile. Standard takes its place: kept as the first record, it also outlasts the
                // old value the root helper still puts back once while the app is replaced.
                else -> PowerPlans.PERF_STANDARD
            },
            layout = o.optJSONObject("layout")?.let { c ->
                LayoutChange(
                    before = c.str("before")?.let { enumOrNull<ControllerStyle>(it) } ?: return@let null,
                    set = c.str("set")?.let { enumOrNull<ControllerStyle>(it) } ?: return@let null,
                    boot = c.optInt("boot"),
                )
            },
        )
    }

    /** Marks a ledger's performance mode as the one found when power first tuned. */
    private const val PERF_AT_START = "perfModeAtStart"

    fun curve(points: List<FanPoint>): String = points.joinToString(",") { "${it.tempC}:${it.percent}" }

    /** `temp:percent,temp:percent`; numbers may have decimals. Unreadable pairs are skipped. */
    fun curve(text: String?): List<FanPoint> = text.orEmpty().split(',').mapNotNull { pair ->
        val parts = pair.split(':')
        if (parts.size != 2) return@mapNotNull null
        val t = parts[0].trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: return@mapNotNull null
        val p = parts[1].trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: return@mapNotNull null
        FanPoint(Math.round(t).toInt(), Math.round(p).toInt())
    }

    private fun modeText(m: GameMode): String = when (m) {
        is GameMode.Of -> m.mode.name
        is GameMode.Setup -> SETUP + m.id
        GameMode.Stock -> STOCK
    }

    private fun mode(text: String): GameMode? = when {
        text == STOCK -> GameMode.Stock
        text.startsWith(SETUP) -> GameMode.Setup(text.removePrefix(SETUP))
        else -> enumOrNull<PowerMode>(text)?.let { GameMode.Of(it) }
    }

    private fun objects(text: String?): List<JSONObject> {
        val a = text?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }

    private fun JSONObject.str(key: String): String? = if (has(key) && !isNull(key)) optString(key) else null
}

internal inline fun <reified E : Enum<E>> enumOrNull(name: String): E? = enumValues<E>().firstOrNull { it.name == name }
