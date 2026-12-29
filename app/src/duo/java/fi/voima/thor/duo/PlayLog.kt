package fi.voima.thor.duo

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Adaptive play log: samples at 1 s while clocks, GPU, modes, charging or focus change, relaxing to 2 s when steady.
 * Captures CPU current + min..max clocks, GPU clock/load, key temperatures, power, charging, display rates,
 * focus_change, and hardware modes. Ends after [LIMIT_MS] or when stopped.
 */
object PlayLog {
    const val LIMIT_MS = 10 * 60_000L
    private const val FAST_MS = 1_000L
    private const val STEADY_MS = 2_000L

    private val scope = CoroutineScope(Dispatchers.Default)
    private var job: Job? = null
    private val _elapsedMs = MutableStateFlow<Long?>(null)
    private val _rows = MutableStateFlow(0)

    /** How long it has run; null while it doesn't. */
    val elapsedMs: StateFlow<Long?> = _elapsedMs.asStateFlow()

    /** Number of data rows recorded in the latest run. */
    val rows: StateFlow<Int> = _rows.asStateFlow()

    fun file(context: Context) = File(reportFolder(context), "play-log.txt")

    fun start(context: Context) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        _elapsedMs.value = 0
        _rows.value = 0
        Timeline.add("playlog", "started")
        job = scope.launch {
            try {
                val columns = columns(app)
                val out = file(app)
                out.writeText(columns.joinToString(",") { it.first } + "\n")
                val began = SystemClock.elapsedRealtime()
                var prevValues = ""
                while (true) {
                    val at = SystemClock.elapsedRealtime() - began
                    if (at >= LIMIT_MS) break
                    _elapsedMs.value = at
                    val line = row(at, columns.drop(1).map { it.second })
                    out.appendText("$line\n")
                    _rows.value = _rows.value + 1
                    val valuesOnly = line.substringAfter(',')
                    val changed = prevValues.isNotEmpty() && valuesOnly != prevValues
                    prevValues = valuesOnly
                    delay(if (changed) FAST_MS else STEADY_MS)
                }
            } finally {
                Timeline.add("playlog", "stopped (${_rows.value} rows)")
                _elapsedMs.value = null
            }
        }
    }

    fun stop() {
        job?.cancel()
    }

    internal fun row(atMs: Long, reads: List<() -> Any?>): String =
        (listOf<Any?>(atMs / 1000) + reads.map { read -> runCatching(read).getOrNull() }).joinToString(",") {
            when (it) {
                null -> "-"
                is Float -> String.format(Locale.US, "%.1f", it)
                else -> it.toString()
            }
        }

    /** What this device lets an app read, looked up once. The fan's own files stay unread; its mode comes from the settings. */
    private fun columns(context: Context): List<Pair<String, () -> Any?>> {
        val sys = SysPaths()
        val power = context.getSystemService(PowerManager::class.java)
        val dm = context.getSystemService(DisplayManager::class.java)
        fun setting(name: String) = Settings.System.getString(context.contentResolver, name)?.toIntOrNull()
        val files = buildList<Pair<String, () -> Any?>> {
            sys.cpuClusters().forEach { c ->
                add("cpu${c.policy} MHz" to { sys.read("${c.dir}/scaling_cur_freq")?.toLongOrNull()?.takeIf { it > 0L }?.div(1000) })
                add("cpu${c.policy} min..max" to {
                    val mn = sys.read("${c.dir}/scaling_min_freq")?.toLongOrNull()?.div(1000)
                    val mx = sys.read("${c.dir}/scaling_max_freq")?.toLongOrNull()?.div(1000)
                    if (mn != null && mx != null && mx > 0L) "$mn..$mx" else null
                })
            }
            add("gpu MHz" to { sys.read("${SysPaths.GPU}/clock_mhz")?.toIntOrNull()?.takeIf { it > 0 } })
            add("gpu %" to { sys.read("${SysPaths.GPU}/gpu_busy_percentage")?.removeSuffix("%")?.trim()?.toIntOrNull() })
            val wantedZones = setOf("cpuss-0", "cpuss-1", "gpuss-0", "gpuss-1", "ddr", "sys-therm-0")
            sys.names(SysPaths.THERMAL).orEmpty().filter { it.startsWith("thermal_zone") }
                .mapNotNull { zone -> sys.read("${SysPaths.THERMAL}/$zone/type")?.takeIf { it in wantedZones }?.let { it to zone } }
                .forEach { (type, zone) -> add("$type °C" to { sys.read("${SysPaths.THERMAL}/$zone/temp")?.toFloatOrNull()?.div(1000) }) }
        }.filter { (_, read) -> read() != null }
        val displays = dm.displays.filter { it.flags and Display.FLAG_PRIVATE == 0 }.sortedBy { it.displayId }
            .map { d -> "screen${d.displayId} Hz" to { dm.getDisplay(d.displayId)?.refreshRate } }
        return listOf<Pair<String, () -> Any?>>("s" to { null }) + files + displays + listOf(
            "power W" to { batteryNow(context).watts },
            "charging" to { if (batteryNow(context).charging) 1 else 0 },
            "plugged" to { batteryNow(context).plugged },
            "battery °C" to { batteryNow(context).celsius },
            "battery mA" to { batteryNow(context).milliamps },
            "battery %" to { batteryNow(context).percent },
            "focus_change" to { setting("focus_change") },
            "heat status" to { power.currentThermalStatus },
            "fan_mode" to { setting("fan_mode") },
            "performance_mode" to { setting("performance_mode") },
        )
    }
}
