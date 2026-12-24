package fi.voima.thor.core

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import fi.voima.thor.core.root.RootClient

/** What is open on the Thor's screens, read through root. */
object TopScreen {
    /**
     * The package of the app open on [display], or null when only the launcher, the system UI or Voimathor shows.
     * A failure when root does not answer.
     */
    fun app(context: Context, display: Int = Thor.TOP_DISPLAY): Result<String?> {
        val listing = RootClient.shared.run("cmd activity stack list | tr '\\n' '|'")
            ?: return Result.failure(IllegalStateException("root is not answering"))
        return Result.success(topAppOnDisplay(listing.split('|'), display, ignored(context)))
    }

    /** The same for the screen used last: a touch or an app that opens moves Android's focus there, and buttons go where it is. */
    fun activeApp(context: Context): Result<String?> {
        val out = RootClient.shared.run("dumpsys input | grep FocusedDisplayId | tr '\\n' '|'; cmd activity stack list | tr '\\n' '|'")
            ?: return Result.failure(IllegalStateException("root is not answering"))
        val lines = out.split('|')
        return Result.success(topAppOnDisplay(lines, focusedDisplay(lines), ignored(context)))
    }

    internal fun focusedDisplay(lines: List<String>): Int =
        lines.firstNotNullOfOrNull { FOCUSED_DISPLAY.find(it)?.groupValues?.get(1)?.toIntOrNull() } ?: Thor.TOP_DISPLAY

    private fun ignored(context: Context): Set<String> {
        val homes = context.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            PackageManager.MATCH_ALL,
            // Android's Settings has a stand-in launcher for while the Thor starts, below every real one.
        ).filter { it.priority >= 0 }.map { it.activityInfo.packageName }
        return homes.toSet() + setOf(context.packageName, "com.android.systemui", "android")
    }

    private val FOCUSED_DISPLAY = Regex("""FocusedDisplayId: (\d+)""")
    private val DISPLAY_ID = Regex("""displayId=(\d+)""")
    private val TOP_ACTIVITY = Regex("""topActivity=ComponentInfo\{([^/}]+)/""")

    /**
     * The package of the topmost visible task on [displayId] in `cmd activity stack list` output (root tasks in
     * z-order, each `RootTask ... displayId=N` followed by its `taskId=...: ... visible=true topActivity=ComponentInfo{pkg/cls}`
     * lines), skipping [excluded] packages and windows floating over the app (picture-in-picture). Null when none.
     */
    internal fun topAppOnDisplay(lines: List<String>, displayId: Int, excluded: Set<String>): String? {
        var display = -1
        for (raw in lines) {
            val line = raw.trim()
            if (line.startsWith("RootTask")) {
                display = DISPLAY_ID.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: -1
                continue
            }
            if (line.startsWith("configuration=")) {
                if ("mWindowingMode=pinned" in line) display = -1
                continue
            }
            if (display != displayId || !line.startsWith("taskId=") || "visible=true" !in line) continue
            val pkg = TOP_ACTIVITY.find(line)?.groupValues?.get(1) ?: continue
            if (pkg !in excluded) return pkg
        }
        return null
    }
}
