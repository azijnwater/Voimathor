package fi.voima.thor.power.games

/** An `ACTIVITY_RESUMED` usage event. */
data class Resumed(val pkg: String, val cls: String?, val atMs: Long)

/** Usage events of a time range; null without usage access. */
fun interface UsageEventSource {
    fun resumed(fromMs: Long, toMs: Long): List<Resumed>?
}

/** The package of the topmost visible task on the top screen (display 0), nothing excluded. A failure when unknown. */
fun interface TopScreenReader {
    fun top(): Result<String?>
}

/** What game detection needs to know about installed apps. */
interface AppFacts {
    val self: String
    fun homes(): Set<String>
    fun isGame(pkg: String): Boolean
    fun inputMethods(): Set<String>
    fun hasLauncherEntry(pkg: String): Boolean

    /** Activity class names resolved for `CATEGORY_SECONDARY_HOME`. */
    fun secondaryHomeClasses(): Set<String>
}

/** Launchers and system screens that never count as a game. */
object Neutral {
    val SYSTEM = setOf(
        "android",
        "com.android.systemui",
        "com.android.intentresolver",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
    )

    fun isNeutral(pkg: String, facts: AppFacts): Boolean = when {
        pkg == facts.self || pkg in SYSTEM -> true
        pkg.startsWith("com.android.settings") || pkg.endsWith(".settings") -> true
        pkg in facts.homes() -> !facts.isGame(pkg)
        pkg in facts.inputMethods() -> true
        else -> !facts.hasLauncherEntry(pkg)
    }

    fun isSecondaryHome(cls: String?, secondaryHomes: Set<String>): Boolean =
        cls != null && (cls in secondaryHomes || "SecondaryHome" in cls)
}

/**
 * Which game is in front on the top screen. [tick] once a second while the screen is on; [screenOff] when
 * it goes off. Not thread-safe: use it from the power loop.
 */
class ForegroundDetector(
    private val events: UsageEventSource,
    private val top: TopScreenReader,
    private val facts: AppFacts,
    private val now: () -> Long,
) {
    var game: String? = null
        private set

    private var candidate: String? = null
    private var neutralSince: Long? = null
    private var readTop = true
    private var lastQueryAt: Long? = null

    /** Returns the game in front after this tick. */
    fun tick(): String? {
        val t = now()
        val prev = lastQueryAt
        val from = if (prev == null || t < prev || t - prev >= WINDOW_MS) {
            t - WINDOW_MS
        } else {
            maxOf(t - WINDOW_MS, prev - OVERLAP_MS)
        }
        val list = events.resumed(from, t)
        if (list == null) {
            forget()
            return null
        }
        lastQueryAt = t
        val newest = if (list.isEmpty()) {
            null
        } else {
            val secondary = facts.secondaryHomeClasses()
            list.filterNot { Neutral.isSecondaryHome(it.cls, secondary) }.maxByOrNull { it.atMs }
        }
        if (newest != null && newest.pkg != candidate) {
            candidate = newest.pkg
            readTop = false
            val onTop = top.top()
            if (onTop.isFailure || onTop.getOrNull() == newest.pkg) place(newest.pkg, newest.atMs)
        } else if (newest == null && readTop) {
            readTop = false
            top.top().getOrNull()?.let {
                candidate = it
                place(it, t)
            }
        }
        neutralSince?.let {
            if (t - it >= GRACE_MS) {
                game = null
                neutralSince = null
            }
        }
        return game
    }

    /** The screen went off: the game ends, and the next tick reads the top screen again. */
    fun screenOff() = forget()

    private fun forget() {
        game = null
        candidate = null
        neutralSince = null
        readTop = true
        lastQueryAt = null
    }

    private fun place(pkg: String, t: Long) {
        if (Neutral.isNeutral(pkg, facts)) {
            if (game != null && neutralSince == null) neutralSince = t
        } else {
            game = pkg
            neutralSince = null
        }
    }

    companion object {
        const val WINDOW_MS = 10_000L
        const val OVERLAP_MS = 500L
        const val GRACE_MS = 3_000L
    }
}
