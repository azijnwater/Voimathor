package fi.voima.thor.core.helper

import fi.voima.thor.power.device.ProcStat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RealDeviceIoTest {
    @get:Rule val dir = TemporaryFolder()
    private val io = RealDeviceIo({ _, _ -> })

    private fun file(bytes: ByteArray) = dir.newFile().apply { writeBytes(bytes) }.path

    @Test fun readsTrimmedUtf8() {
        assertEquals("schedutil", io.read(file("schedutil\n".toByteArray())))
        assertEquals("a b", io.read(file(" \t a b\r\n\n".toByteArray())))
        assertEquals("päälle €", io.read(file("päälle €\n".toByteArray())))
        assertEquals("", io.read(file(ByteArray(0))))
    }

    @Test fun aLongFileAfterAShortOneComesBackWhole() {
        val long = (0 until 3000).joinToString(" ")
        assertEquals("1", io.read(file("1\n".toByteArray())))
        assertEquals(long, io.read(file("$long\n".toByteArray())))
        assertEquals("2", io.read(file("2".toByteArray())))
    }

    @Test fun aMissingFileIsNull() {
        assertNull(io.read(dir.root.path + "/missing"))
        assertNull(io.read(dir.root.path))
    }

    @Test fun procStatTruncatesBeforeIntrAndSoftirq() {
        val raw = (
            "cpu  100 0 200 300 10 0 0 0\n" +
                "cpu0 50 0 100 150 5 0 0 0\n" +
                "intr 99999 0 0 0\n" +
                "softirq 1 2 3\n"
            ).toByteArray()
        val cut = RealDeviceIo.scanProcStatCpuLines(raw, raw.size, 0, false)
        assertTrue(cut > 0)
        val truncated = String(raw, 0, cut.toInt(), Charsets.UTF_8).trim()
        assertEquals("cpu  100 0 200 300 10 0 0 0\ncpu0 50 0 100 150 5 0 0 0", truncated)
        assertEquals(1, ProcStat.parse(truncated).size)

        if (File("/proc/stat").isFile) {
            val hostStat = io.read("/proc/stat")!!
            assertTrue(hostStat.contains("cpu0"))
            assertFalse(hostStat.contains("intr"))
            assertFalse(hostStat.contains("softirq"))
            assertTrue(ProcStat.parse(hostStat).isNotEmpty())
        }
    }
}
