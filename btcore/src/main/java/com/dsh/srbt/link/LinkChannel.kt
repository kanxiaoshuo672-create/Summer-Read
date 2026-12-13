package com.dsh.srbt.link

import com.dsh.srbt.security.PeerAuth
import com.dsh.srbt.security.SecureHandshake
import java.util.zip.CRC32

/** Coarse connection state shared by the engine and both UIs. */
enum class ConnectionPhase { IDLE, LISTENING, CONNECTING, HANDSHAKING, CONNECTED }

/**
 * 通道自身的保护等级，与应用层 AES-GCM 会话相互独立：
 *
 * - L2CAP secure PSM / RFCOMM secure socket 由系统链路层加密（需要配对/绑定）；
 * - GATT 的链路是否加密取决于绑定状态，协议层无法确认，因此标记为“未知”；
 * - insecure L2CAP、SPP、insecure RFCOMM 没有链路加密。
 *
 * 注意：链路加密只保护“这一段物理链路”，不证明对端身份；发送方身份由 [PeerAuth]
 * 与 [SecureHandshake] 证明，两者不能互相替代。
 */
enum class TransportSecurity(val label: String) {
    LINK_ENCRYPTED("链路加密"),
    LINK_UNVERIFIED("链路保护未知"),
    LINK_PLAINTEXT("链路明文"),
}

/**
 * Every physical channel the two apps know how to speak SRBT frames over. A connection is
 * dialed over the channels in the order declared here, and the watch listens on all of them,
 * so a device only has to support one of them for transfer to work.
 */
enum class LinkChannel(val label: String, val short: String, val rank: Int) {
    BLE_L2CAP_SECURE("BLE L2CAP（加密）", "L2CAP+", 0),
    BLE_L2CAP_INSECURE("BLE L2CAP", "L2CAP", 1),
    BLE_GATT("BLE GATT", "GATT", 2),
    RFCOMM_SECURE("经典 RFCOMM（加密）", "RFCOMM+", 3),
    RFCOMM_SPP("经典 SPP", "SPP", 4),
    RFCOMM_INSECURE("经典 RFCOMM", "RFCOMM", 5);

    val ble: Boolean get() = this == BLE_L2CAP_SECURE || this == BLE_L2CAP_INSECURE || this == BLE_GATT
    val classic: Boolean get() = !ble

    /** 链路层保护等级；不代表对端身份，也不代表应用层是否加密。 */
    val transportSecurity: TransportSecurity
        get() = when (this) {
            BLE_L2CAP_SECURE, RFCOMM_SECURE -> TransportSecurity.LINK_ENCRYPTED
            BLE_GATT -> TransportSecurity.LINK_UNVERIFIED
            BLE_L2CAP_INSECURE, RFCOMM_SPP, RFCOMM_INSECURE -> TransportSecurity.LINK_PLAINTEXT
        }
}

object LinkCaps {
    const val L2CAP = 1
    const val GATT = 2
    const val RFCOMM = 4
}

/**
 * The tiny advertisement payload that tells the other end every channel this device listens
 * on. It fits next to the flags AD structure inside a legacy 31-byte advertisement.
 *
 * Layout: version(1) securePsm(2 LE) insecurePsm(2 LE) caps(1). Version 1 (5 bytes) is what
 * 9.1.0 advertised; it is still parsed and means "L2CAP only".
 */
data class Advert(
    val securePsm: Int,
    val insecurePsm: Int,
    val caps: Int,
) {
    val supportsL2cap: Boolean get() = caps and LinkCaps.L2CAP != 0
    val supportsGatt: Boolean get() = caps and LinkCaps.GATT != 0
    val supportsRfcomm: Boolean get() = caps and LinkCaps.RFCOMM != 0

    val hasAnyChannel: Boolean
        get() = supportsL2cap || supportsGatt || supportsRfcomm
}

object AdvertCodec {
    const val VERSION = 2

    fun encode(securePsm: Int, insecurePsm: Int, caps: Int): ByteArray {
        val data = ByteArray(6)
        data[0] = VERSION.toByte()
        putShort(data, 1, securePsm)
        putShort(data, 3, insecurePsm)
        data[5] = (caps and 0xff).toByte()
        return data
    }

    fun decode(data: ByteArray): Advert? {
        if (data.size < 5) return null
        if (data[0].toInt() != 1 && data[0].toInt() != VERSION) return null
        val secure = readShort(data, 1)
        val insecure = readShort(data, 3)
        val caps = if (data.size >= 6) data[5].toInt() and 0xff else LinkCaps.L2CAP
        val advert = Advert(secure, insecure, caps)
        if (!advert.hasAnyChannel) return null
        return advert
    }

    private fun putShort(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value and 0xff).toByte()
        target[offset + 1] = ((value ushr 8) and 0xff).toByte()
    }

    private fun readShort(source: ByteArray, offset: Int): Int =
        (source[offset].toInt() and 0xff) or ((source[offset + 1].toInt() and 0xff) shl 8)
}

/**
 * GATT packets are datagrams, not a byte stream: every write/notification is prefixed with a
 * sequence number and a CRC so a dropped or reordered packet is detected instead of being
 * spliced into the frame stream. A detected gap closes the channel; the file protocol then
 * reconnects and resumes from the last acknowledged offset.
 */
object GattPacket {
    const val HEADER_BYTES = 8

    fun encode(seq: Int, payload: ByteArray, offset: Int, length: Int): ByteArray {
        require(offset >= 0 && length >= 0 && offset + length <= payload.size) { "bad slice" }
        val out = ByteArray(HEADER_BYTES + length)
        FrameCodec.putInt(out, 0, seq)
        val crc = CRC32().apply { update(payload, offset, length) }.value.toInt()
        FrameCodec.putInt(out, 4, crc)
        System.arraycopy(payload, offset, out, HEADER_BYTES, length)
        return out
    }

    fun decode(packet: ByteArray): Decoded? {
        if (packet.size < HEADER_BYTES) return null
        val seq = FrameCodec.getInt(packet, 0)
        val expected = FrameCodec.getInt(packet, 4)
        val length = packet.size - HEADER_BYTES
        val actual = CRC32().apply { update(packet, HEADER_BYTES, length) }.value.toInt()
        if (actual != expected) return null
        val body = ByteArray(length)
        System.arraycopy(packet, HEADER_BYTES, body, 0, length)
        return Decoded(seq, body)
    }

    data class Decoded(val seq: Int, val body: ByteArray)
}
