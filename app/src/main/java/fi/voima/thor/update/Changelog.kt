package fi.voima.thor.update

import android.content.Context
import fi.voima.thor.BuildConfig
import org.json.JSONArray

internal enum class ChangeKind(val label: String) {
    NEW("New"), SETTINGS("Settings"), CHANGES("Changes"), FIXES("Fixes"),
}

internal data class Change(val kind: ChangeKind, val text: String, val open: String? = null)
internal data class BuildNotes(val version: Version?, val nightly: Boolean, val entries: List<Change>) {
    val code = version?.let { it.major * 1_000_000 + it.minor * 1_000 + it.patch }
    val title = when {
        version == null -> "Unreleased"
        nightly -> "Nightly $version"
        else -> "Voimathor $version"
    }
}

internal object Changelog {
    const val LAST_SEEN = "lastSeenVersion"
    // Releases through nightly 1.0.2 did not record the last version opened.
    private const val LAST_UNTRACKED = 1_000_002

    fun read(context: Context): List<BuildNotes> {
        val builds = JSONArray(context.assets.open("changelog.json").bufferedReader().use { it.readText() })
        return List(builds.length()) { index ->
            val build = builds.getJSONObject(index)
            val name = build.getString("version")
            val version = if (name == "unreleased") null else requireNotNull(Version.parse(name))
            val items = buildList {
                for (kind in ChangeKind.entries) {
                    val entries = build.optJSONArray(kind.label) ?: continue
                    for (i in 0 until entries.length()) {
                        val item = entries.getJSONObject(i)
                        add(Change(kind, item.getString("text"), item.optString("open").ifBlank { null }))
                    }
                }
            }
            BuildNotes(version, build.optBoolean("nightly"), items)
        }.sortedByDescending { it.code ?: Int.MAX_VALUE }
    }

    /** Called only when the main activity opens, including the first launch into setup. */
    fun recordOpen(context: Context, alreadySetUp: Boolean, current: Int = BuildConfig.VERSION_CODE): Int? {
        val prefs = context.getSharedPreferences("voima_changelog", Context.MODE_PRIVATE)
        val seen = prefs.getInt(LAST_SEEN, 0)
        if (seen >= current) return null
        prefs.edit().putInt(LAST_SEEN, current).apply()
        if (seen > 0) return seen
        if (!alreadySetUp || current <= LAST_UNTRACKED) return null
        val install = context.packageManager.getPackageInfo(context.packageName, 0)
        return LAST_UNTRACKED.takeIf { install.lastUpdateTime > install.firstInstallTime }
    }

    fun highlights(builds: List<BuildNotes>, previous: Int, current: Int): List<Change> =
        builds.filter { it.code != null && it.code > previous && it.code <= current }
            .flatMap { it.entries }
            .filter { it.kind == ChangeKind.NEW || it.kind == ChangeKind.SETTINGS }
            .distinctBy { it.text }
}
