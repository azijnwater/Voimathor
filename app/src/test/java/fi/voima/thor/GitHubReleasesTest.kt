package fi.voima.thor

import fi.voima.thor.update.GitHubReleases
import fi.voima.thor.update.ReleaseApk
import fi.voima.thor.update.UpdateFailure
import fi.voima.thor.update.UpdateProblem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** What a download that fails is blamed on. A server on this computer stands in for GitHub. */
@RunWith(RobolectricTestRunner::class)
class GitHubReleasesTest {
    @get:Rule val folder = TemporaryFolder()

    private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))

    @After fun closeServer() = server.close()

    /** Answers one request with [answer], then hangs up. */
    private fun serve(answer: String) = thread(isDaemon = true) {
        server.accept().use { socket ->
            val request = socket.getInputStream().bufferedReader()
            while (!request.readLine().isNullOrEmpty()) Unit
            socket.getOutputStream().write(answer.toByteArray())
        }
    }

    private val apk = ReleaseApk("x.apk", 10, null, "http://127.0.0.1:${server.localPort}/x.apk")

    private fun download(to: File) = GitHubReleases("http://127.0.0.1", "a/b", "test").download(apk, to) {}

    @Test fun aDownloadIsStored() {
        serve("HTTP/1.1 200 OK\r\nContent-Length: 10\r\nConnection: close\r\n\r\n0123456789")
        val to = File(folder.root, "x.apk")
        download(to)
        assertEquals("0123456789", to.readText())
    }

    @Test fun aFileThatCannotBeWrittenIsNotBlamedOnTheNetwork() {
        serve("HTTP/1.1 200 OK\r\nContent-Length: 10\r\nConnection: close\r\n\r\n0123456789")
        // A folder in its place: the file can't be opened, as on a full disk.
        folder.newFolder("x.apk.part")
        val failure = assertThrows(UpdateFailure::class.java) { download(File(folder.root, "x.apk")) }
        assertEquals(UpdateProblem.NO_SPACE, failure.problem)
        assertEquals("Not enough space", failure.problem.title)
    }

    @Test fun aConnectionThatBreaksIsStillBlamedOnTheNetwork() {
        serve("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\na\r\n0123")
        val failure = assertThrows(UpdateFailure::class.java) { download(File(folder.root, "x.apk")) }
        assertEquals(UpdateProblem.OFFLINE, failure.problem)
        assertFalse(File(folder.root, "x.apk.part").exists())
    }
}
