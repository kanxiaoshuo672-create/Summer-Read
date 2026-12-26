package com.dsh.srbt.link

import com.dsh.srbt.model.BtProtocolException as ProtocolException

import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.BtProtocolVersion
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32

/**
 * 旧包路径兼容别名。实现已移到 model 包，避免协议消息解析依赖链路实现包。
 */
typealias BtProtocolException = ProtocolException

/** One length-prefixed, CRC-protected protocol frame. */
data class Frame(val type: Int, val payload: ByteArray)

/**
 * Framing: magic(4) version(1) type(1) flags(2) length(4) payloadCrc(4) payload(N).
 * All integers are big-endian. A frame is rejected before allocation when its declared
 * length exceeds [BtConstants.MAX_FRAME_BYTES].
 */
object FrameCodec {
    private const val MAGIC = 0x53524254 // "SRBT"
    const val HEADER_BYTES = 16

    fun write(out: OutputStream, type: Int, payload: ByteArray) {
        require(payload.size <= BtConstants.MAX_FRAME_BYTES) { "frame too large" }
        val crc = CRC32().apply { update(payload) }.value.toInt()
        val header = ByteArray(HEADER_BYTES)
        putInt(header, 0, MAGIC)
        header[4] = BtConstants.PROTOCOL_VERSION.toByte()
        header[5] = type.toByte()
        header[6] = 0
        header[7] = 0
        putInt(header, 8, payload.size)
        putInt(header, 12, crc)
        synchronized(out) {
            out.write(header)
            out.write(payload)
            out.flush()
        }
    }

    fun read(input: InputStream): Frame {
        val header = ByteArray(HEADER_BYTES)
        readFully(input, header)
        val magic = getInt(header, 0)
        if (magic != MAGIC) throw BtProtocolException("bad frame magic")
        val version = header[4].toInt() and 0xff
        if (!BtProtocolVersion.isCompatible(version)) {
            throw BtProtocolException("unsupported protocol $version")
        }
        val type = header[5].toInt() and 0xff
        val length = getInt(header, 8)
        if (length < 0 || length > BtConstants.MAX_FRAME_BYTES) {
            throw BtProtocolException("bad frame length $length")
        }
        val expected = getInt(header, 12)
        val payload = ByteArray(length)
        readFully(input, payload)
        val actual = CRC32().apply { update(payload) }.value.toInt()
        if (expected != actual) throw BtProtocolException("frame crc mismatch")
        return Frame(type, payload)
    }

    private fun readFully(input: InputStream, target: ByteArray) {
        var read = 0
        while (read < target.size) {
            val n = input.read(target, read, target.size - read)
            if (n < 0) throw EOFException("frame truncated")
            if (n == 0) continue
            read += n
        }
    }

    internal fun putInt(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value ushr 24).toByte()
        target[offset + 1] = (value ushr 16).toByte()
        target[offset + 2] = (value ushr 8).toByte()
        target[offset + 3] = value.toByte()
    }

    internal fun getInt(source: ByteArray, offset: Int): Int =
        ((source[offset].toInt() and 0xff) shl 24) or
            ((source[offset + 1].toInt() and 0xff) shl 16) or
            ((source[offset + 2].toInt() and 0xff) shl 8) or
            (source[offset + 3].toInt() and 0xff)
}
