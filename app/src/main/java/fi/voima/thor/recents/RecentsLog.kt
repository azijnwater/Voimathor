package fi.voima.thor.recents

import android.util.Log
import fi.voima.thor.core.EventRing
import fi.voima.thor.core.PanelEvents
import fi.voima.thor.panel.root.RecentTasks

/** What the recent apps screen did last, for the log and the bug report. In memory only, and it names no app. */
internal object RecentsLog {
    private const val TAG = "VoimaRecents"
    private val ring = EventRing(limit = 160)

    fun add(what: String) {
        ring.record("Recent apps", what)
        Log.i(TAG, what)
    }

    fun text(): String = PanelEvents.text(ring.all())

    fun name(op: Int) = when (op) {
        RecentTasks.OPEN -> "open"
        RecentTasks.MOVE -> "move"
        RecentTasks.CLOSE -> "close"
        RecentTasks.FOCUS_TOP -> "ask for the buttons"
        else -> "request $op"
    }

    fun result(result: Int) = when (result) {
        RecentTasks.DONE -> "done"
        RecentTasks.NEEDS_HOME -> "done, home takes the buttons"
        else -> "refused"
    }
}
