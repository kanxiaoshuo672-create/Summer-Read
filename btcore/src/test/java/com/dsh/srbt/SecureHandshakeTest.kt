package com.dsh.srbt

import com.dsh.srbt.link.BtProtocolException
import com.dsh.srbt.link.FrameCodec
import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.MessageType
import com.dsh.srbt.model.Messages
import com.dsh.srbt.model.SecureFinishMessage
import com.dsh.srbt.model.SecureKeyMessage
import com.dsh.srbt.security.PeerAuth
import com.dsh.srbt.security.SecureCrypto
import com.dsh.srbt.security.SecureHandshake
import com.dsh.srbt.security.SecureSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * 两端安全握手的 JVM 测试。用管道模拟双向字节流，不涉及 Android 蓝牙栈，
 * 因此只证明协议与密码学行为，不能当作真机验证。
 */
class SecureHandshakeTest {
    private fun identities(): Pair<TestIdentity, TestIdentity> =
        TestIdentity("device-a") to TestIdentity("device-b")

    @Test
    fun dialerAndResponderAgreeOnSecureSession() {
        val (a, b) = identities()
        val (left, right) = pipedEndpoints()
        val dialerNonce = PeerAuth.newNonce()
        val responderNonce = PeerAuth.newNonce()
        val pool = handshakePool()
        try {
            val dialerFuture = pool.submit<SecureSession> {
                SecureHandshake.establish(
                    left, true, a.deviceId, a.publicKey, a::sign, b.deviceId, b.publicKey,
                    dialerNonce, responderNonce,
                )
            }
            val responderFuture = pool.submit<SecureSession> {
                SecureHandshake.establish(
                    right, false, b.deviceId, b.publicKey, b::sign, a.deviceId, a.publicKey,
                    responderNonce, dialerNonce,
                )
            }
            val dialer = await(dialerFuture)
            val responder = await(responderFuture)

            assertEquals(dialer.sessionId, responder.sessionId)
            assertEquals(16, dialer.sessionId.length)

            // 握手完成后同一对端点直接说加密帧，双向都要能解密。
            dialer.write(left.output, MessageType.PING, "ping".toByteArray())
            val ping = responder.read(right.input)
            assertEquals(MessageType.PING, ping.type)
            assertEquals("ping", String(ping.payload))

            responder.write(right.output, MessageType.PONG, "pong".toByteArray())
            val pong = dialer.read(left.input)
            assertEquals(MessageType.PONG, pong.type)
            assertEquals("pong", String(pong.payload))
        } finally {
            pool.shutdownNow()
            left.close()
            right.close()
        }
    }

    @Test
    fun wrongIdentityKeyFailsBeforeAnySession() {
        val (a, b) = identities()
        val rogue = TestIdentity("device-rogue")
        val (left, right) = pipedEndpoints()
        val dialerNonce = PeerAuth.newNonce()
        val responderNonce = PeerAuth.newNonce()
        val pool = handshakePool()
        try {
            val dialerFuture = pool.submit<SecureSession> {
                SecureHandshake.establish(
                    left, true, a.deviceId, a.publicKey, a::sign, b.deviceId, b.publicKey,
                    dialerNonce, responderNonce,
                )
            }
            // 应答端拿错公钥验证拨号端签名：必须在建立任何会话密钥之前失败。
            val responderFuture = pool.submit<SecureSession> {
                SecureHandshake.establish(
                    right, false, b.deviceId, b.publicKey, b::sign, a.deviceId, rogue.publicKey,
                    responderNonce, dialerNonce,
                )
            }
            assertTrue(awaitFailure(responderFuture) is BtProtocolException)
            left.close()
            right.close()
            // 拨号端被对端失败/关闭解除阻塞，同样不能拿到会话。
            assertTrue(awaitFailure(dialerFuture) is java.io.IOException)
        } finally {
            pool.shutdownNow()
            left.close()
            right.close()
        }
    }

    @Test
    fun mismatchedFinishMacIsRejected() {
        val (a, b) = identities()
        val left = PipedLinkEndpoint()
        val right = PipedLinkEndpoint()
        left.wireTo(right)
        right.wireTo(left)
        val dialerNonce = PeerAuth.newNonce()
        val responderNonce = PeerAuth.newNonce()
        val pool = handshakePool()
        try {
            // 伪应答端：密钥消息签名正确，但 finish MAC 是随机的。
            val fakeResponder = pool.submit {
                val keyFrame = FrameCodec.read(right.input)
                assertEquals(MessageType.SECURE_KEY, keyFrame.type)
                val clientKey = Messages.parseSecureKey(keyFrame.payload)
                val ephemeral = SecureCrypto.generateEphemeral()
                val serverPublic = SecureCrypto.encodePublic(ephemeral.public)
                val serverRandom = SecureCrypto.randomToken()
                val signature = b.sign(
                    SecureCrypto.transcript(
                        "key",
                        BtConstants.ROLE_RESPONDER,
                        b.deviceId,
                        responderNonce,
                        dialerNonce,
                        serverPublic,
                        serverRandom,
                        clientKey.publicKey,
                        clientKey.random,
                    ),
                )
                FrameCodec.write(
                    right.output,
                    MessageType.SECURE_KEY,
                    Messages.encodeSecureKey(SecureKeyMessage(serverPublic, serverRandom, signature)),
                )
                val finish = FrameCodec.read(right.input)
                assertEquals(MessageType.SECURE_FINISH, finish.type)
                FrameCodec.write(
                    right.output,
                    MessageType.SECURE_FINISH,
                    Messages.encodeSecureFinish(SecureFinishMessage(SecureCrypto.randomToken())),
                )
            }
            val dialerFuture = pool.submit<SecureSession> {
                SecureHandshake.establish(
                    left, true, a.deviceId, a.publicKey, a::sign, b.deviceId, b.publicKey,
                    dialerNonce, responderNonce,
                )
            }
            val failure = awaitFailure(dialerFuture)
            assertTrue(failure is BtProtocolException)
            assertTrue(!failure.message.isNullOrEmpty())
            fakeResponder.get(15, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
            left.close()
            right.close()
        }
    }
}
