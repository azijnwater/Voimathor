package fi.voima.thor.update

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** The app's own public GitHub repository [repo] ("owner/name"). */
class GitHubReleases(private val repo: String, private val userAgent: String) {

    /** The latest published release (drafts and pre-releases are skipped by GitHub). */
    fun latest(): Release {
        val conn = open("$API/repos/$repo/releases/latest", "application/vnd.github+json")
        return conn.use {
            when (val code = it.code()) {
                200 -> parseRelease(it.inputStream.bufferedReader().readText())
                403, 429 -> throw UpdateFailure(
                    if (it.getHeaderField("x-ratelimit-remaining") == "0" || code == 429) UpdateProblem.RATE_LIMITED
                    else UpdateProblem.OFFLINE,
                    "GitHub answered $code.",
                )
                404 -> throw UpdateFailure(UpdateProblem.NO_RELEASE)
                else -> throw UpdateFailure(UpdateProblem.OFFLINE, "GitHub answered $code.")
            }
        }
    }

    /**
     * Downloads [apk] to [to], reporting bytes written, and checks its size and SHA-256 against the release. A file
     * already there that matches is kept as is.
     */
    fun download(apk: ReleaseApk, to: File, onProgress: (Long) -> Unit) {
        if (to.isFile && matches(to, apk)) return
        to.parentFile?.mkdirs()
        val part = File(to.path + ".part")
        var conn = open(apk.apiUrl, "application/octet-stream")
        // GitHub redirects to a signed storage URL.
        var hops = 0
        while (conn.code() in 300..399) {
            if (++hops > MAX_REDIRECTS) throw UpdateFailure(UpdateProblem.OFFLINE, "Too many redirects.")
            val next = conn.getHeaderField("Location") ?: throw UpdateFailure(UpdateProblem.OFFLINE, "Redirect without a location.")
            conn.disconnect()
            conn = open(next, "application/octet-stream")
        }
        conn.use {
            if (it.code() != 200) throw UpdateFailure(UpdateProblem.OFFLINE, "Download answered ${it.code()}.")
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            it.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        if (done > apk.size) break
                        onProgress(done)
                    }
                }
            }
            if (done != apk.size || (apk.sha256 != null && digest.digest().hex() != apk.sha256)) {
                part.delete()
                throw UpdateFailure(UpdateProblem.BAD_DOWNLOAD)
            }
        }
        if (!part.renameTo(to)) throw UpdateFailure(UpdateProblem.BAD_DOWNLOAD, "Could not store the download.")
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
        private const val API = "https://api.github.com"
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
