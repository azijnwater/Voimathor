package fi.voima.thor.power.games

import fi.voima.thor.core.Thor

/** An `ACTIVITY_RESUMED` usage event. */
data class Resumed(val pkg: String, val cls: String?, val atMs: Long)

/** Usage events of a time range; null without usage access. */
fun interface UsageEventSource {
    fun resumed(fromMs: Long, toMs: Long): List<Resumed>?
}

/** The app in front, and the display it is on. */
data class TopApp(val pkg: String, val display: Int = Thor.TOP_DISPLAY)

/**
 * The topmost visible task on the top screen, nothing excluded. An app a player moved to a monitor or TV comes before it. A
 * failure when unknown.
 */
fun interface TopScreenReader {
    fun top(): Result<TopApp?>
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
 * Which game is in front on the top screen, or on a monitor or TV. [tick] once a second while the screen is on; [screenOff] when
 * it goes off. Not thread-safe, apart from [screensSwapped]: use it from the power loop.
 */
class ForegroundDetector(
    private val events: UsageEventSource,
    private val top: TopScreenReader,
    private val facts: AppFacts,
    /** A monitor or TV shows something of its own, or could. */
    private val docked: () -> Boolean = { false },
    private val now: () -> Long,
) {
    var game: String? = null
        private set

    /** Where the app in front was at the last look. */
    var display = Thor.TOP_DISPLAY
        private set

    /** False once Home or Voimathor itself took the place of [game], which stays for [GRACE_MS] more. */
    var shown = false
        private set

    /** Whether the last look at the top screen said what is there. Without it, no [game] doesn't mean that none is open. */
    var topKnown = false
        private set

    private var candidate: String? = null
    private var neutralSince: Long? = null
    private var readTop = true
    private var lastQueryAt: Long? = null

    @Volatile private var swapped = false
    private var wasDocked = false
    private var newestAt = 0L
    private var lookedAt = 0L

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
        val dock = docked()
        // An emulator can have its menu on the Thor and its game on the monitor.
        if (dock != wasDocked || dock && newest != null && newest.atMs > newestAt) swapped = true
        wasDocked = dock
        newestAt = newest?.atMs ?: newestAt
        if (newest != null && newest.pkg != candidate) {
            candidate = newest.pkg
            readTop = false
            swapped = false
            val read = look()
            val onTop = read.getOrNull()
            topKnown = onTop != null
            if (read.isFailure || onTop == newest.pkg) {
                place(newest.pkg, newest.atMs)
            } else if (onTop != null) {
                // The newest app is on the bottom screen. One that opened on the top screen just before it counts too.
                val opened = list.filter { it.pkg == onTop }.maxOfOrNull { it.atMs }
                if (opened != null || game == null) place(onTop, opened ?: t) else placeApp(onTop, t)
            }
        } else if (newest == null && readTop) {
            readTop = false
            look().getOrNull().also { topKnown = it != null }?.let {
                candidate = it
                place(it, t)
            }
        }
        // A game that closes on the monitor gives no event when the launcher was on the Thor all along.
        if (swapped || display != Thor.TOP_DISPLAY && t - lookedAt >= RECHECK_MS) {
            swapped = false
            val was = display
            look().getOrNull().also { topKnown = it != null }?.let {
                if (was != Thor.TOP_DISPLAY && display == Thor.TOP_DISPLAY) place(it, t) else placeApp(it, t)
            }
        }
        neutralSince?.let {
            if (t - it >= GRACE_MS) {
                game = null
                shown = false
                neutralSince = null
            }
        }
        return game
    }

    private fun look(): Result<String?> {
        lookedAt = now()
        return top.top().map { app ->
            display = app?.display ?: Thor.TOP_DISPLAY
            app?.pkg
        }
    }

    /** Swap Screens moved the apps, which gives no usage event: the next tick looks at the top screen. From any thread. */
    fun screensSwapped() {
        swapped = true
    }

    /** The screen went off: the game ends, and the next tick reads the top screen again. */
    fun screenOff() = forget()

    private fun forget() {
        game = null
        shown = false
        topKnown = false
        candidate = null
        neutralSince = null
        readTop = true
        lastQueryAt = null
        newestAt = 0L
        display = Thor.TOP_DISPLAY
    }

    /** For an app that came to the top screen without opening. A launcher doesn't end a game that moved down. */
    private fun placeApp(pkg: String, t: Long) {
        if (!Neutral.isNeutral(pkg, facts)) place(pkg, t)
    }

    private fun place(pkg: String, t: Long) {
        if (Neutral.isNeutral(pkg, facts)) {
            if (game != null && neutralSince == null) neutralSince = t
            // A keyboard or a question from Android shows over the game, and is gone again in a moment.
            if (pkg == facts.self || pkg in facts.homes()) shown = false
        } else {
            game = pkg
            shown = true
            neutralSince = null
        }
    }

    companion object {
        const val WINDOW_MS = 10_000L
        const val OVERLAP_MS = 500L
        const val GRACE_MS = 3_000L
        const val RECHECK_MS = 10_000L
    }
}
