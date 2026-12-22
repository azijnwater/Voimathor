package fi.voima.thor.power.store

import fi.voima.thor.core.str
import fi.voima.thor.power.device.Limits
import org.json.JSONArray
import org.json.JSONObject

/** A setup as a file holds it, before its name is made unique and its values snapped to the tables. */
data class IncomingSetup(val name: String, val limits: Limits)

sealed interface SetupFileRead {
    data class Setups(val setups: List<IncomingSetup>) : SetupFileRead
    data object NotSetups : SetupFileRead
    data class OtherSoc(val soc: String) : SetupFileRead
}

/** Voimathor's setups file, `voimathor-power-setups` v1, for export and import. Values are kHz. */
object SetupFile {
    const val FORMAT = "voimathor-power-setups"
    const val VERSION = 1
    const val UNNAMED = "Imported setup"

    fun export(soc: String, setups: List<SavedSetup>): String = JSONObject().apply {
        put("format", FORMAT)
        put("version", VERSION)
        put("soc", soc)
        put("setups", JSONArray().apply {
            setups.forEach { s ->
                put(JSONObject().apply {
                    put("name", s.name)
                    put("cpu", JSONObject().apply { s.cpuKhz.toSortedMap().forEach { (id, khz) -> put(id.toString(), khz) } })
                    s.gpuKhz?.let { put("gpu", it) }
                })
            }
        })
    }.toString(2)

    /** A file-level SoC other than [soc] rejects the whole file; a file without one is accepted. */
    fun read(text: String, soc: String): SetupFileRead {
        val o = runCatching { JSONObject(text.trim()) }.getOrNull() ?: return SetupFileRead.NotSetups
        if (o.optString("format") != FORMAT || o.optInt("version", VERSION) != VERSION) return SetupFileRead.NotSetups
        val list = o.optJSONArray("setups") ?: return SetupFileRead.NotSetups
        val fileSoc = o.str("soc")
        if (fileSoc != null && fileSoc != soc) return SetupFileRead.OtherSoc(fileSoc)
        val setups = (0 until list.length()).mapNotNull { list.optJSONObject(it) }.mapNotNull(::setup)
        return SetupFileRead.Setups(setups)
    }

    /** [name], or `name (2)`, `name (3)`... when [taken] already has it. */
    fun uniqueName(name: String, taken: Set<String>): String {
        if (name !in taken) return name
        return generateSequence(2) { it + 1 }.map { "$name ($it)" }.first { it !in taken }
    }

    private fun setup(o: JSONObject): IncomingSetup? {
        val cpu = khzByKey(o.optJSONObject("cpu")).mapNotNull { (k, v) -> k.toIntOrNull()?.takeIf { it >= 0 }?.let { it to v } }.toMap()
        val gpu = o.optLong("gpu", 0).takeIf { it in 1..Int.MAX_VALUE }?.toInt()
        return incoming(o.str("name"), cpu, gpu)
    }

    private fun incoming(name: String?, cpu: Map<Int, Int>, gpu: Int?): IncomingSetup? {
        if (cpu.isEmpty() && gpu == null) return null
        return IncomingSetup(name?.trim()?.ifEmpty { null } ?: UNNAMED, Limits(cpu, gpu))
    }

    private fun khzByKey(o: JSONObject?): Map<String, Int> = o?.keys()?.asSequence()
        ?.mapNotNull { k -> o.optLong(k, 0).takeIf { it in 1..Int.MAX_VALUE }?.let { k to it.toInt() } }
        ?.toMap().orEmpty()

    private fun JSONObject.str(key: String): String? = if (has(key) && !isNull(key)) optString(key) else null
}
