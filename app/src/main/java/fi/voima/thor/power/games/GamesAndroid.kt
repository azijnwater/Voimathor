package fi.voima.thor.power.games

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import android.os.SystemClock
import android.view.inputmethod.InputMethodManager
import fi.voima.thor.core.Thor
import fi.voima.thor.core.TopScreen

class UsageStatsEvents(context: Context) : UsageEventSource {
    private val app = context.applicationContext
    private val usage = app.getSystemService(UsageStatsManager::class.java)
    private val reusableEvent = UsageEvents.Event()
    private var accessOkUntilMs = 0L

    override fun resumed(fromMs: Long, toMs: Long): List<Resumed>? {
        val now = SystemClock.elapsedRealtime()
        if (now >= accessOkUntilMs) {
            if (!usageAccess(app)) return null
            accessOkUntilMs = now + ACCESS_CACHE_MS
        }
        val events = runCatching { usage.queryEvents(fromMs, toMs) }.getOrNull() ?: return emptyList()
        var out: MutableList<Resumed>? = null
        val e = reusableEvent
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                (out ?: ArrayList<Resumed>(4).also { out = it }).add(Resumed(e.packageName, e.className, e.timeStamp))
            }
        }
        return out ?: emptyList()
    }

    companion object {
        private const val ACCESS_CACHE_MS = 5_000L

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
    private var cachedHomes: Set<String>? = null
    private var cachedHomesAt = 0L
    private var cachedSecondary: Set<String>? = null
    private var cachedSecondaryAt = 0L
    private var cachedImes: Set<String>? = null
    private var cachedImesAt = 0L
    private val isGameCache = HashMap<String, Boolean>()
    private val launcherCache = HashMap<String, Boolean>()
    private val labelCache = HashMap<String, String>()
    private var pkgCacheAt = 0L

    override val self: String = app.packageName

    private fun checkPkgCacheExpiry() {
        val now = SystemClock.elapsedRealtime()
        if (now - pkgCacheAt >= PKG_CACHE_TTL_MS) {
            isGameCache.clear()
            launcherCache.clear()
            labelCache.clear()
            pkgCacheAt = now
        }
    }

    @Synchronized override fun homes(): Set<String> {
        val now = SystemClock.elapsedRealtime()
        cachedHomes?.let { if (now - cachedHomesAt < CACHE_TTL_MS) return it }
        return resolve(Intent.CATEGORY_HOME).map { it.activityInfo.packageName }.toSet().also {
            cachedHomes = it
            cachedHomesAt = now
        }
    }

    @Suppress("DEPRECATION")
    @Synchronized override fun isGame(pkg: String): Boolean {
        checkPkgCacheExpiry()
        return isGameCache.getOrPut(pkg) {
            runCatching {
                val info = pm.getApplicationInfo(pkg, 0)
                info.category == ApplicationInfo.CATEGORY_GAME ||
                    (info.flags and ApplicationInfo.FLAG_IS_GAME) != 0
            }.getOrDefault(false)
        }
    }

    @Synchronized override fun inputMethods(): Set<String> {
        val now = SystemClock.elapsedRealtime()
        cachedImes?.let { if (now - cachedImesAt < CACHE_TTL_MS) return it }
        return app.getSystemService(InputMethodManager::class.java)?.inputMethodList?.map { it.packageName }?.toSet().orEmpty().also {
            cachedImes = it
            cachedImesAt = now
        }
    }

    @Synchronized override fun hasLauncherEntry(pkg: String): Boolean {
        checkPkgCacheExpiry()
        return launcherCache.getOrPut(pkg) {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg), 0).isNotEmpty()
        }
    }

    @Synchronized override fun secondaryHomeClasses(): Set<String> {
        val now = SystemClock.elapsedRealtime()
        cachedSecondary?.let { if (now - cachedSecondaryAt < CACHE_TTL_MS) return it }
        return resolve(Intent.CATEGORY_SECONDARY_HOME).map { it.activityInfo.name }.toSet().also {
            cachedSecondary = it
            cachedSecondaryAt = now
        }
    }

    /** The app's label, or the package when it has none. */
    @Synchronized fun label(pkg: String): String {
        checkPkgCacheExpiry()
        return labelCache.getOrPut(pkg) {
            runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
        }
    }

    private fun resolve(category: String) = pm.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(category),
        PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()),
    )

    private companion object {
        const val CACHE_TTL_MS = 60_000L
        const val PKG_CACHE_TTL_MS = 300_000L
    }
}

/**
 * `cmd activity stack list` through [shell] (a root shell that replies with the first line), parsed by [TopScreen]. What is on one of the
 * [external] displays comes first, unless it is [neutral], such as a launcher's own second screen. A mirrored screen has no apps of its own.
 */
class ShellTopScreen(
    private val shell: (String) -> Result<String?>,
    private val external: () -> List<Int> = { emptyList() },
    private val neutral: (String) -> Boolean = { false },
) : TopScreenReader {
    override fun top(): Result<TopApp?> = shell(COMMAND).mapCatching { out ->
        val lines = checkNotNull(out) { "no stack listing" }.split('|')
        fun on(display: Int) = TopScreen.topAppOnDisplay(lines, display, emptySet())?.let { TopApp(it, display) }
        external().firstNotNullOfOrNull { d -> on(d)?.takeUnless { neutral(it.pkg) } } ?: on(Thor.TOP_DISPLAY)
    }

    companion object {
        const val COMMAND = "cmd activity stack list | tr '\\n' '|'"
    }
}
