package fi.voima.thor.sleep

import android.content.Context
import android.content.pm.ApplicationInfo
import fi.voima.thor.core.TopScreen
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootExec

/**
 * Freezes and thaws app/game processes using Linux cgroup v2 freezer (`/sys/fs/cgroup/uid_<uid>/pid_<pid>/cgroup.freeze`)
 * so a suspended game cannot hold `AudioMix` or CPU wake locks while asleep, and thaws immediately on wake to prevent ANRs.
 */
class ProcessFreezer(
    private val app: Context,
    private val root: RootExec = RootClient.shared,
) {
    /** True if [packageName] is safe to offer in "Pause other apps". */
    fun canPause(packageName: String): Boolean {
        if (packageName == app.packageName || packageName in NEVER_PAUSE) return false
        val info = runCatching { app.packageManager.getApplicationInfo(packageName, 0) }.getOrNull() ?: return false
        val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
            (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
        return !isSystem
    }

    /** Returns the foreground app on the top display if it is pausable, or null otherwise. */
    fun foregroundPausableApp(): String? {
        val pkg = TopScreen.app(app).getOrNull() ?: return null
        return pkg.takeIf { it != app.packageName && it !in NEVER_PAUSE }
    }

    fun uidOf(packageName: String): Int? = runCatching {
        app.packageManager.getApplicationInfo(packageName, 0).uid
    }.getOrNull()

    /** True if [uid] has at least one live cgroup v2 process directory. */
    fun hasLiveProcesses(uid: Int): Boolean = livePidDirs(uid).isNotEmpty()

    /**
     * Freezes all live cgroup v2 process directories belonging to [uid].
     * Returns true on success; on failure, callers should safety-thaw before clearing the ledger.
     */
    fun freezeUid(uid: Int): Boolean {
        val cmd = "for d in /sys/fs/cgroup/uid_$uid/pid_*; do [ -f \"\$d/cgroup.freeze\" ] && echo 1 > \"\$d/cgroup.freeze\"; done"
        return root.exec(cmd).isSuccess
    }

    /** Thaws all cgroup v2 process directories for a previously recorded `pkg:uid` token. */
    fun thawToken(token: String): Boolean {
        val uid = token.substringAfterLast(':').toIntOrNull() ?: return true
        val cmd = "for d in /sys/fs/cgroup/uid_$uid/pid_*; do [ -f \"\$d/cgroup.freeze\" ] && echo 0 > \"\$d/cgroup.freeze\"; done"
        return root.exec(cmd).isSuccess
    }

    /**
     * Finds live cgroup v2 PID directories under `/sys/fs/cgroup/uid_<uid>/pid_*`.
     * Uses `cat` in addition to `[ -s ]` because kernel cgroup virtual files report 0 bytes in `stat`.
     */
    internal fun livePidDirs(uid: Int): List<String> {
        val out = root.exec(
            "{ for d in /sys/fs/cgroup/uid_$uid/pid_*; do [ -s \"\$d/cgroup.procs\" ] || [ -n \"\$(cat \"\$d/cgroup.procs\" 2>/dev/null)\" ] && echo \"\$d\"; done; } | tr '\\n' '|'",
        ).getOrNull() ?: return emptyList()
        return out.split('|').map { it.trim() }.filter { it.startsWith("/sys/fs/cgroup/uid_$uid/pid_") }
    }

    companion object {
        /** Packages that must never be frozen (system UI, clock alarms, Voimathor, AYN services). */
        internal val NEVER_PAUSE = setOf(
            "android",
            "com.android.systemui",
            "com.android.deskclock",
            "com.google.android.deskclock",
            "com.android.settings",
            "com.odin.dualscreen.assistant",
        )
    }
}
