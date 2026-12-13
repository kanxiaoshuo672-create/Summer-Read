package com.dsh.srbt

import com.dsh.srbt.link.BtProtocolException
import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.MessageType
import com.dsh.srbt.model.Messages
import com.dsh.srbt.model.SecureFinishMessage
import com.dsh.srbt.model.SecureKeyMessage
import com.dsh.srbt.security.PeerAuth
import com.dsh.srbt.security.SecureCrypto
import com.dsh.srbt.security.SecureSession
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException

/**
 * 应用层 AES-GCM 会话的 JVM 测试：只验证密码学行为，不代表真机蓝牙链路验证。
 */
class SecureSessionTest {
    private class SessionPair(val dialer: SecureSession, val responder: SecureSession)

    private fun pair(clientRandom: String = "client-random", serverRandom: String = "server-random"): SessionPair {
        val client = SecureCrypto.generateEphemeral()
        val server = SecureCrypto.generateEphemeral()
        val clientPublic = SecureCrypto.encodePublic(client.public)
        val serverPublic = SecureCrypto.encodePublic(server.public)
        val clientSecret = SecureCrypto.sharedSecret(client.private, server.public)
        val serverSecret = SecureCrypto.sharedSecret(server.private, client.public)
        assertArrayEquals(clientSecret, serverSecret)
        val dialer = SecureCrypto.deriveSession(
            clientSecret, clientRandom, serverRandom, clientPublic, serverPublic,
            "device-a", "device-b", true,
        )
        val responder = SecureCrypto.deriveSession(
            serverSecret, clientRandom, serverRandom, clientPublic, serverPublic,
            "device-a", "device-b", false,
        )
        return SessionPair(dialer, responder)
    }

    private fun capture(session: SecureSession, type: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        session.write(out, type, payload)
        return out.toByteArray()
    }

    @Test
    fun encryptedFrameHidesPlaintextAndRoundTrips() {
        val sessions = pair()
        val plaintext = "summer read secret payload".toByteArray()
        val wire = capture(sessions.dialer, MessageType.HELLO, plaintext)

        assertFalse(String(wire, Charsets.ISO_8859_1).contains("summer read secret payload"))
        val frame = sessions.responder.read(ByteArrayInputStream(wire))
        assertEquals(MessageType.HELLO, frame.type)
        assertArrayEquals(plaintext, frame.payload)
    }

    @Test
    fun samePairAgreesOnSessionIdAndDifferentSessionsDiffer() {
        val first = pair()
        val second = pair(clientRandom = "another-client")

        assertEquals(first.dialer.sessionId, first.responder.sessionId)
        assertEquals(16, first.dialer.sessionId.length)
        assertNotEquals(first.dialer.sessionId, second.dialer.sessionId)
    }

    @Test
    fun tamperedCiphertextIsRejectedBeforeDelivery() {
        val sessions = pair()
        val wire = capture(sessions.dialer, MessageType.CHUNK, "chunk-data".toByteArray())
        wire[wire.size - 1] = (wire.last().toInt() xor 0x01).toByte()

        assertThrows(BtProtocolException::class.java) {
            sessions.responder.read(ByteArrayInputStream(wire))
        }
    }

    @Test
    fun tamperedHeaderIsRejectedByAad() {
        val sessions = pair()
        val wire = capture(sessions.dialer, MessageType.CHUNK, "chunk-data".toByteArray())
        // 帧类型参与 AAD；只改 header 不改正文也必须认证失败。
        wire[5] = (wire[5].toInt() xor 0x01).toByte()

        assertThrows(BtProtocolException::class.java) {
            sessions.responder.read(ByteArrayInputStream(wire))
        }
    }

    @Test
    fun replayedFrameIsRejected() {
        val sessions = pair()
        val first = capture(sessions.dialer, MessageType.PING, "one".toByteArray())
        val second = capture(sessions.dialer, MessageType.PING, "two".toByteArray())

        val stream = ByteArrayInputStream(first + second + first)
        assertEquals("one", String(sessions.responder.read(stream).payload))
        assertEquals("two", String(sessions.responder.read(stream).payload))
        // 第三帧是旧帧重放：序号已前进，nonce 不匹配。
        assertThrows(BtProtocolException::class.java) { sessions.responder.read(stream) }
    }

    @Test
    fun frameFromAnotherSessionIsRejected() {
        val first = pair()
        val second = pair(clientRandom = "other-client")
        val wire = capture(second.dialer, MessageType.PING, "cross-session".toByteArray())

        assertThrows(BtProtocolException::class.java) {
            first.responder.read(ByteArrayInputStream(wire))
        }
    }

    @Test
    fun reversedDirectionCannotDecryptItsOwnFrame() {
        val sessions = pair()
        val wire = capture(sessions.dialer, MessageType.PING, "loopback".toByteArray())

        // 发送用 c2s 密钥、接收用 s2c 密钥，同一端不能解自己的帧。
        assertThrows(BtProtocolException::class.java) {
            sessions.dialer.read(ByteArrayInputStream(wire))
        }
    }

    @Test
    fun truncatedFrameIsRejected() {
        val sessions = pair()
        val wire = capture(sessions.dialer, MessageType.PING, "payload".toByteArray())
        val truncated = wire.copyOf(wire.size - 6)

        assertThrows(EOFException::class.java) {
            sessions.responder.read(ByteArrayInputStream(truncated))
        }
    }

    @Test
    fun oversizedPayloadIsRejectedBeforeEncryption() {
        val sessions = pair()
        val oversized = ByteArray(BtConstants.MAX_FRAME_BYTES + 1)
        assertThrows(IllegalArgumentException::class.java) {
            sessions.dialer.write(ByteArrayOutputStream(), MessageType.CHUNK, oversized)
        }
    }

    @Test
    fun secureHandshakeMessagesValidateShape() {
        val key = Messages.parseSecureKey(
            Messages.encodeSecureKey(
                SecureKeyMessage(
                    publicKey = PeerAuth.encodePublicKey(PeerAuth.generateKeyPair().public),
                    random = PeerAuth.newNonce(),
                    signature = Base64Signature.sample(),
                ),
            ),
        )
        assertEquals(43, key.random.length)

        // 缺字段、非法 nonce、过长签名都必须拒绝，不能"宽松解析"。
        assertThrows(BtProtocolException::class.java) {
            Messages.parseSecureKey("""{"key":"x","random":"bad nonce!","sig":"s"}""".toByteArray())
        }
        assertThrows(BtProtocolException::class.java) {
            Messages.parseSecureKey("""{"random":"${PeerAuth.newNonce()}"}""".toByteArray())
        }
        assertThrows(BtProtocolException::class.java) {
            Messages.parseSecureFinish("""{"mac":"short"}""".toByteArray())
        }
        assertTrue(Messages.parseSecureFinish(Messages.encodeSecureFinish(SecureFinishMessage(Base64Signature.sample()))).mac.isNotEmpty())
    }

    private object Base64Signature {
        fun sample(): String = java.util.Base64.getEncoder().encodeToString(ByteArray(64) { it.toByte() })
    }
}
