package fi.voima.thor.sleep

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Process

/** A wake lock that Android honours, so the Thor can't reach deep sleep. [uid] is the app it is held for. */
data class HeldLock(val tag: String, val uid: Int) {
    /** Held by Android's sound service while the app plays. Its low latency path has names of its own, such as MmapPlayback. */
    val sound: Boolean get() = tag.startsWith("Audio") || tag.startsWith("Mmap")

    companion object {
        private val LINE = Regex("""PARTIAL_WAKE_LOCK\s+'(.*?)'.*\(uid=(\d+)(?:.*ws=WorkSource\{([^}]*))?""")

        /** The full tag of a job or a sync names apps and accounts, so only its first word is kept. */
        private val FIRST_WORD = Regex("""^[*\w-]+""")

        /** Reads the wake lock lines of `dumpsys power`, joined by `|`. Doze ignores the ones marked DISABLED. One lock can be for several apps. */
        internal fun parse(dump: String?): List<HeldLock> = dump.orEmpty().split('|').filter { " DISABLED" !in it }.flatMap { line ->
            val (tag, owner, heldFor) = LINE.find(line)?.destructured ?: return@flatMap emptyList()
            heldFor.split(',').mapNotNull { it.trim().substringBefore(' ').toIntOrNull() }.ifEmpty { listOf(owner.toInt()) }
                .map { HeldLock(FIRST_WORD.find(tag)?.value ?: "unnamed", it) }
        }
    }
}

/** [shown] is for the player's own activity log. [reported] goes in bug reports and never names an app the player installed. */
data class KeptAwakeBy(val shown: String, val reported: String) {
    companion object {
        fun lock(context: Context, lock: HeldLock, paused: Boolean): KeptAwakeBy {
            if (lock.uid < Process.FIRST_APPLICATION_UID) return "Android (${lock.tag})".let { KeptAwakeBy(it, it) }
            val pm = context.packageManager
            val app = pm.getPackagesForUid(lock.uid)?.firstOrNull()?.let { runCatching { pm.getApplicationInfo(it, 0) }.getOrNull() }
            val how = (if (lock.sound) "sound" else "wake lock") + if (paused) ", paused" else ""
            val name = app?.takeIf { it.packageName == context.packageName || it.flags and ApplicationInfo.FLAG_SYSTEM != 0 }?.packageName
            return KeptAwakeBy(app?.loadLabel(pm)?.toString() ?: "uid ${lock.uid}", "${name ?: "an app the player installed"} ($how)")
        }

        fun kernel(source: String): KeptAwakeBy = "Android ($source)".let { KeptAwakeBy(it, it) }
    }
}
