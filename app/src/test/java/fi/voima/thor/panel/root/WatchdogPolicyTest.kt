package fi.voima.thor.panel.root

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class WatchdogPolicyTest {

    @Test
    fun validatorsEnforceStrictAllowlists() {
        // Package names
        assertTrue(WatchdogPolicy.isValidPackageName("fi.voima.thor"))
        assertTrue(WatchdogPolicy.isValidPackageName("com.odin.dualscreen.assistant"))
        assertFalse(WatchdogPolicy.isValidPackageName("singleword"))
        assertFalse(WatchdogPolicy.isValidPackageName("fi.voima.thor; rm -rf /"))
        assertFalse(WatchdogPolicy.isValidPackageName(""))

        // Read paths
        assertTrue(WatchdogPolicy.isAllowedReadPath("/sys/class/thermal/thermal_zone48/temp"))
        assertTrue(WatchdogPolicy.isAllowedReadPath("/proc/stat"))
        assertTrue(WatchdogPolicy.isAllowedReadPath("/proc/meminfo"))
        assertFalse(WatchdogPolicy.isAllowedReadPath("/sys/../etc/passwd"))
        assertFalse(WatchdogPolicy.isAllowedReadPath("/proc/version"))
        assertFalse(WatchdogPolicy.isAllowedReadPath("/data/system/packages.list"))

        // Writable prop
        assertTrue(WatchdogPolicy.isAllowedWritableProp("sys.temp.disabled.touch"))
        assertFalse(WatchdogPolicy.isAllowedWritableProp("ro.debuggable"))
        assertFalse(WatchdogPolicy.isAllowedWritableProp("persist.sys.foo"))

        // Setting namespace & key
        assertTrue(WatchdogPolicy.isValidSettingNamespace("system"))
        assertTrue(WatchdogPolicy.isValidSettingNamespace("secure"))
        assertTrue(WatchdogPolicy.isValidSettingNamespace("global"))
        assertFalse(WatchdogPolicy.isValidSettingNamespace("invalid"))
        assertTrue(WatchdogPolicy.isValidSettingKey("dual_screen_display_mode"))
        assertTrue(WatchdogPolicy.isValidSettingKey("a.b:c-d_1"))
        assertFalse(WatchdogPolicy.isValidSettingKey("bad key"))
        assertFalse(WatchdogPolicy.isValidSettingKey("bad;key"))
        assertFalse(WatchdogPolicy.isValidSettingKey(""))

        // Screenshot path
        assertTrue(WatchdogPolicy.isValidScreenshotPath("/sdcard/Pictures/Screenshots/Screenshot_2026_top.png"))
        assertTrue(WatchdogPolicy.isValidScreenshotPath("/storage/emulated/0/Pictures/Screenshots/Screenshot_2026_top.png"))
        assertFalse(WatchdogPolicy.isValidScreenshotPath("/sdcard/Pictures/Screenshots/../evil.png"))
        assertFalse(WatchdogPolicy.isValidScreenshotPath("/sdcard/Pictures/Screenshots/sub/a.png"))
        assertFalse(WatchdogPolicy.isValidScreenshotPath("/data/local/tmp/a.png"))
        assertFalse(WatchdogPolicy.isValidScreenshotPath("/sdcard/Pictures/Screenshots/a.jpg"))

        // Recording path
        assertTrue(WatchdogPolicy.isValidRecordingPath("/sdcard/Movies/Voimathor_2026.mp4"))
        assertTrue(WatchdogPolicy.isValidRecordingPath("/storage/emulated/0/Movies/Voimathor_2026.mp4"))
        assertFalse(WatchdogPolicy.isValidRecordingPath("/sdcard/Movies/../evil.mp4"))
        assertFalse(WatchdogPolicy.isValidRecordingPath("/sdcard/Movies/sub/a.mp4"))
        assertFalse(WatchdogPolicy.isValidRecordingPath("/data/local/tmp/a.mp4"))
        assertFalse(WatchdogPolicy.isValidRecordingPath("/sdcard/Movies/a.mkv"))
    }

    @Test
    fun canonicalPathValidatorRejectsSymlinkEscapes() {
        val tempRoot = Files.createTempDirectory("voima_storage_test").toFile()
        val outside = Files.createTempDirectory("voima_outside_test").toFile()
        try {
            val realMovies = File(tempRoot, "Movies").apply { mkdirs() }
            val validMp4 = File(realMovies, "Voimathor_1.mp4")
            assertTrue(WatchdogPolicy.isCanonicalPathUnderSubdir(validMp4.absolutePath, "Movies", listOf(tempRoot)))

            // Symlinked file escaping Movies
            val escapedFile = File(realMovies, "escape.mp4")
            Files.createSymbolicLink(escapedFile.toPath(), File(outside, "target.mp4").toPath())
            assertFalse(WatchdogPolicy.isCanonicalPathUnderSubdir(escapedFile.absolutePath, "Movies", listOf(tempRoot)))

            // Symlinked directory escaping Pictures/Screenshots
            val pictures = File(tempRoot, "Pictures").apply { mkdirs() }
            val symlinkScreenshots = File(pictures, "Screenshots")
            Files.createSymbolicLink(symlinkScreenshots.toPath(), outside.toPath())
            val escapedShot = File(symlinkScreenshots, "shot.png")
            assertFalse(
                WatchdogPolicy.isCanonicalPathUnderSubdir(
                    escapedShot.absolutePath,
                    "Pictures/Screenshots",
                    listOf(tempRoot),
                ),
            )
        } finally {
            tempRoot.deleteRecursively()
            outside.deleteRecursively()
        }
    }
}
