package fi.voima.thor.core.helper

import java.io.File

/**
 * Helpers for the same app that started before this one. When the app is updated or restarted, the old helper sees the
 * connection close and hands everything back, which takes up to a second. A new helper that already served by then would
 * have its settings overwritten. They are found by process and not by a lock, so a helper from an older version counts too.
 */
internal class EarlierHelpers(private val uid: Int, private val ownPid: Int, private val proc: File = File("/proc")) {
    private val ownStart = startOf(ownPid)

    /** Waits until they are gone, at most [limitMs]. False when one is still there: it hangs, and the app can't wait for it. */
    fun awaitGone(limitMs: Long = LIMIT_MS, now: () -> Long = { System.nanoTime() / 1_000_000 }, sleep: (Long) -> Unit = Thread::sleep): Boolean {
        val until = now() + limitMs
        val left = find().toMutableList()
        while (true) {
            left.removeAll { !isHelper(it) }
            if (left.isEmpty()) return true
            if (now() >= until) return false
            sleep(POLL_MS)
        }
    }

    /** Only earlier ones, so two that start together don't wait for each other. */
    private fun find(): List<Int> {
        val own = ownStart ?: return emptyList()
        return proc.list().orEmpty().mapNotNull(String::toIntOrNull).filter { pid ->
            pid != ownPid && isHelper(pid) && startOf(pid)?.let { it < own || (it == own && pid < ownPid) } == true
        }
    }

    private fun isHelper(pid: Int): Boolean {
        val args = runCatching { File(proc, "$pid/cmdline").readText() }.getOrNull()?.split('\u0000', ' ') ?: return false
        return HelperMain::class.java.name in args && uid.toString() in args
    }

    /** Clock ticks since boot, field 22 of `stat`. The name before it is in brackets and can hold spaces. */
    private fun startOf(pid: Int): Long? =
        runCatching { File(proc, "$pid/stat").readText() }.getOrNull()?.substringAfterLast(')')?.trim()?.split(' ')?.getOrNull(19)?.toLongOrNull()

    companion object {
        /** Well below [ReconnectRule.FIRST_REPLY_MS], which the app waits for the first answer. */
        const val LIMIT_MS = 5_000L
        private const val POLL_MS = 20L
    }
}
