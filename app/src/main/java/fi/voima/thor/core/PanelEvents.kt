package fi.voima.thor.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** One thing that happened on the panel, the screens or power, for the bug report's "Recent events". */
data class PanelEvent(val atMs: Long, val kind: String, val detail: String)

/**
 * The last [limit] events, oldest first, in memory only. With `merge = true` an event replaces the newest one when that
 * one has the same [PanelEvent.kind], was also recorded with `merge = true`, and is under [MERGE_MS] old: a held volume
 * key or a drag outside the panel stays one event with its final value.
 */
class EventRing(
    private val limit: Int = LIMIT,
    private val now: () -> Long = System::currentTimeMillis,
) {
    internal var dynamicLimit: (() -> Int)? = null
    private val items = ArrayDeque<PanelEvent>(limit)
    private var newestMerges = false

    @Synchronized fun record(kind: String, detail: String, merge: Boolean = false) {
        val at = now()
        val cap = dynamicLimit?.invoke()?.coerceAtLeast(limit) ?: limit
        val newest = items.lastOrNull()
        if (merge && newestMerges && newest != null && newest.kind == kind && at - newest.atMs < MERGE_MS) {
            items.removeLast()
        } else {
            while (items.size >= cap) items.removeFirst()
        }
        items.addLast(PanelEvent(at, kind, detail))
        newestMerges = merge
    }

    /** One event per slider gesture: a drag's steps are temporary; its end, a tap and a D-pad step are not. */
    fun slider(kind: String, percent: Int, temporary: Boolean) {
        if (!temporary) record(kind, "$percent % from the panel")
    }

    @Synchronized fun all(): List<PanelEvent> = items.toList()

    companion object {
        const val LIMIT = 60
        const val MERGE_MS = 1_500L
    }
}

/** The process's [EventRing]. Nothing is written to disk; a restart starts it empty. */
object PanelEvents {
    private val ring = EventRing().apply {
        dynamicLimit = { if (DuoDiagnostics.isRecording) 400 else EventRing.LIMIT }
    }

    fun record(kind: String, detail: String, merge: Boolean = false) = ring.record(kind, detail, merge)

    fun slider(kind: String, percent: Int, temporary: Boolean) = ring.slider(kind, percent, temporary)

    fun all(): List<PanelEvent> = ring.all()

    /** One line per event, oldest first: `HH:mm:ss.SSS  Kind: detail`. */
    fun text(events: List<PanelEvent>, zone: TimeZone = TimeZone.getDefault()): String {
        if (events.isEmpty()) return "None since Voimathor started\n"
        val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).apply { timeZone = zone }
        return events.joinToString("") { "${clock.format(Date(it.atMs))}  ${it.kind}: ${it.detail}\n" }
    }
}
