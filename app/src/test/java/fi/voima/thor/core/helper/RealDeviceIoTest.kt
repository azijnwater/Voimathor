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

    @Test fun procSeqFileReadsAllShortChunksWithoutTruncating() {
        // Simulate a /proc/ seq_file that returns < 4096 bytes per pread at record boundaries
        // (such as /proc/bus/input/devices, which stops short of a page so a stanza is not split).
        val chunk1 = "I: Bus=0019 Vendor=0001\n".repeat(150).toByteArray() // 3600 bytes (< 4096)
        val chunk2 = "N: Name=\"AYN Gamepad\"\nH: Handlers=event5\n".repeat(60).toByteArray() // 2460 bytes
        val full = chunk1 + chunk2
        val maxPerCall = intArrayOf(chunk1.size, chunk2.size, 4096)
        var calls = 0
        val text = io.readFromChunksForTest(stopAfterProcStatCpu = false, singleReadHint = false) { dst, offset ->
            val off = offset.toInt()
            if (off >= full.size) return@readFromChunksForTest -1
            val cap = maxPerCall.getOrElse(calls) { 4096 }
            calls++
            val n = minOf(full.size - off, dst.remaining(), cap)
            dst.put(full, off, n)
            n
        }
        assertEquals(String(full, Charsets.UTF_8), text)
        assertTrue("expected multiple pread calls across short seq_file chunks, got $calls", calls >= 2)

        // Sysfs attributes under one page still finish in a single pread(0) without an extra EOF call.
        var sysfsCalls = 0
        val sysfs = io.readFromChunksForTest(stopAfterProcStatCpu = false, singleReadHint = true) { dst, _ ->
            sysfsCalls++
            val b = "54321\n".toByteArray()
            dst.put(b)
            b.size
        }
        assertEquals("54321\n", sysfs)
        assertEquals(1, sysfsCalls)
    }
}
