package fi.voima.thor.duo

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** State of the guided 60-second settings watcher. */
data class SettingsWatchState(
    val running: Boolean = false,
    val remainingMs: Long = 0L,
    val tried: Boolean = false,
    val durationSec: Int = 0,
    val changes: List<String> = emptyList(),
) {
    fun lines(): List<String> = when {
        !tried -> listOf("Not tried yet")
        changes.isEmpty() -> listOf("Watched for ${durationSec}s: no hardware settings changed")
        else -> listOf("Watched for ${durationSec}s, ${changes.size} change(s):") + changes
    }
}

/**
 * Watches hardware-related rows in Settings.System and Settings.Global for up to [LIMIT_MS] while the player switches
 * Retroid's own fan, power and layout modes. Only numeric/boolean values passing [MakerSettings] are ever recorded.
 */
object SettingsWatch {
    const val LIMIT_MS = 60_000L
    private const val POLL_MS = 1_000L
    private const val MAX_CHANGES = 80

    private val scope = CoroutineScope(Dispatchers.IO)
    private var job: Job? = null
    private val _state = MutableStateFlow(SettingsWatchState())
    val state: StateFlow<SettingsWatchState> = _state.asStateFlow()

    fun start(context: Context) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        val began = SystemClock.elapsedRealtime()
        val changes = mutableListOf<String>()
        _state.value = SettingsWatchState(running = true, remainingMs = LIMIT_MS, tried = true, durationSec = 0, changes = emptyList())
        job = scope.launch {
            var last = snapshot(app)
            try {
                while (true) {
                    val elapsed = SystemClock.elapsedRealtime() - began
                    if (elapsed >= LIMIT_MS) break
                    _state.value = SettingsWatchState(
                        running = true,
                        remainingMs = (LIMIT_MS - elapsed).coerceAtLeast(0L),
                        tried = true,
                        durationSec = (elapsed / 1000).toInt(),
                        changes = changes.toList(),
                    )
                    delay(POLL_MS)
                    val now = snapshot(app)
                    val sec = ((SystemClock.elapsedRealtime() - began) / 1000).toInt()
                    diff(last, now, sec).forEach { line ->
                        if (changes.size < MAX_CHANGES) changes += line
                        Timeline.add("setting", line)
                    }
                    last = now
                }
            } finally {
                val sec = ((SystemClock.elapsedRealtime() - began) / 1000).toInt()
                _state.value = SettingsWatchState(
                    running = false,
                    remainingMs = 0L,
                    tried = true,
                    durationSec = sec,
                    changes = changes.toList(),
                )
            }
        }
    }

    fun stop() {
        job?.cancel()
    }

    internal fun diff(before: Map<String, String>, after: Map<String, String>, atSec: Int): List<String> {
        val keys = (before.keys + after.keys).sorted()
        return buildList {
            for (k in keys) {
                val a = before[k]
                val b = after[k]
                if (a != b) add("+${atSec}s: $k: ${a ?: "(unset)"} -> ${b ?: "(unset)"}")
            }
        }
    }

    internal fun snapshot(context: Context): Map<String, String> = buildMap {
        readTable(context, Settings.System.CONTENT_URI, "system", this)
        readTable(context, Settings.Global.CONTENT_URI, "global", this)
    }

    private fun readTable(context: Context, uri: android.net.Uri, prefix: String, out: MutableMap<String, String>) {
        runCatching {
            context.contentResolver.query(uri, arrayOf("name", "value"), null, null, null)?.use { rows ->
                while (rows.moveToNext()) {
                    val name = rows.getString(0) ?: continue
                    val value = rows.getString(1)
                    val safe = MakerSettings.safeValue(name, value) ?: continue
                    out["$prefix/$name"] = safe
                }
            }
        }
    }
}
