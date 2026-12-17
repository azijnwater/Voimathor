package fi.voima.thor.core

/** The app and device lines at the top of a section's copied diagnostics (power, lights). */
data class About(val appVersion: String, val android: String, val model: String, val soc: String)

/** [detail] is what lies behind [text] (asked and read-back values), for diagnostics only. */
data class Problem(val at: Long, val text: String, val detail: String? = null)

/** The last [limit] problems, in memory only. */
class ProblemLog(private val limit: Int = LIMIT) {
    private val items = ArrayDeque<Problem>()

    @Synchronized fun add(p: Problem) {
        items.addLast(p)
        while (items.size > limit) items.removeFirst()
    }

    @Synchronized fun all(): List<Problem> = items.toList()

    companion object {
        const val LIMIT = 20
    }
}
