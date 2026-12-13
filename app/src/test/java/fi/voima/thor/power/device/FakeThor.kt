package fi.voima.thor.power.device

/** A map of path to file text, listing a directory's children from the keys below it. */
class FakeFs(val files: MutableMap<String, String> = mutableMapOf()) : SysFs {
    override fun read(path: String): String? = files[path]?.trim()
    override fun list(dir: String): List<String> =
        files.keys.filter { it.startsWith("$dir/") }.map { it.removePrefix("$dir/").substringBefore('/') }.distinct()
}

/** A Thor-shaped tree. The tables are made up for tests; the real ones are read on the device. */
object FakeThor {
    const val CPUFREQ = "/sys/devices/system/cpu/cpufreq"
    val SMALL = listOf(307200, 499200, 691200, 902400, 1094400, 1209600, 1401600, 1612800, 1804800, 2016000)
    val MID = listOf(499200, 806400, 1113600, 1401600, 1708800, 2016000, 2304000, 2611200, 2803200)
    val BIG = listOf(595200, 902400, 1209600, 1497600, 1804800, 2112000, 2419200, 2726400, 3014400, 3187200)
    val GPU_HZ = listOf(719000000L, 680000000, 615000000, 550000000, 492000000, 401000000, 348000000, 295000000, 220000000)
    const val GOVS = "walt schedutil performance powersave"

    fun fs(big: List<Int> = BIG, govs: String = GOVS): FakeFs = FakeFs().apply {
        policy(0, "0 1 2", SMALL, govs)
        policy(3, "3 4 5 6", MID, govs)
        policy(7, "7", big, govs)
        files["/sys/devices/system/cpu/possible"] = "0-7\n"
        files["/sys/devices/system/cpu/online"] = "0-7\n"
        files["/sys/class/kgsl/kgsl-3d0/gpu_available_frequencies"] = GPU_HZ.joinToString(" ") + " \n"
        files["/sys/class/gpio5_pwm2/period"] = "50000\n"
    }

    fun FakeFs.policy(id: Int, cpus: String, table: List<Int>, govs: String = GOVS) {
        val d = "$CPUFREQ/policy$id"
        files["$d/related_cpus"] = "$cpus\n"
        files["$d/scaling_available_frequencies"] = table.joinToString(" ") + " \n"
        files["$d/cpuinfo_min_freq"] = "${table.first()}\n"
        files["$d/cpuinfo_max_freq"] = "${table.last()}\n"
        files["$d/scaling_available_governors"] = "$govs\n"
    }
}
