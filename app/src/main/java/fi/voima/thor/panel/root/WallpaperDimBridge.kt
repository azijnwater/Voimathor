package fi.voima.thor.panel.root

import android.os.IBinder
import android.os.Process
import android.util.Log
import java.io.File

/**
 * Root-side access to Android 13's WallpaperManager dim amount, with quiet Quickstep SIGKILL before
 * changing the dim amount so AYN's RecentsActivity.onDestroy() bug never triggers a crash dialog.
 */
internal object WallpaperDimBridge {
    private const val TAG = "VoimaWallpaperDim"
    private const val LAUNCHER_PKG = "com.android.launcher3"

    private val service: Any? by lazy {
        runCatching {
            val sm = Class.forName("android.os.ServiceManager")
            val binder = sm.getMethod("getService", String::class.java).invoke(null, "wallpaper") as? IBinder ?: return@runCatching null
            val stub = Class.forName("android.app.IWallpaperManager\$Stub")
            stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        }.onFailure { Log.w(TAG, "no wallpaper service", it) }.getOrNull()
    }

    fun get(): Float? = runCatching {
        val svc = service ?: return@runCatching null
        (svc.javaClass.getMethod("getWallpaperDimAmount").invoke(svc) as? Float)
    }.onFailure { Log.w(TAG, "getWallpaperDimAmount failed", it) }.getOrNull()

    fun set(amount: Float): Boolean = runCatching {
        val svc = service ?: return@runCatching false
        svc.javaClass.getMethod("setWallpaperDimAmount", Float::class.javaPrimitiveType).invoke(svc, amount.coerceIn(0f, 1f))
        true
    }.onFailure { Log.w(TAG, "setWallpaperDimAmount failed", it) }.getOrDefault(false)

    /**
     * Quietly ends `com.android.launcher3` via SIGKILL (so `RecentsActivity.onDestroy()` never runs),
     * waits until the PID is gone, then applies [amount]. No-op if the dim amount already matches.
     * After applying, ensures Quickstep has restarted within 2 s so navigation gestures never stall.
     */
    fun setQuiet(amount: Float): Boolean {
        val target = amount.coerceIn(0f, 1f)
        val live = get()
        if (live != null && kotlin.math.abs(live - target) < 0.01f) return true
        val hadLauncher = findPids(LAUNCHER_PKG).isNotEmpty()
        quietKillQuickstep()
        val ok = set(target)
        if (ok) Log.i(TAG, "Quietly set wallpaper dim to $target")
        if (hadLauncher) ensureQuickstepReturns()
        return ok
    }

    private fun ensureQuickstepReturns() {
        Thread({
            val deadline = System.nanoTime() + 2_000_000_000L
            while (System.nanoTime() < deadline) {
                if (findPids(LAUNCHER_PKG).isNotEmpty()) return@Thread
                runCatching { Thread.sleep(100) }
            }
            if (findPids(LAUNCHER_PKG).isEmpty()) {
                Log.w(TAG, "Quickstep did not restart within 2 s; starting TouchInteractionService")
                runCatching {
                    ProcessBuilder(
                        "/system/bin/am", "startservice",
                        "-n", "$LAUNCHER_PKG/com.android.quickstep.TouchInteractionService",
                    ).redirectErrorStream(true).start().waitFor()
                }
            }
        }, "voima-quickstep-check").apply { isDaemon = true }.start()
    }

    /** Sends SIGKILL to `com.android.launcher3` only, waits up to 600 ms for exit. At most one attempt. */
    fun quietKillQuickstep(): Boolean {
        val pids = findPids(LAUNCHER_PKG)
        if (pids.isEmpty()) return true
        for (pid in pids) {
            runCatching { Process.sendSignal(pid, Process.SIGNAL_KILL) }
        }
        val deadline = System.nanoTime() + 600_000_000L
        while (System.nanoTime() < deadline) {
            if (pids.none { File("/proc/$it").exists() }) return true
            runCatching { Thread.sleep(20) }
        }
        return pids.none { File("/proc/$it").exists() }
    }

    /**
     * Checks whether [homePkg]'s Display-0 BASE_APPLICATION window carries `FLAG_SHOW_WALLPAPER`.
     * Returns `true` (shows wallpaper), `false` (covers wallpaper itself), or `null` (window not found).
     */
    fun homeShowsWallpaper(homePkg: String): Boolean? {
        if (homePkg.isEmpty()) return null
        return runCatching {
            val proc = ProcessBuilder("/system/bin/dumpsys", "window", "windows").redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().readText()
            proc.waitFor()
            parseHomeShowsWallpaper(out, homePkg)
        }.onFailure { Log.w(TAG, "homeShowsWallpaper failed", it) }.getOrNull()
    }

    internal fun parseHomeShowsWallpaper(dumpsys: String, homePkg: String): Boolean? {
        var inWindow = false
        var display0 = false
        var matchesPkg = false
        var baseApp = false
        var sawFlags = false
        var showsWallpaper = false

        fun finishBlock(): Boolean? =
            if (inWindow && display0 && matchesPkg && baseApp && sawFlags) showsWallpaper else null

        for (raw in dumpsys.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("Window #")) {
                finishBlock()?.let { return it }
                inWindow = true
                display0 = false
                matchesPkg = false
                baseApp = false
                sawFlags = false
                showsWallpaper = false
                continue
            }
            if (!inWindow) continue
            if (line.startsWith("mDisplayId=")) {
                display0 = line.startsWith("mDisplayId=0 ") || line == "mDisplayId=0"
            }
            if (line.contains("package=$homePkg ") || line.endsWith("package=$homePkg")) {
                matchesPkg = true
            }
            if (line.contains("ty=BASE_APPLICATION")) {
                baseApp = true
            }
            if (line.startsWith("fl=")) {
                sawFlags = true
                if (line.contains("SHOW_WALLPAPER")) showsWallpaper = true
            }
        }
        return finishBlock()
    }

    private fun findPids(exactCmdline: String): List<Int> {
        val out = mutableListOf<Int>()
        val procDir = File("/proc")
        val entries = procDir.listFiles() ?: return out
        for (entry in entries) {
            val pid = entry.name.toIntOrNull() ?: continue
            val cmd = runCatching {
                File(entry, "cmdline").readBytes().takeWhile { it != 0.toByte() }.toByteArray().decodeToString()
            }.getOrNull() ?: continue
            if (cmd == exactCmdline) out += pid
        }
        return out
    }
}
