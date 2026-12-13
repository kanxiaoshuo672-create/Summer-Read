package com.dsh.srbt.security

import com.dsh.srbt.link.BtProtocolException
import com.dsh.srbt.link.Frame
import com.dsh.srbt.model.BtConstants
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.zip.CRC32
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 应用层安全会话的密码学原语。
 *
 * - 每次连接使用临时 EC P-256 ECDH；
 * - HKDF-SHA256 派生双向 AES-256-GCM 密钥、nonce 前缀和 finish key；
 * - GCM nonce = 4 字节方向前缀 + 8 字节单调序号；
 * - 每个帧的 header（类型/长度）作为 AAD，认证标签失败不交付数据。
 *
 * 这里不持久化任何会话密钥；连接关闭即丢弃。
 */
internal object SecureCrypto {
    const val VERSION = 1
    const val KEY_BYTES = 32
    const val TAG_BITS = 128
    const val NONCE_BYTES = 12

    private val random = SecureRandom()

    fun generateEphemeral(): KeyPair {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"), random)
        return generator.generateKeyPair()
    }

    fun encodePublic(key: PublicKey): String = Base64.getEncoder().encodeToString(key.encoded)

    fun decodePublic(encoded: String): PublicKey? = try {
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(encoded)))
    } catch (_: Exception) {
        null
    }

    fun sharedSecret(privateKey: PrivateKey, peerPublic: PublicKey): ByteArray {
        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(privateKey)
        agreement.doPhase(peerPublic, true)
        return agreement.generateSecret()
    }

    fun randomToken(): String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(ByteArray(32).also(random::nextBytes))

    fun sha256(vararg values: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        for (value in values) digest.update(value)
        return digest.digest()
    }

    fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun hkdf(secret: ByteArray, salt: ByteArray, info: String, length: Int): ByteArray {
        require(length in 1..255 * 32)
        val prk = hmac(if (salt.isEmpty()) ByteArray(32) else salt, secret)
        val output = ByteArrayOutputStream()
        var previous = ByteArray(0)
        var counter = 1
        while (output.size() < length) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(previous)
            mac.update(info.toByteArray(Charsets.UTF_8))
            mac.update(counter.toByte())
            previous = mac.doFinal()
            output.write(previous)
            counter++
        }
        return output.toByteArray().copyOf(length)
    }

    /** 长度前缀 transcript；参与握手的字段不能靠分隔符猜边界。 */
    fun transcript(vararg fields: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(VERSION)
            for (field in fields) {
                val encoded = field.toByteArray(Charsets.UTF_8)
                out.writeInt(encoded.size)
                out.write(encoded)
            }
        }
        return bytes.toByteArray()
    }

    fun deriveSession(
        sharedSecret: ByteArray,
        clientRandom: String,
        serverRandom: String,
        clientPublic: String,
        serverPublic: String,
        dialerId: String,
        responderId: String,
        dialer: Boolean,
    ): SecureSession {
        val salt = sha256(clientRandom.toByteArray(), serverRandom.toByteArray())
        val prk = hmac(salt, sharedSecret)
        val c2s = hkdf(prk, salt, "SRBT c2s", KEY_BYTES)
        val s2c = hkdf(prk, salt, "SRBT s2c", KEY_BYTES)
        val c2sPrefix = hkdf(prk, salt, "SRBT nonce c2s", 4)
        val s2cPrefix = hkdf(prk, salt, "SRBT nonce s2c", 4)
        val finish = hkdf(prk, salt, "SRBT finish", KEY_BYTES)
        val sessionId = hex(sha256(c2s, s2c)).take(16)
        return if (dialer) {
            SecureSession(c2s, s2c, c2sPrefix, s2cPrefix, finish, sessionId)
        } else {
            SecureSession(s2c, c2s, s2cPrefix, c2sPrefix, finish, sessionId)
        }
    }

    private fun hex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            val value = byte.toInt() and 0xff
            out.append(HEX[value ushr 4]).append(HEX[value and 0x0f])
        }
        return out.toString()
    }

    private const val HEX = "0123456789abcdef"

    fun finishMac(
        finishKey: ByteArray,
        label: String,
        clientRandom: String,
        serverRandom: String,
        clientPublic: String,
        serverPublic: String,
        dialerId: String,
        responderId: String,
    ): String {
        val data = transcript(
            label, clientRandom, serverRandom, clientPublic, serverPublic, dialerId, responderId,
        )
        return Base64.getEncoder().encodeToString(hmac(finishKey, data))
    }
}

/**
 * 一条已建立的双向加密会话。发送/接收序号由本对象独占，重放旧帧会因 nonce
 * 不匹配而认证失败。
 */
internal class SecureSession(
    private val sendKey: ByteArray,
    private val receiveKey: ByteArray,
    private val sendNoncePrefix: ByteArray,
    private val receiveNoncePrefix: ByteArray,
    val finishKey: ByteArray,
    val sessionId: String,
) {
    private val sendLock = Any()
    private val receiveLock = Any()
    private var sendSequence = 0L
    private var receiveSequence = 0L

    fun write(output: OutputStream, type: Int, payload: ByteArray) {
        require(payload.size <= BtConstants.MAX_FRAME_BYTES) { "frame too large" }
        synchronized(sendLock) {
            val sequence = sendSequence
            if (sequence == Long.MAX_VALUE) throw BtProtocolException("secure frame sequence exhausted")
            val body = encrypt(type, payload, sequence)
            val header = header(type, body.size, body)
            output.write(header)
            output.write(body)
            output.flush()
            sendSequence = sequence + 1
        }
    }

    fun read(input: InputStream): Frame {
        synchronized(receiveLock) {
            if (receiveSequence == Long.MAX_VALUE) {
                throw BtProtocolException("secure frame sequence exhausted")
            }
            val header = ByteArray(SecureFrameCodec.HEADER_BYTES)
            SecureFrameCodec.readFully(input, header)
            if (SecureFrameCodec.getInt(header, 0) != SecureFrameCodec.MAGIC) {
                throw BtProtocolException("bad secure frame magic")
            }
            if ((header[4].toInt() and 0xff) != SecureFrameCodec.VERSION) {
                throw BtProtocolException("bad secure frame version")
            }
            val type = header[5].toInt() and 0xff
            val length = SecureFrameCodec.getInt(header, 8)
            if (length < SecureCrypto.TAG_BITS / 8 || length > BtConstants.MAX_FRAME_BYTES + 16) {
                throw BtProtocolException("bad secure frame length")
            }
            val body = ByteArray(length)
            SecureFrameCodec.readFully(input, body)
            val expectedCrc = SecureFrameCodec.getInt(header, 12)
            val actualCrc = CRC32().apply { update(body) }.value.toInt()
            if (expectedCrc != actualCrc) throw BtProtocolException("secure frame crc mismatch")
            val plain = decrypt(type, body, header, receiveSequence)
            receiveSequence++
            return Frame(type, plain)
        }
    }

    private fun encrypt(type: Int, payload: ByteArray, sequence: Long): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val nonce = nonce(receive = false, sequence)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(sendKey, "AES"), GCMParameterSpec(SecureCrypto.TAG_BITS, nonce))
        cipher.updateAAD(aad(type, payload.size + 16))
        return cipher.doFinal(payload)
    }

    private fun decrypt(type: Int, body: ByteArray, header: ByteArray, sequence: Long): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val nonce = nonce(receive = true, sequence)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(receiveKey, "AES"), GCMParameterSpec(SecureCrypto.TAG_BITS, nonce))
        // header 的 CRC 字段不参与 AAD；版本/类型/长度变化会让 tag 校验失败。
        cipher.updateAAD(header.copyOfRange(0, 12))
        return try {
            cipher.doFinal(body)
        } catch (_: Exception) {
            throw BtProtocolException("secure frame authentication failed")
        }
    }

    private fun nonce(receive: Boolean, sequence: Long): ByteArray {
        val prefix = if (receive) receiveNoncePrefix else sendNoncePrefix
        val nonce = ByteArray(SecureCrypto.NONCE_BYTES)
        System.arraycopy(prefix, 0, nonce, 0, 4)
        for (index in 0 until 8) {
            nonce[4 + index] = ((sequence ushr ((7 - index) * 8)) and 0xff).toByte()
        }
        return nonce
    }

    private fun aad(type: Int, cipherLength: Int): ByteArray {
        val header = ByteArray(12)
        SecureFrameCodec.putInt(header, 0, SecureFrameCodec.MAGIC)
        header[4] = SecureFrameCodec.VERSION.toByte()
        header[5] = type.toByte()
        header[6] = 0
        header[7] = 0
        SecureFrameCodec.putInt(header, 8, cipherLength)
        return header
    }

    private fun header(type: Int, length: Int, body: ByteArray): ByteArray {
        val header = ByteArray(SecureFrameCodec.HEADER_BYTES)
        SecureFrameCodec.putInt(header, 0, SecureFrameCodec.MAGIC)
        header[4] = SecureFrameCodec.VERSION.toByte()
        header[5] = type.toByte()
        header[6] = 0
        header[7] = 0
        SecureFrameCodec.putInt(header, 8, length)
        SecureFrameCodec.putInt(header, 12, CRC32().apply { update(body) }.value.toInt())
        return header
    }
}

internal object SecureFrameCodec {
    const val MAGIC = 0x53524254 // "SRBT"
    const val VERSION = 2
    const val HEADER_BYTES = 16

    fun readFully(input: InputStream, target: ByteArray) {
        var read = 0
        while (read < target.size) {
            val count = input.read(target, read, target.size - read)
            if (count < 0) throw java.io.EOFException("secure frame truncated")
            if (count == 0) {
                Thread.yield()
                continue
            }
            read += count
        }
    }

    fun putInt(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value ushr 24).toByte()
        target[offset + 1] = (value ushr 16).toByte()
        target[offset + 2] = (value ushr 8).toByte()
        target[offset + 3] = value.toByte()
    }

    fun getInt(source: ByteArray, offset: Int): Int =
        ((source[offset].toInt() and 0xff) shl 24) or
            ((source[offset + 1].toInt() and 0xff) shl 16) or
            ((source[offset + 2].toInt() and 0xff) shl 8) or
            (source[offset + 3].toInt() and 0xff)
}
