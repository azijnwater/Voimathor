package fi.voima.thor.panel.root

import java.io.File
import java.nio.file.Files

/**
 * Pure JVM-testable validators mirroring `voima_panel_daemon.cpp` and guarding `PanelWorkerMain`.
 */
object WatchdogPolicy {
    const val ALLOWED_WRITABLE_PROP: String = "sys.temp.disabled.touch"
    const val SCREENSHOT_DIR_PREFIX: String = "/sdcard/Pictures/Screenshots/"
    const val RECORDING_DIR_SDCARD_PREFIX: String = "/sdcard/Movies/"
    const val RECORDING_DIR_EMULATED_PREFIX: String = "/storage/emulated/0/Movies/"

    private val SCREENSHOT_DIR_PREFIXES = listOf(
        SCREENSHOT_DIR_PREFIX,
        "/storage/emulated/0/Pictures/Screenshots/",
    )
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

    fun isAllowedWritableProp(key: String): Boolean = key == ALLOWED_WRITABLE_PROP

    fun isValidSettingNamespace(namespace: String): Boolean = namespace in ALLOWED_NAMESPACES

    fun isValidSettingKey(key: String): Boolean = SETTING_KEY_REGEX.matches(key)

    fun isValidScreenshotPath(path: String): Boolean {
        if (path.isEmpty() || path.contains("..")) return false
        val prefix = SCREENSHOT_DIR_PREFIXES.firstOrNull { path.startsWith(it) } ?: return false
        if (!path.endsWith(".png", ignoreCase = true)) return false
        val name = path.removePrefix(prefix)
        return name.isNotEmpty() && !name.contains('/') && !name.contains('\\')
    }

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

    fun isCanonicalScreenshotPath(
        path: String,
        storageRoots: List<File> = DEFAULT_STORAGE_ROOTS,
    ): Boolean = isValidScreenshotPath(path) &&
        isCanonicalPathUnderSubdir(path, "Pictures/Screenshots", storageRoots)

    fun isCanonicalRecordingPath(
        path: String,
        storageRoots: List<File> = DEFAULT_STORAGE_ROOTS,
    ): Boolean = isValidRecordingPath(path) &&
        isCanonicalPathUnderSubdir(path, "Movies", storageRoots)
}
