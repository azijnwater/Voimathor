package fi.voima.thor.ui

fun appLabel(context: android.content.Context, pkg: String?): String {
    if (pkg == null) return "None"
    return runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)
}

fun mhz(khz: Int): String = if (khz >= 1_000_000) "%.2f GHz".format(khz / 1_000_000f) else "${khz / 1000} MHz"

fun duration(ms: Long): String {
    val m = ms / 60_000
    return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
}
