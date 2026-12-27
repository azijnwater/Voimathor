package fi.voima.thor.update

import fi.voima.thor.core.str
import androidx.annotation.StringRes
import fi.voima.thor.R
import org.json.JSONArray
import org.json.JSONObject

/** A release version, `major.minor.patch`. Tags are `v1.2.3`; anything else is not a release the updater uses. */
data class Version(val major: Int, val minor: Int, val patch: Int) : Comparable<Version> {
    override fun compareTo(other: Version): Int = compareValuesBy(this, other, Version::major, Version::minor, Version::patch)

    /** Nightlies have an odd minor part, full releases an even one. */
    val isNightly: Boolean get() = minor % 2 == 1

    override fun toString() = "$major.$minor.$patch"

    companion object {
        private val FORMAT = Regex("""v?(\d{1,3})\.(\d{1,3})\.(\d{1,3})""")

        fun parse(text: String): Version? = FORMAT.matchEntire(text.trim())?.destructured?.let { (a, b, c) ->
            Version(a.toInt(), b.toInt(), c.toInt())
        }
    }
}

/** The APK attached to a release. [apiUrl] downloads it; [sha256] is GitHub's digest, when given. */
data class ReleaseApk(val name: String, val size: Long, val sha256: String?, val apiUrl: String)

/**
 * A published release. [prerelease] marks a nightly (GitHub pre-release); full releases are normal releases. [notes]
 * is the release's text. A nightly may carry [stableRebuild]. [toStable] marks a release whose [apk] is that rebuild:
 * installing it goes back from a nightly to this full release.
 */
data class Release(
    val version: Version,
    val apk: ReleaseApk,
    val prerelease: Boolean = false,
    val notes: String = "",
    val stableRebuild: StableRebuild? = null,
    val toStable: Boolean = false,
) {
    /** The download's file name, without `.apk`. */
    val key: String get() = if (toStable) "$version$STABLE_SUFFIX" else "$version"
}

/** The newest full release at [version], rebuilt with its nightly's version code, so the nightly can update to it. */
data class StableRebuild(val version: Version, val apk: ReleaseApk)

/** `Voimathor-1.0.1-stable.apk`: a nightly's [StableRebuild]. */
const val STABLE_SUFFIX = "-stable"
private val REBUILD_NAME = Regex("""Voimathor-(\d{1,3}\.\d{1,3}\.\d{1,3})$STABLE_SUFFIX\.apk""", RegexOption.IGNORE_CASE)

/** Release notes are shown in a dialog; longer ones are cut. */
private const val MAX_NOTES = 4000

/** Which releases the updater follows. Stable: full releases only. Nightly: every release, nightlies included. */
enum class UpdateChannel(val key: String, @StringRes private val labelRes: Int, @StringRes private val detailRes: Int) {
    STABLE("stable", R.string.stable, R.string.full_releases_only),
    NIGHTLY("nightly", R.string.nightly, R.string.nightly_builds_and_full_releases);

    val label: String get() = str(labelRes)
    val detail: String get() = str(detailRes)


    /** Whether this channel installs [release]. */
    fun takes(release: Release): Boolean = this == NIGHTLY || !release.prerelease

    companion object {
        /** The channel saved as [key], or null when the player never picked one. */
        fun of(key: String?): UpdateChannel? = entries.firstOrNull { it.key == key }

        /** The channel a copy at [installed] follows until the player picks one: its own kind. */
        fun default(installed: Version): UpdateChannel = if (installed.isNightly) NIGHTLY else STABLE
    }
}

/** Why an update could not go ahead, with what fixes it. */
enum class UpdateProblem(@StringRes private val titleRes: Int, @StringRes private val fixRes: Int) {
    OFFLINE(R.string.cant_reach_github, R.string.check_wi_fi_then_check_now),
    RATE_LIMITED(R.string.github_is_limiting_requests, R.string.try_again_in_an_hour),
    NO_RELEASE(R.string.no_release_published_yet, R.string.check_again_later),
    BAD_RELEASE(R.string.the_latest_release_cant_be_installed, R.string.a_newer_release_replaces_it_check_again),
    BAD_DOWNLOAD(R.string.the_download_didnt_match_the_release, R.string.check_now_to_download_it_again),
    NO_SPACE(R.string.not_enough_space, R.string.free_up_space_then_check_now),
    WRONG_KEY(R.string.the_release_is_signed_with_a_different_key, R.string.android_only_installs_updates_signed_with),
    INSTALL_FAILED(R.string.install_failed, R.string.check_now_to_try_again);

    val title: String get() = str(titleRes)
    val fix: String get() = str(fixRes)
}

class UpdateFailure(val problem: UpdateProblem, val detail: String? = null) : Exception(detail ?: problem.title)

/**
 * Reads GitHub's release list (`/releases`, newest first) and returns the highest-versioned release, nightlies included,
 * or null when there is none. Drafts and tags that are not vX.Y.Z are skipped. The chosen release must carry an APK;
 * otherwise [UpdateProblem.BAD_RELEASE].
 */
fun newestRelease(json: String): Release? {
    val list = JSONArray(json)
    return (0 until list.length()).map { list.getJSONObject(it) }
        .filter { !it.optBoolean("draft") }
        .mapNotNull { o -> Version.parse(o.optString("tag_name"))?.let { it to o } }
        .maxByOrNull { it.first }
        ?.let { parseRelease(it.second) }
}

/**
 * What a check offers: a release above the installed version, never a lower one (Android can't downgrade without an
 * uninstall, which loses the settings). On Stable with a nightly above the newest full release installed, [own] (the
 * installed nightly's release) may carry that full release rebuilt with the nightly's version code: that is offered,
 * unless [switchLater] (its settings format differs). Without a rebuild it stays put until a full release passes it.
 */
fun offer(installed: Version, channel: UpdateChannel, newest: Release?, own: Release? = null, switchLater: Boolean = false): UpdateState = when {
    newest == null -> UpdateState.Failed(UpdateProblem.NO_RELEASE)
    newest.version > installed -> UpdateState.Available(newest)
    newest.version < installed && channel == UpdateChannel.STABLE -> {
        val rebuild = own?.stableRebuild?.takeIf { it.version == newest.version }
        when {
            rebuild == null -> UpdateState.AheadOfStable(installed)
            switchLater -> UpdateState.SwitchLater(installed, newest.version)
            else -> UpdateState.Available(newest.copy(apk = rebuild.apk, toStable = true))
        }
    }
    else -> UpdateState.UpToDate
}

/**
 * Reads one release's JSON, as `/releases/latest` returns it or as an entry of `/releases`. The tag must be a
 * [Version] and the release must carry an uploaded `.apk` asset; otherwise [UpdateProblem.BAD_RELEASE].
 */
fun parseRelease(json: String): Release = parseRelease(JSONObject(json))

private fun parseRelease(o: JSONObject): Release {
    val tag = o.optString("tag_name")
    val version = Version.parse(tag) ?: throw UpdateFailure(UpdateProblem.BAD_RELEASE, "Tag \"$tag\" is not vX.Y.Z.")
    val assets = o.optJSONArray("assets")
    val apks = (0 until (assets?.length() ?: 0)).map { assets!!.getJSONObject(it) }.filter {
        it.optString("name").endsWith(".apk", ignoreCase = true) && it.optString("state", "uploaded") == "uploaded"
    }
    val (rebuilds, own) = apks.partition { REBUILD_NAME.matches(it.optString("name")) }
    val apk = own.firstOrNull() ?: throw UpdateFailure(UpdateProblem.BAD_RELEASE, "Release $tag has no APK.")
    val rebuild = rebuilds.firstOrNull()?.let { a ->
        StableRebuild(Version.parse(REBUILD_NAME.matchEntire(a.getString("name"))!!.groupValues[1])!!, releaseApk(a))
    }
    return Release(
        version,
        releaseApk(apk),
        prerelease = o.optBoolean("prerelease"),
        notes = releaseNotes(if (o.isNull("body")) "" else o.optString("body")),
        stableRebuild = rebuild,
    )
}

private fun releaseApk(a: JSONObject): ReleaseApk {
    val digest = if (a.isNull("digest")) null else a.optString("digest")
    return ReleaseApk(
        name = a.getString("name"),
        size = a.getLong("size"),
        sha256 = digest?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase(),
        apiUrl = a.getString("url"),
    )
}

private val HEADING = Regex("^#{1,6} +", RegexOption.MULTILINE)
/** GitHub's box around a quote, and the marks of the quote itself. */
private val ALERT = Regex("^> ?\\[!\\w+] *\n", RegexOption.MULTILINE)
private val QUOTE = Regex("^> ?", RegexOption.MULTILINE)
private val LINK = Regex("""\[([^\]\n]+)]\([^)\n]+\)""")

/** A release's text as the dialog shows it: without Markdown's marks, plain line ends, no blank runs, cut when very long. */
internal fun releaseNotes(body: String): String {
    val text = body.replace("\r\n", "\n").replace('\r', '\n')
        .replace(ALERT, "").replace(QUOTE, "").replace(HEADING, "").replace(LINK, "$1").replace("**", "").replace("`", "").trim().replace(Regex("\n{3,}"), "\n\n")
    return if (text.length <= MAX_NOTES) text else text.take(MAX_NOTES).substringBeforeLast('\n').trimEnd() + "\n…"
}
