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
        assertFalse(DaemonOp.isValid(0))
        assertFalse(DaemonOp.isValid(19))

        assertTrue(DaemonOp.isSlowOp(DaemonOp.PUT_SYSTEM_SETTING))
        assertTrue(DaemonOp.isSlowOp(DaemonOp.IS_STOCK_ASSISTANT_ACTIVE))
        assertTrue(DaemonOp.isSlowOp(DaemonOp.SUPPRESS_STOCK_ASSISTANT))
        assertTrue(DaemonOp.isSlowOp(DaemonOp.RESUME_STOCK_ASSISTANT))
        assertTrue(DaemonOp.isSlowOp(DaemonOp.FORCE_STOP_PACKAGE))
        assertTrue(DaemonOp.isSlowOp(DaemonOp.LOCK_SCREEN))
        assertFalse(DaemonOp.isSlowOp(DaemonOp.PING))
        assertFalse(DaemonOp.isSlowOp(DaemonOp.SET_STOCK_FROZEN_FOR_BROADCAST))
    }
}
