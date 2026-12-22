package fi.voima.thor.power.device

/** One core's jiffies from `/proc/stat`. Idle counts idle and iowait. */
data class CoreTimes(val busy: Long, val total: Long)

object ProcStat {
    const val PATH = "/proc/stat"

    /** Per-core times by cpu number. Offline cores are absent from the file and so from the map. */
    fun parse(text: String): Map<Int, CoreTimes> {
        val out = HashMap<Int, CoreTimes>(8)
        var pos = 0
        val len = text.length
        while (pos < len) {
            val nl = text.indexOf('\n', pos)
            val end = if (nl < 0) len else nl
            var i = pos
            while (i < end && text[i] <= ' ') i++
            if (i + 3 < end && text[i] == 'c' && text[i + 1] == 'p' && text[i + 2] == 'u' && text[i + 3] in '0'..'9') {
                i += 3
                var cpu = 0
                while (i < end && text[i] in '0'..'9') cpu = cpu * 10 + (text[i++] - '0')
                if (i < end && text[i] <= ' ') {
                    var f0 = 0L; var f1 = 0L; var f2 = 0L; var f3 = 0L
                    var f4 = 0L; var f5 = 0L; var f6 = 0L; var f7 = 0L
                    var count = 0
                    while (i < end && count < 8) {
                        while (i < end && text[i] <= ' ') i++
                        if (i >= end || text[i] !in '0'..'9') break
                        var v = 0L
                        while (i < end && text[i] in '0'..'9') v = v * 10 + (text[i++] - '0')
                        when (count) {
                            0 -> f0 = v; 1 -> f1 = v; 2 -> f2 = v; 3 -> f3 = v
                            4 -> f4 = v; 5 -> f5 = v; 6 -> f6 = v; 7 -> f7 = v
                        }
                        count++
                    }
                    if (count >= 4) {
                        val idle = f3 + f4
                        val busy = f0 + f1 + f2 + f5 + f6 + f7
                        out[cpu] = CoreTimes(busy, busy + idle)
                    }
                }
            } else if (out.isNotEmpty() && (i + 2 >= end || text[i] != 'c' || text[i + 1] != 'p' || text[i + 2] != 'u')) {
                // In /proc/stat all cpu* lines come first; stop before the huge intr/softirq lines.
                break
            }
            pos = end + 1
        }
        return out
    }

    /** Busy % per core between two reads; cores missing from either read or with no elapsed time are left out. */
    fun busyPercent(before: Map<Int, CoreTimes>, after: Map<Int, CoreTimes>): Map<Int, Int> {
        val out = HashMap<Int, Int>(after.size)
        for ((cpu, now) in after) {
            val prev = before[cpu] ?: continue
            val total = now.total - prev.total
            val busy = now.busy - prev.busy
            if (total > 0 && busy >= 0) out[cpu] = (busy * 100 / total).toInt().coerceIn(0, 100)
        }
        return out
    }
}

data class MemInfo(val totalKb: Long, val availableKb: Long) {
    val usedKb: Long get() = totalKb - availableKb
}

object ProcMeminfo {
    const val PATH = "/proc/meminfo"

    fun parse(text: String): MemInfo? {
        var total: Long? = null
        var avail: Long? = null
        var pos = 0
        val len = text.length
        while (pos < len) {
            val nl = text.indexOf('\n', pos)
            val end = if (nl < 0) len else nl
            var i = pos
            while (i < end && text[i] <= ' ') i++
            val colon = text.indexOf(':', i)
            if (colon in (i + 1) until end) {
                val keyLen = colon - i
                val isTotal = keyLen == 8 && text.regionMatches(i, "MemTotal", 0, 8)
                val isAvail = !isTotal && keyLen == 12 && text.regionMatches(i, "MemAvailable", 0, 12)
                if (isTotal || isAvail) {
                    var vPos = colon + 1
                    while (vPos < end && text[vPos] <= ' ') vPos++
                    var v = 0L
                    var digits = 0
                    while (vPos < end && text[vPos] in '0'..'9') {
                        val digit = text[vPos++] - '0'
                        if (v > (Long.MAX_VALUE - digit) / 10) return null
                        v = v * 10 + digit
                        digits++
                    }
                    if (digits > 0) {
                        if (isTotal) total = v else avail = v
                        if (total != null && avail != null) break
                    }
                }
            }
            pos = end + 1
        }
        val t = total ?: return null
        val a = avail ?: return null
        return if (t > 0L && a <= t) MemInfo(t, a) else null
    }
}
