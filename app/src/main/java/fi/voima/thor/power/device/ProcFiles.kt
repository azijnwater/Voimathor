package fi.voima.thor.power.device

/** One core's jiffies from `/proc/stat`. Idle counts idle and iowait. */
data class CoreTimes(val busy: Long, val total: Long)

object ProcStat {
    const val PATH = "/proc/stat"
    private val CORE = Regex("^cpu(\\d+)\\s+(.*)$")

    /** Per-core times by cpu number. Offline cores are absent from the file and so from the map. */
    fun parse(text: String): Map<Int, CoreTimes> = text.lineSequence().mapNotNull { line ->
        val m = CORE.find(line.trim()) ?: return@mapNotNull null
        val f = m.groupValues[2].split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }
        if (f.size < 4) return@mapNotNull null
        val idle = f[3] + f.getOrElse(4) { 0 }
        val busy = f[0] + f[1] + f[2] + f.getOrElse(5) { 0 } + f.getOrElse(6) { 0 } + f.getOrElse(7) { 0 }
        m.groupValues[1].toInt() to CoreTimes(busy, busy + idle)
    }.toMap()

    /** Busy % per core between two reads; cores missing from either read or with no elapsed time are left out. */
    fun busyPercent(before: Map<Int, CoreTimes>, after: Map<Int, CoreTimes>): Map<Int, Int> =
        after.mapNotNull { (cpu, now) ->
            val prev = before[cpu] ?: return@mapNotNull null
            val total = now.total - prev.total
            val busy = now.busy - prev.busy
            if (total <= 0 || busy < 0) null else cpu to (busy * 100 / total).toInt().coerceIn(0, 100)
        }.toMap()
}

data class MemInfo(val totalKb: Long, val availableKb: Long) {
    val usedKb: Long get() = totalKb - availableKb
}

object ProcMeminfo {
    const val PATH = "/proc/meminfo"

    fun parse(text: String): MemInfo? {
        val values = text.lineSequence().mapNotNull { line ->
            val key = line.substringBefore(':', "").trim()
            val kb = line.substringAfter(':', "").trim().split(Regex("\\s+")).firstOrNull()?.toLongOrNull()
            if (key.isEmpty() || kb == null) null else key to kb
        }.toMap()
        return MemInfo(values["MemTotal"] ?: return null, values["MemAvailable"] ?: return null)
    }
}
