package fi.voima.thor.duo

import android.content.Context
import android.os.IBinder
import android.os.Parcel
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Sends one fixed read-only command to `PServerBinder` and returns decoded stdout, or throws. */
fun interface RootProbeCaller {
    fun call(command: String): String?
}

/** One fixed read-only root command, its readable label, its raw command (before framing), and its allowlist filter. */
internal data class FixedRootCommand(
    val label: String,
    val rawCommand: String,
    val maxLines: Int,
    val singleLine: Boolean = false,
    val filter: (String) -> List<String>,
)

data class RootProbeState(
    val running: Boolean = false,
    val tried: Boolean = false,
    val uidZero: Boolean? = null,
    val lines: List<String> = emptyList(),
) {
    fun reportLines(): List<String> = when {
        !tried -> listOf("Not tried (player did not press Check root service)")
        running -> listOf("Running…")
        else -> lines.ifEmpty { listOf("No output") }
    }
}

/**
 * Optional, player-triggered read-only probe of `PServerBinder` (transaction 0, `[command, "1"]`, UTF-8 stdout).
 *
 * Every command string is kept under 200 characters so `pservice`'s ~256-byte buffer never truncates it.
 * No single point of failure for multi-line replies (`pservice` returns only the first line of stdout):
 * 1. Method `tr`: pre-trims output and joins lines with ASCII 0x1F (`\037`) into one line.
 * 2. Method `file` (automatic fallback if `tr` returns empty or appears cut off near a buffer boundary):
 *    Kotlin pre-creates our own app's `cacheDir/r.tmp` with world-readable/writable mode so `pservice` only
 *    redirects stdout (`>cacheDir/r.tmp`), then Kotlin reads it directly and deletes it in a `finally` block
 *    (and [cleanupCache] also removes any leftover `r.tmp` on next app start after a crash).
 * 3. Method `chunk` (fallback if `file` cannot be read): fetches lines in a 15-line `sed -n` slice.
 *
 * Every output is filtered on-device through [RootFilters] and reports exact line/byte counts and empty reasons.
 * Never accepts player input, never writes system files or settings, never waits for events, never reads fan files.
 */
object RootProbe {
    const val SERVICE = "PServerBinder"
    const val CACHE_FILE_NAME = "r.tmp"
    private const val TX_CODE = 0
    private const val CMD_TIMEOUT_MS = 4_000L
    private const val TRUNCATION_SUSPECT_BYTES = 950
    internal const val LINE_SEP = '\u001f'

    private fun lsSpec(dir: String): FixedRootCommand {
        val slash = "${dir.trimEnd('/')}/"
        val raw = if (dir == SysPaths.GPU) {
            "ls -l $slash|grep -E 'clock|pwrlevel|busy|temp|model|freq'"
        } else {
            "ls -l $slash|tail -n +2"
        }
        return FixedRootCommand("ls -l $slash", raw, maxLines = 40, filter = RootFilters::filterLs)
    }

    /** The complete, fixed list of read-only commands run after `id` confirms uid=0. */
    internal val FOLLOWUP_SPECS: List<FixedRootCommand> = listOf(
        FixedRootCommand("getenforce", "getenforce", maxLines = 2, singleLine = true, filter = RootFilters::filterGetenforce),
    ) + SysPaths.FOLDERS.map(::lsSpec) + listOf(
        FixedRootCommand(
            "getevent -p",
            "getevent -p",
            maxLines = 250,
            filter = RootFilters::filterGetevent,
        ),
        FixedRootCommand(
            "dumpsys SurfaceFlinger --display-id",
            "dumpsys SurfaceFlinger --display-id",
            maxLines = 12,
            filter = RootFilters::filterSurfaceFlingerDisplayIds,
        ),
        FixedRootCommand(
            "service call SurfaceFlinger 1013",
            "service call SurfaceFlinger 1013",
            maxLines = 4,
            singleLine = true,
            filter = RootFilters::filterServiceCall,
        ),
        FixedRootCommand(
            "dumpsys display",
            "dumpsys display|grep -E 'Logical Display|DisplayDeviceInfo|mDisplayId=|RefreshRates|brightnessM'",
            maxLines = 36,
            filter = RootFilters::filterDumpsysDisplay,
        ),
        FixedRootCommand(
            "dumpsys window windows",
            "dumpsys window windows|grep -EA25 'Window #.*(retroidpocket|com\\.rp\\.|systemui|voima\\.duo)'|grep -E 'Window #|DisplayId|BaseLayer|ty=|fl=|Visib|Frames:|isOn'",
            maxLines = 80,
            filter = RootFilters::filterDumpsysWindows,
        ),
        FixedRootCommand(
            "dumpsys deviceidle",
            "dumpsys deviceidle|grep -E 'm(Deep|Light)Enabled|m(Light)?State=|mForceIdle|mScreenOn|mCharging'",
            maxLines = 16,
            filter = RootFilters::filterDumpsysDeviceIdle,
        ),
        FixedRootCommand(
            "dumpsys sensor_privacy",
            "dumpsys sensor_privacy|grep -E 'sensor=|is_enabled=|state_type=|toggle_type='",
            maxLines = 20,
            filter = RootFilters::filterSensorPrivacy,
        ),
        FixedRootCommand(
            "service list",
            "service list|grep -iE 'PServer|SettingsC|SurfaceF|display|window|activity|audio|proj|deviceidle|sensor_p|status|input|power|therm|retroid|moore|tcc|fan|map'",
            maxLines = 45,
            filter = RootFilters::filterServiceList,
        ),
        FixedRootCommand(
            "dumpsys audio",
            "dumpsys audio|grep -iE 'Equalizer|Dynamics|NXP|Dirac|Dolby|mMasterMute|SafeMedia'",
            maxLines = 30,
            filter = RootFilters::filterDumpsysAudio,
        ),
        FixedRootCommand(
            "dumpsys input",
            "dumpsys input|grep -EA3 'FocusedDisplayId|FocusedApplications|FocusedWindows|TouchMode'",
            maxLines = 36,
            filter = RootFilters::filterDumpsysInput,
        ),
        FixedRootCommand(
            "getprop (display/color/audio/soc)",
            "getprop|grep -E 'sf\\.|display\\.|audio\\.|soc\\.|hardware\\.(egl|vulkan)|vol_steps'",
            maxLines = 40,
            filter = RootFilters::filterGetprop,
        ),
        FixedRootCommand(
            "dumpsys package com.retroidpocket.dualscreen.assistant",
            "dumpsys package com.retroidpocket.dualscreen.assistant|grep -E 'Action:|Service|Receiver|com\\.(retroid|rp|ro)\\.'",
            maxLines = 50,
            filter = RootFilters::filterMakerPackage,
        ),
        FixedRootCommand(
            "dumpsys package com.retroidpocket.gamelauncher",
            "dumpsys package com.retroidpocket.gamelauncher|grep -E 'Action:|Service|Receiver|com\\.(retroid|rp|ro)\\.'",
            maxLines = 40,
            filter = RootFilters::filterMakerPackage,
        ),
    )

    val FOLLOWUP_COMMANDS: List<String> = FOLLOWUP_SPECS.map { it.rawCommand }

    internal fun trCommand(spec: FixedRootCommand): String =
        "${spec.rawCommand}|head -n ${spec.maxLines}|tr '\\n' '\\037'"

    internal fun fileCommand(spec: FixedRootCommand, path: String): String =
        "${spec.rawCommand}|head -n ${spec.maxLines}>$path"

    /** Deletes any leftover cache-file fallback file (e.g. after a crash). */
    fun cleanupCache(context: Context) {
        runCatching { File(context.cacheDir, CACHE_FILE_NAME).delete() }
    }

    private val scope = CoroutineScope(Dispatchers.IO)
    private var job: Job? = null
    private val _state = MutableStateFlow(RootProbeState())
    val state: StateFlow<RootProbeState> = _state.asStateFlow()

    fun start(context: Context? = null, caller: RootProbeCaller = RootProbeCaller(::binderCall)) {
        if (job?.isActive == true) return
        val cacheFile = context?.applicationContext?.let { File(it.cacheDir, CACHE_FILE_NAME) }
        Timeline.add("root", "probe started")
        _state.value = RootProbeState(running = true, tried = true)
        job = scope.launch {
            val res = runFixed(caller, cacheFile = cacheFile)
            _state.value = res
            Timeline.add("root", "probe finished (uidZero=${res.uidZero})")
        }
    }

    internal fun runFixed(
        caller: RootProbeCaller,
        timeoutMs: Long = CMD_TIMEOUT_MS,
        cacheFile: File? = null,
    ): RootProbeState {
        val out = mutableListOf<String>()
        val idResult = runOne(
            FixedRootCommand("id", "id", maxLines = 2, singleLine = true, filter = RootFilters::filterId),
            caller,
            timeoutMs,
            cacheFile = null,
        )
        out += "$ id"
        out += idResult.lines
        val isRoot = idResult.ok && idResult.raw.contains("uid=0")
        if (!isRoot) {
            out += "Stopped: PServerBinder did not return uid=0"
            return RootProbeState(running = false, tried = true, uidZero = false, lines = out)
        }
        for (spec in FOLLOWUP_SPECS) {
            val res = runOne(spec, caller, timeoutMs, cacheFile)
            out += "$ ${spec.label}"
            out += res.lines
        }
        return RootProbeState(running = false, tried = true, uidZero = true, lines = out)
    }

    private data class CmdOut(val ok: Boolean, val raw: String, val lines: List<String>)

    private fun runOne(
        spec: FixedRootCommand,
        caller: RootProbeCaller,
        timeoutMs: Long,
        cacheFile: File?,
    ): CmdOut {
        if (spec.singleLine) {
            return when (val res = attempt(timeoutMs) { caller.call(spec.rawCommand) }) {
                is Attempt.Skipped -> CmdOut(false, "", listOf("  skipped: ${res.why} (limit ${timeoutMs}ms)"))
                is Attempt.Done -> formatResult(spec, res.value.orEmpty(), "direct", emptyList())
            }
        }

        val notes = mutableListOf<String>()
        // Method 1: pipe through head + tr '\n' '\037' so multi-line output fits on pservice's single-line reply.
        val m1 = attempt(timeoutMs) { caller.call(trCommand(spec)) }
        val m1Text = (m1 as? Attempt.Done)?.value.orEmpty()
        val m1Bytes = m1Text.toByteArray(Charsets.UTF_8).size
        val m1Expanded = m1Text.replace(LINE_SEP, '\n').trimEnd('\n')
        val m1Suspicious = m1 !is Attempt.Done || m1Bytes == 0 || m1Bytes >= TRUNCATION_SUSPECT_BYTES

        if (!m1Suspicious) {
            return formatResult(spec, m1Expanded, "tr", notes)
        }
        notes += when (m1) {
            is Attempt.Skipped -> "tr:${m1.why}"
            is Attempt.Done -> if (m1Bytes == 0) "tr:0B" else "tr:${m1Bytes}B(may-be-cut)"
        }

        // Method 2: pre-create app-private cacheFile (666 while running), redirect stdout into it, read, delete in finally.
        if (cacheFile != null) {
            var fileText: String? = null
            var m2: Attempt<String?> = Attempt.Skipped("init")
            try {
                cacheFile.parentFile?.mkdirs()
                cacheFile.writeText("")
                cacheFile.setReadable(true, false)
                cacheFile.setWritable(true, false)
                m2 = attempt(timeoutMs) { caller.call(fileCommand(spec, cacheFile.absolutePath)) }
                fileText = runCatching {
                    if (cacheFile.isFile && cacheFile.canRead()) cacheFile.readText(Charsets.UTF_8).trimEnd('\n') else null
                }.getOrNull()
            } finally {
                runCatching { cacheFile.delete() }
            }
            if (!fileText.isNullOrBlank() && (fileText.lines().size > m1Expanded.lines().size || fileText.length >= m1Expanded.length || m1 !is Attempt.Done)) {
                return formatResult(spec, fileText, "cache-file", notes)
            }
            notes += when (m2) {
                is Attempt.Skipped -> "file:${m2.why}"
                is Attempt.Done -> "file:${if (fileText == null) "unreadable" else "${fileText.length}c"}"
            }
        }

        // Method 3: if Method 1 returned non-empty (even if large), keep it; otherwise try a 15-line sed chunk.
        if (m1Expanded.isNotBlank()) {
            return formatResult(spec, m1Expanded, "tr-partial", notes)
        }
        val chunkCmd = "${spec.rawCommand}|sed -n '1,15p'|tr '\\n' '\\037'"
        val m3 = attempt(timeoutMs) { caller.call(chunkCmd) }
        return when (m3) {
            is Attempt.Skipped -> CmdOut(false, "", listOf("  skipped: ${m3.why} (${notes.joinToString(", ")})"))
            is Attempt.Done -> formatResult(spec, m3.value.orEmpty().replace(LINE_SEP, '\n').trimEnd('\n'), "chunk", notes)
        }
    }

    private fun formatResult(spec: FixedRootCommand, expanded: String, method: String, notes: List<String>): CmdOut {
        val rawBytes = expanded.toByteArray(Charsets.UTF_8).size
        val noteSuffix = if (notes.isEmpty()) "" else ", fallback from ${notes.joinToString("; ")}"
        if (expanded.isBlank()) {
            return CmdOut(true, "", listOf("  (empty: 0 bytes via $method$noteSuffix)"))
        }
        val rawLines = expanded.lines().count { it.isNotBlank() }
        val kept = spec.filter(expanded)
        val formatted = if (kept.isEmpty()) {
            listOf("  (all $rawLines raw line(s) filtered out, $rawBytes bytes via $method$noteSuffix)")
        } else {
            val dropped = (rawLines - kept.size).coerceAtLeast(0)
            val meta = "  [method=$method$noteSuffix, kept ${kept.size}/$rawLines line(s), $dropped filtered, $rawBytes bytes]"
            listOf(meta) + kept.map { "  $it" }
        }
        return CmdOut(true, expanded, formatted)
    }

    @android.annotation.SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    internal fun binderCall(command: String): String? {
        val service = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, SERVICE) as IBinder?
            ?: error("$SERVICE not found")
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeStringArray(arrayOf(command, "1"))
            if (!service.transact(TX_CODE, data, reply, 0)) error("$SERVICE refused transaction")
            reply.createByteArray()?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() && it.trim() != "null" }
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}
