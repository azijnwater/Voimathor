package fi.voima.thor.panel.root

import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.TimeUnit

/**
 * Builds `src/test/cpp/voima_panel_daemon_test.cpp` (which includes the real daemon source) as a static
 * x86_64 NDK binary and runs it on the host. Covers the daemon's focus-lock read, control-socket
 * registration generation, and the serialized stock worker. Skipped where no NDK or x86_64 Linux host exists.
 */
class DaemonNativeTest {

    @Test
    fun daemonHostTestsPass() {
        val clang = findClang()
        assumeTrue("NDK clang++ for x86_64 Linux hosts not found", clang != null)

        val source = File("src/test/cpp/voima_panel_daemon_test.cpp").absoluteFile
        val cacheDir = File("build/tmp/daemonNativeTest").absoluteFile.apply { mkdirs() }
        val key = sourceHash(clang!!.path)
        val binary = File(cacheDir, "voima_panel_daemon_test_$key")

        if (!binary.canExecute()) {
            val tmp = File(cacheDir, "voima_panel_daemon_test_$key.tmp")
            val build = run(
                listOf(clang.path, "-std=c++17", "-static", "-fno-exceptions", "-fno-rtti", "-w", "-o", tmp.path, source.path),
                timeoutSeconds = 180,
            )
            assertEquals("native test build failed:\n${build.second}", 0, build.first)
            if (!tmp.renameTo(binary)) {
                tmp.copyTo(binary, overwrite = true)
                binary.setExecutable(true)
                tmp.delete()
            }
            cacheDir.listFiles()?.filter { it.name.startsWith("voima_panel_daemon_test_") && it != binary }?.forEach { it.delete() }
        }

        val result = run(listOf(binary.path), timeoutSeconds = 120)
        assertEquals("native daemon tests failed:\n${result.second}", 0, result.first)
    }

    private fun sourceHash(clangPath: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(clangPath.toByteArray())
        listOf(File("src/main/cpp"), File("src/test/cpp"))
            .flatMap { dir -> dir.listFiles()?.filter { it.isFile && (it.name.endsWith(".cpp") || it.name.endsWith(".h")) }.orEmpty() }
            .sortedBy { it.path }
            .forEach { f ->
                digest.update(f.name.toByteArray())
                digest.update(f.readBytes())
            }
        return digest.digest().joinToString("") { "%02x".format(it) }.take(16)
    }

    private fun run(command: List<String>, timeoutSeconds: Long): Pair<Int, String> {
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val output = StringBuilder()
        val reader = Thread { output.append(process.inputStream.bufferedReader().readText()) }.apply { start() }
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            reader.join(1_000)
            return -1 to "timed out after ${timeoutSeconds}s\n$output"
        }
        reader.join()
        return process.exitValue() to output.toString()
    }

    private fun findClang(): File? {
        if (!System.getProperty("os.name").orEmpty().startsWith("Linux")) return null
        if (System.getProperty("os.arch") !in setOf("amd64", "x86_64")) return null
        val ndk = sdkDir()?.let { File(it, "ndk/$NDK_VERSION") } ?: return null
        return File(ndk, "toolchains/llvm/prebuilt/linux-x86_64/bin/x86_64-linux-android33-clang++")
            .takeIf { it.canExecute() }
    }

    private fun sdkDir(): String? {
        System.getenv("ANDROID_HOME")?.takeIf { it.isNotBlank() }?.let { return it }
        System.getenv("ANDROID_SDK_ROOT")?.takeIf { it.isNotBlank() }?.let { return it }
        val props = File("../local.properties").takeIf { it.isFile } ?: return null
        return Properties().apply { props.inputStream().use { load(it) } }.getProperty("sdk.dir")
    }

    private companion object {
        /** Matches `ndkVersion` in app/build.gradle.kts. */
        const val NDK_VERSION = "28.2.13676358"
    }
}
