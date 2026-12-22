package fi.voima.thor.core

import java.util.concurrent.CancellationException

/**
 * Masks what could identify a person in text the bug report copies from logs and crashes: email addresses, MAC, IPv4
 * and IPv6 addresses, runs of 9 or more digits (phone and serial numbers), and shared-storage paths other than
 * Voimathor's own clip and screenshot folders.
 */
object ReportScrub {
    /** Keep diagnostic counters intact. Only failure messages may name a file or account. */
    fun diagnostics(read: () -> String): String = try {
        Words.inEnglish(read)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "Diagnostics failed: ${e.javaClass.simpleName}"
    }

    // Colons inside [...] are escaped: Android's regex engine reads "[:" and ":]" as a POSIX class and fails to compile.
    private val email = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val mac = Regex("""(?<![0-9A-Fa-f\:])(?:[0-9A-Fa-f]{2}[\:-]){5}[0-9A-Fa-f]{2}(?![0-9A-Fa-f\:])""")

    // Eight groups, or a "::" form; either must hold a digit so "Foo::bar" and clock times stay.
    private val ipv6 = Regex(
        """(?<![0-9A-Za-z\:])(?=[0-9A-Fa-f\:]*\d)(?:(?:[0-9A-Fa-f]{1,4}:){7}[0-9A-Fa-f]{1,4}|""" +
            """(?:[0-9A-Fa-f]{1,4}:){0,6}[0-9A-Fa-f]{0,4}::(?:[0-9A-Fa-f]{1,4}:){0,6}[0-9A-Fa-f]{0,4})(?![0-9A-Za-z\:])""",
    )
    private val ipv4 = Regex("""(?<![\d.])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?![\d.])""")
    private val longNumber = Regex("""\d{9,}""")
    // A file name may hold spaces, so a path runs to a quote, bracket, comma, ": ", the next path or the end of the line.
    private val storagePath = Regex(
        """(?:/storage/emulated/\d+|/storage/self/primary|/sdcard|/data/media/\d+|/storage/[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4})/""" +
            """[^\n'",;)\]}]*?(?=: |\s/|['",;)\]}\n]|$)""",
    )
    // A picked folder's tree URI spells out its name; keep only the provider.
    private val contentUri = Regex("""(content://[A-Za-z0-9._-]+)/[^\s'",;)\]}]+""")
    private val keptFolders = listOf("Movies/Voimathor", "Pictures/Screenshots")

    private const val MAX_LINE = 300

    /** Leave out a word split by the limit. Half an email or address can evade the masks. */
    fun clipLine(text: String): String {
        if (text.length <= MAX_LINE) return text
        var end = MAX_LINE
        while (end > 0 && !text[end].isWhitespace() && !text[end - 1].isWhitespace()) end--
        return text.substring(0, end).trimEnd()
    }

    fun scrub(text: String): String {
        var t = contentUri.replace(text, "$1/<path>")
        t = email.replace(t, "<email>")
        t = storagePath.replace(t) { m ->
            val folder = folderOf(m.value)
            if (keptFolders.any { folder == it || folder.startsWith("$it/") }) m.value else "<path>"
        }
        t = mac.replace(t, "<mac>")
        t = ipv6.replace(t) { m -> if (m.value.count { it == ':' } >= 2) "<ip>" else m.value }
        t = ipv4.replace(t) { m -> if (m.groupValues.drop(1).all { it.toInt() <= 255 }) "<ip>" else m.value }
        return longNumber.replace(t, "<number>")
    }

    /** The part of a shared-storage path below the storage root, e.g. `Movies/Voimathor/clip.mp4`. */
    private fun folderOf(path: String): String {
        val roots = listOf("/storage/emulated/", "/data/media/")
        roots.firstOrNull { path.startsWith(it) }?.let { root ->
            return path.removePrefix(root).substringAfter('/', "")
        }
        if (path.startsWith("/storage/self/primary/")) return path.removePrefix("/storage/self/primary/")
        if (path.startsWith("/sdcard/")) return path.removePrefix("/sdcard/")
        // A removable card: /storage/XXXX-XXXX/...
        return path.removePrefix("/storage/").substringAfter('/', "")
    }
}
