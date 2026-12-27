package fi.voima.thor.update

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Where the updater finds and downloads releases. */
interface ReleaseSource {
    fun newest(channel: UpdateChannel): Release?
    /** The release tagged [version], or null when there is none. */
    fun release(version: Version): Release?
    fun download(apk: ReleaseApk, to: File, onProgress: (Long) -> Unit)
}

/** The app's own public GitHub repository [repo] ("owner/name"), through the GitHub API at [api]. */
class GitHubReleases(private val api: String, private val repo: String, private val userAgent: String) : ReleaseSource {

    /**
     * The newest release [channel] takes, or null when there is none. Stable asks for GitHub's latest release, which
     * skips drafts and pre-releases. Nightly reads the newest page of the list: a full release newer than the last
     * nightly was published after it, so it is on that page too.
     */
    override fun newest(channel: UpdateChannel): Release? = when (channel) {
        UpdateChannel.STABLE -> get("releases/latest")?.let(::parseRelease)
        UpdateChannel.NIGHTLY -> get("releases?per_page=30")?.let(::newestRelease)
    }

    override fun release(version: Version): Release? = get("releases/tags/v$version")?.let(::parseRelease)

    /** The JSON at [path] under the repository, or null when GitHub answers 404. */
    private fun get(path: String): String? {
        val conn = open("$api/repos/$repo/$path", "application/vnd.github+json")
        return conn.use {
            when (val code = it.code()) {
                200 -> it.inputStream.bufferedReader().readText()
                403, 429 -> throw UpdateFailure(
                    if (it.getHeaderField("x-ratelimit-remaining") == "0" || code == 429) UpdateProblem.RATE_LIMITED
                    else UpdateProblem.OFFLINE,
                    "GitHub answered $code.",
                )
                404 -> null
                else -> throw UpdateFailure(UpdateProblem.OFFLINE, "GitHub answered $code.")
            }
        }
    }

    /**
     * Downloads [apk] to [to], reporting bytes written, and checks its size and SHA-256 against the release. A file
     * already there that matches is kept as is.
     */
    override fun download(apk: ReleaseApk, to: File, onProgress: (Long) -> Unit) {
        if (to.isFile && matches(to, apk)) return
        to.parentFile?.mkdirs()
        val part = File(to.path + ".part")
        var conn = open(apk.apiUrl, "application/octet-stream")
        // GitHub redirects to a signed storage URL.
        try {
            var hops = 0
            while (conn.code() in 300..399) {
                if (++hops > MAX_REDIRECTS) throw UpdateFailure(UpdateProblem.OFFLINE, "Too many redirects.")
                val next = conn.getHeaderField("Location") ?: throw UpdateFailure(UpdateProblem.OFFLINE, "Redirect without a location.")
                conn.disconnect()
                conn = open(next, "application/octet-stream")
            }
        } catch (t: Throwable) {
            conn.disconnect()
            throw t
        }
        conn.use {
            if (it.code() != 200) throw UpdateFailure(UpdateProblem.OFFLINE, "Download answered ${it.code()}.")
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            try {
                it.inputStream.use { input ->
                    storing { part.outputStream() }.use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            storing { out.write(buf, 0, n) }
                            digest.update(buf, 0, n)
                            done += n
                            if (done > apk.size) break
                            onProgress(done)
                        }
                    }
                }
            } catch (t: Throwable) {
                part.delete()
                throw t
            }
            if (done != apk.size || (apk.sha256 != null && digest.digest().hex() != apk.sha256)) {
                part.delete()
                throw UpdateFailure(UpdateProblem.BAD_DOWNLOAD)
            }
        }
        try {
            Files.move(part.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            part.delete()
            throw UpdateFailure(UpdateProblem.BAD_DOWNLOAD, "Could not store the download.")
        }
    }

    /** Runs [block], which writes the file. Its errors are not the network's, which [use] takes every other one for. */
    private inline fun <T> storing(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw UpdateFailure(UpdateProblem.NO_SPACE, e.message)
    }

    private fun open(url: String, accept: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        }

    private fun HttpURLConnection.code(): Int = try {
        responseCode
    } catch (e: IOException) {
        throw UpdateFailure(UpdateProblem.OFFLINE, e.message)
    }

    private inline fun <T> HttpURLConnection.use(block: (HttpURLConnection) -> T): T = try {
        block(this)
    } catch (e: IOException) {
        throw UpdateFailure(UpdateProblem.OFFLINE, e.message)
    } finally {
        disconnect()
    }

    companion object {
        private const val MAX_REDIRECTS = 5

        fun matches(file: File, apk: ReleaseApk): Boolean =
            file.length() == apk.size && (apk.sha256 == null || sha256(file) == apk.sha256)

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            return digest.digest().hex()
        }

        private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
    }
}
