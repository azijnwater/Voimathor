package fi.voima.thor.duo

import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Chronological timeline of app, panel, input, display, lid and hardware-setting events with wall-clock and
 * monotonic timestamps so causes (e.g. a button press closing the panel) can be matched directly.
 */
object Timeline {
    private const val MAX_EVENTS = 250
    private val startedAtMs = SystemClock.elapsedRealtime()
    private val _events = MutableStateFlow<List<String>>(emptyList())
    val events: StateFlow<List<String>> = _events.asStateFlow()

    fun add(category: String, detail: String) {
        val now = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        val elapsedSec = (SystemClock.elapsedRealtime() - startedAtMs) / 1000.0
        val line = String.format(Locale.US, "%s (+%.1fs) [%s] %s", now, elapsedSec, category, detail)
        _events.update { cur ->
            if (cur.size >= MAX_EVENTS) cur.drop(1) + line else cur + line
        }
    }

    fun clearForTest() {
        _events.value = emptyList()
    }
}
