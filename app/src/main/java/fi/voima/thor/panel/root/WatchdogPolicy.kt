package fi.voima.thor.panel.root

import java.io.File
import java.nio.file.Files

/**
 * Pure JVM-testable validators mirroring `voima_panel_daemon.cpp` and guarding `PanelWorkerMain`.
 */
object WatchdogPolicy {
    const val ALLOWED_WRITABLE_PROP: String = "sys.temp.disabled.touch"
    /** "1" while AYN's equalizer has Voimathor's levels, see sound/VoimaEqualizer.kt. */
    const val EQUALIZER_PROP: String = "sys.voima.equalizer"
    /** "<mode>,<keyFlag>" while recent apps temporarily moves a bottom focus lock to top. */
    const val RECENTS_FOCUS_LOCK_PROP: String = "sys.voima.recents_focus_lock"
    /** "<float>" (e.g. "0.000") while Voimathor dims the wallpaper to 1.0 for recents swipe-up. */
    const val WALLPAPER_DIM_PROP: String = "sys.voima.wallpaper_dim"
    /** The charging power level to put back while the charge limit holds Direct Power Supply on, "0" for none. Else empty. */
    const val CHARGE_LIMIT_PROP: String = "sys.voima.charge_limit"
    /** "1" while AYN's 80 % box is ticked because of Voimathor's limit. Else empty. */
    const val CHARGE_BOX_PROP: String = "sys.voima.charge_box"
    const val RECORDING_DIR_SDCARD_PREFIX: String = "/sdcard/Movies/"
    const val RECORDING_DIR_EMULATED_PREFIX: String = "/storage/emulated/0/Movies/"

    private val RECORDING_DIR_PREFIXES = listOf(
        RECORDING_DIR_SDCARD_PREFIX,
        RECORDING_DIR_EMULATED_PREFIX,
    )
    private val DEFAULT_STORAGE_ROOTS = listOf(
        File("/storage/emulated/0"),
        File("/sdcard"),
    )

    private val PACKAGE_REGEX = Regex("""^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+$""")
    private val SETTING_KEY_REGEX = Regex("""^[A-Za-z0-9_.:-]{1,128}$""")
    private val ALLOWED_NAMESPACES = setOf("system", "secure", "global")

    fun isValidPackageName(pkg: String): Boolean =
        pkg.length <= 128 && PACKAGE_REGEX.matches(pkg)

    fun isAllowedReadPath(path: String): Boolean {
        if (path.isEmpty() || path.contains("..")) return false
        return path.startsWith("/sys/") || path == "/proc/stat" || path == "/proc/meminfo"
    }

    fun isAllowedWritableProp(key: String): Boolean =
        key == ALLOWED_WRITABLE_PROP || key == EQUALIZER_PROP || key == RECENTS_FOCUS_LOCK_PROP || key == WALLPAPER_DIM_PROP ||
            key == CHARGE_LIMIT_PROP || key == CHARGE_BOX_PROP

    fun isValidSettingNamespace(namespace: String): Boolean = namespace in ALLOWED_NAMESPACES

    fun isValidSettingKey(key: String): Boolean = SETTING_KEY_REGEX.matches(key)

    fun isValidRecordingPath(path: String): Boolean {
        if (path.isEmpty() || path.contains("..")) return false
        val prefix = RECORDING_DIR_PREFIXES.firstOrNull { path.startsWith(it) } ?: return false
        if (!path.endsWith(".mp4", ignoreCase = true)) return false
        val name = path.removePrefix(prefix)
        return name.isNotEmpty() && !name.contains('/') && !name.contains('\\')
    }

    /**
     * Canonicalizes [path] and its parent directory against [storageRoots] + [relativeSubdir]
     * to reject symlinks escaping the expected external storage directory.
     */
    fun isCanonicalPathUnderSubdir(
        path: String,
        relativeSubdir: String,
        storageRoots: List<File> = DEFAULT_STORAGE_ROOTS,
    ): Boolean {
        val file = File(path)
        val parent = file.parentFile ?: return false
        if (runCatching { Files.isSymbolicLink(file.toPath()) || Files.isSymbolicLink(parent.toPath()) }.getOrDefault(false)) {
            return false
        }
        val canonicalParent = runCatching { parent.canonicalPath }.getOrNull() ?: return false
        val canonicalFile = runCatching { file.canonicalPath }.getOrNull() ?: return false
        val normalizedSubdir = relativeSubdir.trim('/')
        return storageRoots.any { root ->
            val canonicalRoot = runCatching { root.canonicalPath }.getOrNull() ?: return@any false
            val expectedDir = "$canonicalRoot${File.separator}$normalizedSubdir"
            canonicalParent == expectedDir &&
                canonicalFile.startsWith("$expectedDir${File.separator}")
        }
    }

    fun isCanonicalRecordingPath(
        path: String,
        storageRoots: List<File> = DEFAULT_STORAGE_ROOTS,
    ): Boolean = isValidRecordingPath(path) &&
        isCanonicalPathUnderSubdir(path, "Movies", storageRoots)
}
