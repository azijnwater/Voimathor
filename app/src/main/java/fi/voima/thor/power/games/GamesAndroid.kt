package fi.voima.thor.power.games

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import android.view.inputmethod.InputMethodManager
import fi.voima.thor.core.Thor
import fi.voima.thor.core.TopScreen

class UsageStatsEvents(context: Context) : UsageEventSource {
    private val app = context.applicationContext
    private val usage = app.getSystemService(UsageStatsManager::class.java)

    override fun resumed(fromMs: Long, toMs: Long): List<Resumed>? {
        if (!usageAccess(app)) return null
        val events = runCatching { usage.queryEvents(fromMs, toMs) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<Resumed>()
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) out += Resumed(e.packageName, e.className, e.timeStamp)
        }
        return out
    }

    companion object {
        fun usageAccess(context: Context): Boolean {
            val ops = context.getSystemService(AppOpsManager::class.java)
            return ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) ==
                AppOpsManager.MODE_ALLOWED
        }
    }
}

class AndroidAppFacts(context: Context) : AppFacts {
    private val app = context.applicationContext
    private val pm = app.packageManager

    override val self: String = app.packageName

    override fun homes(): Set<String> = resolve(Intent.CATEGORY_HOME).map { it.activityInfo.packageName }.toSet()

    override fun isGame(pkg: String): Boolean = runCatching {
        pm.getApplicationInfo(pkg, 0).category == ApplicationInfo.CATEGORY_GAME
    }.getOrDefault(false)

    override fun inputMethods(): Set<String> =
        app.getSystemService(InputMethodManager::class.java)?.inputMethodList?.map { it.packageName }?.toSet().orEmpty()

    override fun hasLauncherEntry(pkg: String): Boolean =
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg), 0).isNotEmpty()

    override fun secondaryHomeClasses(): Set<String> = resolve(Intent.CATEGORY_SECONDARY_HOME).map { it.activityInfo.name }.toSet()

    /** The app's label, or the package when it has none. */
    fun label(pkg: String): String = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

    private fun resolve(category: String) = pm.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(category),
        PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()),
    )
}

/** `cmd activity stack list` through [shell] (a root shell that replies with the first line), parsed by [TopScreen]. */
class ShellTopScreen(private val shell: (String) -> Result<String?>) : TopScreenReader {
    override fun top(): Result<String?> = shell(COMMAND).mapCatching { out ->
        TopScreen.topAppOnDisplay(checkNotNull(out) { "no stack listing" }.split('|'), Thor.TOP_DISPLAY, emptySet())
    }

    companion object {
        const val COMMAND = "cmd activity stack list | tr '\\n' '|'"
    }
}
