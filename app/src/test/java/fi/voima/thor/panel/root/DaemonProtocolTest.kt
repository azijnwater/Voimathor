package fi.voima.thor.panel.root

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException

class DaemonProtocolTest {

    @Test
    fun requestRoundTripPreservesOpReqIdAndPayload() {
        val payload = PayloadWriter()
            .writeString("fi.voima.thor")
            .writeString("com.odin.dualscreen.assistant")
            .writeBool(true)
            .writeBool(false)
            .writeI32(-42)
            .writeU8(0xAB)
            .toByteArray()

        val req = DaemonRequest(op = DaemonOp.REGISTER_CLIENT, reqId = 1337, payload = payload)
        val wire = ByteArrayOutputStream().also { DaemonCodec.writeRequest(it, req) }.toByteArray()

        assertEquals(DaemonProtocol.HEADER_SIZE + payload.size, wire.size)
        val decoded = DaemonCodec.readRequest(ByteArrayInputStream(wire))
        assertEquals(req, decoded)

        val reader = PayloadReader(decoded.payload)
        assertEquals("fi.voima.thor", reader.readString())
        assertEquals("com.odin.dualscreen.assistant", reader.readString())
        assertTrue(reader.readBool())
        assertFalse(reader.readBool())
        assertEquals(-42, reader.readI32())
        assertEquals(0xAB, reader.readU8())
        assertEquals(0, reader.remaining)
    }

    @Test
    fun responseRoundTripPreservesReqIdStatusAndUtf8Payload() {
        val payload = PayloadWriter()
            .writeI32(DaemonProtocol.PROTOCOL_VERSION)
            .writeString("héllo-thor-日本語")
            .toByteArray()

        val resp = DaemonResponse(reqId = 99, status = DaemonStatus.OK, payload = payload)
        val wire = DaemonCodec.encodeResponse(resp)
        val decoded = DaemonCodec.readResponse(ByteArrayInputStream(wire))

        assertEquals(resp, decoded)
        assertTrue(decoded.isOk)
        val reader = PayloadReader(decoded.payload)
        assertEquals(1, reader.readI32())
        assertEquals("héllo-thor-日本語", reader.readString())
    }

    @Test
    fun negativeStatusMarksResponseNotOk() {
        val resp = DaemonResponse(reqId = 7, status = DaemonStatus.ERR_FORBIDDEN)
        val wire = DaemonCodec.encodeResponse(resp)
        val decoded = DaemonCodec.readResponse(ByteArrayInputStream(wire))
        assertFalse(decoded.isOk)
        assertEquals(DaemonStatus.ERR_FORBIDDEN, decoded.status)
        assertArrayEquals(ByteArray(0), decoded.payload)
    }

    @Test(expected = EOFException::class)
    fun truncatedHeaderThrowsEof() {
        DaemonCodec.readRequest(ByteArrayInputStream(ByteArray(8)))
    }

    @Test(expected = EOFException::class)
    fun truncatedPayloadThrowsEof() {
        val valid = DaemonCodec.encodeRequest(DaemonRequest(DaemonOp.PING, 1, byteArrayOf(1, 2, 3, 4)))
        DaemonCodec.readRequest(ByteArrayInputStream(valid.copyOf(valid.size - 2)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun encodeOversizedRequestRejected() {
        val huge = ByteArray(DaemonProtocol.MAX_PAYLOAD_BYTES + 1)
        DaemonCodec.encodeRequest(DaemonRequest(DaemonOp.READ_FILE, 1, huge))
    }

    @Test(expected = IOException::class)
    fun decodeOversizedResponseRejected() {
        val header = PayloadWriter()
            .writeI32(1) // reqId
            .writeI32(DaemonStatus.OK)
            .writeI32(DaemonProtocol.MAX_PAYLOAD_BYTES + 1)
            .toByteArray()
        DaemonCodec.readResponse(ByteArrayInputStream(header))
    }

    @Test
    fun opCodesAndSlowOpClassificationMatchSpec() {
        assertTrue(DaemonOp.isValid(DaemonOp.PING))
        assertTrue(DaemonOp.isValid(DaemonOp.SHUTDOWN))
        assertTrue(DaemonOp.isValid(DaemonOp.RESUME_STOCK_ASSISTANT))
        assertTrue(DaemonOp.isValid(DaemonOp.READ_FILES_BATCH))
        assertTrue(DaemonOp.isValid(DaemonOp.SAMPLE_POWER))
        assertFalse(DaemonOp.isValid(0))
        assertTrue(DaemonOp.isValid(DaemonOp.OPEN_KEYBOARD))
        assertTrue(DaemonOp.isValid(DaemonOp.IS_AYN_BUTTON_DOWN))
        assertFalse(DaemonOp.isValid(23))

        assertTrue(DaemonOp.isSlowOp(DaemonOp.PUT_SYSTEM_SETTING))
        assertTrue(DaemonOp.isSlowOp(DaemonOp.IS_STOCK_ASSISTANT_ACTIVE))
        assertTrue(DaemonOp.isSlowOp(DaemonOp.SUPPRESS_STOCK_ASSISTANT))
        assertTrue(DaemonOp.isSlowOp(DaemonOp.RESUME_STOCK_ASSISTANT))
        assertTrue(DaemonOp.isSlowOp(DaemonOp.FORCE_STOP_PACKAGE))
        assertTrue(DaemonOp.isSlowOp(DaemonOp.LOCK_SCREEN))
        assertFalse(DaemonOp.isSlowOp(DaemonOp.PING))
        assertFalse(DaemonOp.isSlowOp(DaemonOp.SET_STOCK_FROZEN_FOR_BROADCAST))
        assertFalse(DaemonOp.isSlowOp(DaemonOp.READ_FILES_BATCH))
        assertFalse(DaemonOp.isSlowOp(DaemonOp.SAMPLE_POWER))
    }

    @Test
    fun registerAndWatchdogPayloadsIncludeTrailingReservedByteForLiveUpgrade() {
        val regPayload = PanelDaemonClient.buildRegisterClientPayload(
            appPackage = "fi.voima.thor",
            stockPackage = "com.odin.dualscreen.assistant",
            replaceStockPreferred = true,
        )
        val regReader = PayloadReader(regPayload)
        assertEquals("fi.voima.thor", regReader.readString())
        assertEquals("com.odin.dualscreen.assistant", regReader.readString())
        assertTrue(regReader.readBool())
        assertFalse(regReader.readBool())
        assertEquals(0, regReader.remaining)

        val updatePayload = PanelDaemonClient.buildUpdateWatchdogStatePayload(replaceStock = false)
        val updateReader = PayloadReader(updatePayload)
        assertFalse(updateReader.readBool())
        assertFalse(updateReader.readBool())
        assertEquals(0, updateReader.remaining)
    }

    @Test
    fun i64AndBatchAndSamplePowerPayloadsRoundTrip() {
        val i64Bytes = PayloadWriter()
            .writeI64(0L)
            .writeI64(-1L)
            .writeI64(0x0102_0304_0506_0708L)
            .writeI64(Long.MIN_VALUE)
            .writeI64(Long.MAX_VALUE)
            .toByteArray()
        val i64Reader = PayloadReader(i64Bytes)
        assertEquals(0L, i64Reader.readI64())
        assertEquals(-1L, i64Reader.readI64())
        assertEquals(0x0102_0304_0506_0708L, i64Reader.readI64())
        assertEquals(Long.MIN_VALUE, i64Reader.readI64())
        assertEquals(Long.MAX_VALUE, i64Reader.readI64())
        assertEquals(0, i64Reader.remaining)

        val batchReq = PanelDaemonClient.buildReadFilesBatchPayload(listOf("/proc/meminfo", "/proc/stat"))
        val batchReqReader = PayloadReader(batchReq)
        assertEquals(2, batchReqReader.readI32())
        assertEquals("/proc/meminfo", batchReqReader.readString())
        assertEquals("/proc/stat", batchReqReader.readString())
        assertEquals(0, batchReqReader.remaining)

        val batchRespBytes = PayloadWriter()
            .writeBool(true).writeString("MemTotal: 1234 kB")
            .writeBool(false).writeString("")
            .toByteArray()
        assertEquals(listOf("MemTotal: 1234 kB", null), PanelDaemonClient.decodeReadFilesBatchPayload(batchRespBytes, 2))

        val sampleReq = PanelDaemonClient.buildSamplePowerPayload(
            gpuBusyPath = "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
            cpuZonePaths = listOf("/sys/class/thermal/thermal_zone0/temp"),
            gpuZonePaths = emptyList(),
            battZonePaths = listOf("/sys/class/thermal/thermal_zone3/temp"),
            skinZonePaths = listOf("/sys/class/thermal/thermal_zone4/temp"),
            fanDutyPath = "/sys/class/gpio5_pwm2/duty",
            readProcStat = true,
        )
        val sampleReqReader = PayloadReader(sampleReq)
        assertEquals("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage", sampleReqReader.readString())
        assertEquals(1, sampleReqReader.readI32())
        assertEquals("/sys/class/thermal/thermal_zone0/temp", sampleReqReader.readString())
        assertEquals(0, sampleReqReader.readI32())
        assertEquals(1, sampleReqReader.readI32())
        assertEquals("/sys/class/thermal/thermal_zone3/temp", sampleReqReader.readString())
        assertEquals(1, sampleReqReader.readI32())
        assertEquals("/sys/class/thermal/thermal_zone4/temp", sampleReqReader.readString())
        assertEquals("/sys/class/gpio5_pwm2/duty", sampleReqReader.readString())
        assertTrue(sampleReqReader.readBool())
        assertEquals(0, sampleReqReader.remaining)

        val sampleResp = PayloadWriter()
            .writeI32(43)
            .writeI32(55)
            .writeI32(Int.MIN_VALUE)
            .writeI32(35200)
            .writeI32(Int.MIN_VALUE)
            .writeI32(25000)
            .writeI32(2)
            .writeI32(0).writeI64(100L).writeI64(400L)
            .writeI32(7).writeI64(300L).writeI64(600L)
            .toByteArray()
        val decoded = PanelDaemonClient.decodeSamplePowerPayload(sampleResp)
        assertEquals(43, decoded.gpuBusy)
        assertEquals(55, decoded.cpuC)
        assertEquals(null, decoded.gpuC)
        assertEquals(35.2, decoded.batteryC!!, 1e-6)
        assertEquals(null, decoded.skinC)
        assertEquals(25000, decoded.fanDuty)
        assertEquals(
            listOf(NativeCoreStat(0, 100L, 400L), NativeCoreStat(7, 300L, 600L)),
            decoded.cores,
        )
    }
}
