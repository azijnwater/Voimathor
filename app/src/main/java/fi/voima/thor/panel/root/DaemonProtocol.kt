package fi.voima.thor.panel.root

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Pure Kotlin binary wire protocol shared with `voima_panel_daemon.cpp`.
 *
 * All integers are little-endian:
 * - Request header (12 bytes): `u32 op`, `u32 reqId`, `u32 payloadLen` (<= 256 KiB).
 * - Response header (12 bytes): `u32 reqId`, `i32 status`, `u32 payloadLen` (<= 256 KiB).
 */
object DaemonProtocol {
    val SOCKET_NAME: String get() = if (fi.voima.thor.core.Thor.isLineageThor) {
        "thor_os_voima_helper_v1"
    } else {
        "voima_panel_helper_v1"
    }
    const val PROTOCOL_VERSION: Int = 1
    const val HEADER_SIZE: Int = 12
    const val MAX_PAYLOAD_BYTES: Int = 256 * 1024
}

object DaemonOp {
    const val PING: Int = 1
    const val REGISTER_CLIENT: Int = 2
    const val UPDATE_WATCHDOG_STATE: Int = 3
    const val SET_DEVICE_INTERACTIVE: Int = 4
    const val READ_FILE: Int = 5
    const val GET_SYSTEM_PROP: Int = 6
    const val SET_SYSTEM_PROP: Int = 7
    const val PUT_SYSTEM_SETTING: Int = 8
    const val SET_STOCK_SUPPRESSION_ACTIVE: Int = 9
    const val IS_STOCK_ASSISTANT_ACTIVE: Int = 10
    const val SUPPRESS_STOCK_ASSISTANT: Int = 11
    const val SET_STOCK_FROZEN_FOR_BROADCAST: Int = 12
    const val FORCE_STOP_PACKAGE: Int = 13
    const val LOCK_SCREEN: Int = 14
    const val GET_SF_FLIPS: Int = 15
    const val GET_DIAGNOSTICS: Int = 16
    const val SHUTDOWN: Int = 17
    const val RESUME_STOCK_ASSISTANT: Int = 18
    const val READ_FILES_BATCH: Int = 19
    const val SAMPLE_POWER: Int = 20

    /** Our input method and the player's. After the reply the connection carries [KeyboardRecord]s until it ends. */
    const val OPEN_KEYBOARD: Int = 21

    const val IS_AYN_BUTTON_DOWN: Int = 22

    fun isValid(op: Int): Boolean = op in PING..IS_AYN_BUTTON_DOWN
}

/** What the open keyboard sends: a type and two signed 16-bit values. `voima_panel_keyboard.h` reads them. */
object KeyboardRecord {
    const val SIZE: Int = 5
    const val KEY: Int = 1
    const val MOVE: Int = 2
    const val BUTTON: Int = 3
    const val WHEEL: Int = 4
    const val RELEASE_ALL: Int = 5

    /** The app put the player's input method back itself. Without it the daemon does when the connection ends. */
    const val CLOSED: Int = 6

    /** Touch mode's finger is at x, y, each 0 to [TOUCH_MAX] over the upright screen. */
    const val TOUCH: Int = 7
    const val TOUCH_UP: Int = 8

    /**
     * 1 makes the virtual touchscreen, 0 removes it. It was 9 while the touchscreen had a name of its own, with which touches land in the
     * wrong place. A daemon from then can outlive an app update; it doesn't know 10, so it makes none.
     */
    const val TOUCH_SCREEN: Int = 10
    const val TOUCH_MAX: Int = 32767

    fun encode(into: ByteArray, at: Int, type: Int, a: Int = 0, b: Int = 0) {
        into[at] = type.toByte()
        into[at + 1] = a.toByte()
        into[at + 2] = (a shr 8).toByte()
        into[at + 3] = b.toByte()
        into[at + 4] = (b shr 8).toByte()
    }
}

object DaemonStatus {
    const val OK: Int = 0
    const val ERR_BAD_REQUEST: Int = -1
    const val ERR_FORBIDDEN: Int = -2
    const val ERR_UNKNOWN_OP: Int = -3
    const val ERR_IO: Int = -4
    const val ERR_INTERNAL: Int = -5
}

data class DaemonRequest(
    val op: Int,
    val reqId: Int,
    val payload: ByteArray = ByteArray(0),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DaemonRequest) return false
        return op == other.op && reqId == other.reqId && payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = op
        result = 31 * result + reqId
        result = 31 * result + payload.contentHashCode()
        return result
    }
}

data class DaemonResponse(
    val reqId: Int,
    val status: Int,
    val payload: ByteArray = ByteArray(0),
) {
    val isOk: Boolean get() = status == DaemonStatus.OK

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DaemonResponse) return false
        return reqId == other.reqId && status == other.status && payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = reqId
        result = 31 * result + status
        result = 31 * result + payload.contentHashCode()
        return result
    }
}

data class DaemonDiagnostics(
    val pid: Int,
    val stockPid: Int,
    val suppressionActive: Boolean,
    val interactive: Boolean,
    /** Null from a daemon of an older version. */
    val stockReturns: StockReturns? = null,
)

/** How often the stock panel came back since the daemon started, and [secondsAgo] and how the last time was. */
data class StockReturns(val count: Int, val secondsAgo: Int, val last: StockReturn?)

/** The daemon's own numbers, from 1. */
enum class StockReturn(val text: String) {
    NEW_PROCESS("a new process: Android, an update or another app started it"),
    RUNS_AGAIN("the same process, woken by something else"),
    NO_PROCESS("its process was gone"),
    SERVICE_STARTED("its service was started, seen after a wake or unlock"),
}

data class NativeCoreStat(
    val cpuId: Int,
    val busyJiffies: Long,
    val totalJiffies: Long,
)

data class NativePowerSample(
    val gpuBusy: Int?,
    val cpuC: Int?,
    val gpuC: Int?,
    val battMilliC: Int?,
    val skinMilliC: Int?,
    val fanDuty: Int?,
    val cores: List<NativeCoreStat>,
) {
    val batteryC: Double? get() = battMilliC?.let { it / 1000.0 }
    val skinC: Double? get() = skinMilliC?.let { it / 1000.0 }
}

class PayloadWriter {
    private val out = ByteArrayOutputStream()

    fun writeU8(value: Int): PayloadWriter {
        out.write(value and 0xFF)
        return this
    }

    fun writeBool(value: Boolean): PayloadWriter = writeU8(if (value) 1 else 0)

    fun writeI32(value: Int): PayloadWriter {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
        return this
    }

    fun writeI64(value: Long): PayloadWriter {
        for (shift in 0 until 64 step 8) {
            out.write(((value ushr shift) and 0xFFL).toInt())
        }
        return this
    }

    fun writeString(value: String): PayloadWriter {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeI32(bytes.size)
        out.write(bytes)
        return this
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

class PayloadReader(private val data: ByteArray) {
    private var pos: Int = 0

    val remaining: Int get() = data.size - pos

    fun readU8(): Int {
        if (pos + 1 > data.size) throw EOFException("Truncated u8 at offset $pos")
        return data[pos++].toInt() and 0xFF
    }

    fun readBool(): Boolean = readU8() != 0

    fun readI32(): Int {
        if (pos + 4 > data.size) throw EOFException("Truncated i32 at offset $pos")
        val v = (data[pos].toInt() and 0xFF) or
            ((data[pos + 1].toInt() and 0xFF) shl 8) or
            ((data[pos + 2].toInt() and 0xFF) shl 16) or
            ((data[pos + 3].toInt() and 0xFF) shl 24)
        pos += 4
        return v
    }

    fun readI64(): Long {
        if (pos + 8 > data.size) throw EOFException("Truncated i64 at offset $pos")
        var v = 0L
        for (i in 0 until 8) {
            v = v or ((data[pos + i].toLong() and 0xFFL) shl (i * 8))
        }
        pos += 8
        return v
    }

    fun readString(): String {
        val len = readI32()
        if (len < 0 || pos + len > data.size) {
            throw IOException("Invalid string length $len at offset $pos (size=${data.size})")
        }
        val str = String(data, pos, len, Charsets.UTF_8)
        pos += len
        return str
    }
}

object DaemonCodec {
    fun encodeRequest(request: DaemonRequest): ByteArray {
        require(request.payload.size <= DaemonProtocol.MAX_PAYLOAD_BYTES) {
            "Request payload exceeds ${DaemonProtocol.MAX_PAYLOAD_BYTES} bytes: ${request.payload.size}"
        }
        val buf = ByteArray(DaemonProtocol.HEADER_SIZE + request.payload.size)
        putI32Le(buf, 0, request.op)
        putI32Le(buf, 4, request.reqId)
        putI32Le(buf, 8, request.payload.size)
        request.payload.copyInto(buf, destinationOffset = DaemonProtocol.HEADER_SIZE)
        return buf
    }

    fun encodeResponse(response: DaemonResponse): ByteArray {
        require(response.payload.size <= DaemonProtocol.MAX_PAYLOAD_BYTES) {
            "Response payload exceeds ${DaemonProtocol.MAX_PAYLOAD_BYTES} bytes: ${response.payload.size}"
        }
        val buf = ByteArray(DaemonProtocol.HEADER_SIZE + response.payload.size)
        putI32Le(buf, 0, response.reqId)
        putI32Le(buf, 4, response.status)
        putI32Le(buf, 8, response.payload.size)
        response.payload.copyInto(buf, destinationOffset = DaemonProtocol.HEADER_SIZE)
        return buf
    }

    fun writeRequest(output: OutputStream, request: DaemonRequest) {
        output.write(encodeRequest(request))
        output.flush()
    }

    fun readRequest(input: InputStream): DaemonRequest {
        val header = readExact(input, DaemonProtocol.HEADER_SIZE)
        val op = getI32Le(header, 0)
        val reqId = getI32Le(header, 4)
        val payloadLen = getI32Le(header, 8)
        if (payloadLen < 0 || payloadLen > DaemonProtocol.MAX_PAYLOAD_BYTES) {
            throw IOException("Invalid request payload length: $payloadLen")
        }
        val payload = if (payloadLen == 0) ByteArray(0) else readExact(input, payloadLen)
        return DaemonRequest(op = op, reqId = reqId, payload = payload)
    }

    fun readResponse(input: InputStream): DaemonResponse {
        val header = readExact(input, DaemonProtocol.HEADER_SIZE)
        val reqId = getI32Le(header, 0)
        val status = getI32Le(header, 4)
        val payloadLen = getI32Le(header, 8)
        if (payloadLen < 0 || payloadLen > DaemonProtocol.MAX_PAYLOAD_BYTES) {
            throw IOException("Invalid response payload length: $payloadLen")
        }
        val payload = if (payloadLen == 0) ByteArray(0) else readExact(input, payloadLen)
        return DaemonResponse(reqId = reqId, status = status, payload = payload)
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = input.read(buf, offset, count - offset)
            if (n < 0) throw EOFException("Unexpected EOF after $offset of $count bytes")
            offset += n
        }
        return buf
    }

    private fun putI32Le(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun getI32Le(buf: ByteArray, offset: Int): Int {
        return (buf[offset].toInt() and 0xFF) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8) or
            ((buf[offset + 2].toInt() and 0xFF) shl 16) or
            ((buf[offset + 3].toInt() and 0xFF) shl 24)
    }
}
