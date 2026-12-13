package fi.voima.thor.core.helper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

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
}
