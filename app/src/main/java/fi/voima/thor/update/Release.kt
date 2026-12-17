package fi.voima.thor.update

import org.json.JSONObject

/** A release version, `major.minor.patch`. Tags are `v1.2.3`; anything else is not a release the updater uses. */
data class Version(val major: Int, val minor: Int, val patch: Int) : Comparable<Version> {
    override fun compareTo(other: Version): Int = compareValuesBy(this, other, Version::major, Version::minor, Version::patch)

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

data class Release(val version: Version, val apk: ReleaseApk)

/** Why an update could not go ahead, with what fixes it. */
enum class UpdateProblem(val title: String, val fix: String) {
    OFFLINE("Can't reach GitHub", "Check Wi-Fi, then Check now."),
    RATE_LIMITED("GitHub is limiting requests", "Try again in an hour."),
    NO_RELEASE("No release published yet", "Check again later."),
    BAD_RELEASE("The latest release can't be installed", "The next nightly replaces it. Check again later."),
    BAD_DOWNLOAD("The download didn't match the release", "Check now to download it again."),
    WRONG_KEY("The release is signed with a different key", "Android only installs updates signed with the key of the installed app. Back up your settings in System > Backup & reset, uninstall this copy, then install the release."),
    INSTALL_FAILED("Install failed", "Check now to try again."),
}

class UpdateFailure(val problem: UpdateProblem, val detail: String? = null) : Exception(detail ?: problem.title)

/**
 * Reads GitHub's "latest release" JSON. The release's tag must be a [Version] and it must carry an uploaded `.apk`
 * asset; otherwise [UpdateProblem.BAD_RELEASE].
 */
fun parseRelease(json: String): Release {
    val o = JSONObject(json)
    val tag = o.optString("tag_name")
    val version = Version.parse(tag) ?: throw UpdateFailure(UpdateProblem.BAD_RELEASE, "Tag \"$tag\" is not vX.Y.Z.")
    val assets = o.optJSONArray("assets")
    val apk = (0 until (assets?.length() ?: 0)).map { assets!!.getJSONObject(it) }.firstOrNull {
        it.optString("name").endsWith(".apk", ignoreCase = true) && it.optString("state", "uploaded") == "uploaded"
    } ?: throw UpdateFailure(UpdateProblem.BAD_RELEASE, "Release $tag has no APK.")
    val digest = if (apk.isNull("digest")) null else apk.optString("digest")
    return Release(
        version,
        ReleaseApk(
            name = apk.getString("name"),
            size = apk.getLong("size"),
            sha256 = digest?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase(),
            apiUrl = apk.getString("url"),
        ),
    )
}
