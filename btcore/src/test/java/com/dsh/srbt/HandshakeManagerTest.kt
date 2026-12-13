package com.dsh.srbt

import com.dsh.srbt.link.FrameCodec
import com.dsh.srbt.link.LinkChannel
import com.dsh.srbt.link.LinkStream
import com.dsh.srbt.link.PeerSecurity
import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.Hello
import com.dsh.srbt.model.MessageType
import com.dsh.srbt.model.Messages
import com.dsh.srbt.model.TransferAcceptPolicy
import com.dsh.srbt.security.HandshakeIdentity
import com.dsh.srbt.security.HandshakeManager
import com.dsh.srbt.security.HandshakeOutcome
import com.dsh.srbt.security.PeerAuth
import com.dsh.srbt.security.PeerRegistry
import com.dsh.srbt.security.PeerStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.security.KeyPair
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * 握手状态机的 JVM 测试：新↔新、旧版回退、部分身份字段、撤销信任。
 * 用管道模拟字节流，不涉及 Android 蓝牙栈。
 */
class HandshakeManagerTest {
    private class FakeIdentity(
        override val deviceId: String,
        override val displayName: String = "Test Phone",
        override val model: String = "Test Model",
        val keyPair: KeyPair = PeerAuth.generateKeyPair(),
    ) : HandshakeIdentity {
        override val publicKey: String = PeerAuth.encodePublicKey(keyPair.public)
        override fun sign(data: ByteArray): String = PeerAuth.sign(keyPair.private, data)
    }

    private class MemoryStore : PeerStore {
        private var value: String? = null
        override fun read(): String? = value
        override fun write(value: String) {
            this.value = value
        }
    }

    private class Endpoint : LinkStream {
        val inbox = PipedInputStream(1 shl 16)
        private val outbox = PipedOutputStream()

        override val input: InputStream get() = inbox
        override val output: OutputStream get() = outbox
        override val remoteAddress: String = "00:11:22:33:44:55"

        override fun close() {
            runCatching { outbox.close() }
            runCatching { inbox.close() }
        }

        fun wireTo(other: Endpoint) {
            outbox.connect(other.inbox)
        }
    }

    private fun registry(): PeerRegistry = PeerRegistry(MemoryStore())

    private fun pool(): ExecutorService = Executors.newFixedThreadPool(2)

    private fun await(future: Future<HandshakeOutcome>): HandshakeOutcome =
        try {
            future.get(15, TimeUnit.SECONDS)
        } catch (error: ExecutionException) {
            throw AssertionError("handshake threw instead of returning an outcome", error.cause)
        }

    private fun newPair(): Triple<FakeIdentity, FakeIdentity, Pair<Endpoint, Endpoint>> {
        val a = FakeIdentity("device-a", "Phone")
        val b = FakeIdentity("device-b", "Watch")
        val left = Endpoint()
        val right = Endpoint()
        left.wireTo(right)
        right.wireTo(left)
        return Triple(a, b, left to right)
    }

    @Test
    fun newPeersEstablishEncryptedUnverifiedSession() {
        val (a, b, endpoints) = newPair()
        val left = endpoints.first
        val right = endpoints.second
        val pool = pool()
        try {
            val dialerFuture = pool.submit<HandshakeOutcome> {
                HandshakeManager(a, registry(), info = {}).handshake(left, LinkChannel.BLE_L2CAP_SECURE, dialer = true)
            }
            val responderFuture = pool.submit<HandshakeOutcome> {
                HandshakeManager(b, registry(), info = {}).handshake(right, LinkChannel.BLE_L2CAP_SECURE, dialer = false)
            }
            val dialerOutcome = await(dialerFuture) as HandshakeOutcome.Open
            val responderOutcome = await(responderFuture) as HandshakeOutcome.Open

            assertEquals(PeerSecurity.UNVERIFIED, dialerOutcome.connection.security)
            assertEquals(PeerSecurity.UNVERIFIED, responderOutcome.connection.security)
            assertTrue(dialerOutcome.connection.encrypted)
            assertTrue(responderOutcome.connection.encrypted)
            assertEquals(dialerOutcome.connection.sessionId, responderOutcome.connection.sessionId)
            assertEquals("device-b", dialerOutcome.connection.peer.deviceId)
            assertEquals("device-a", responderOutcome.connection.peer.deviceId)
            assertFalse(TransferAcceptPolicy.canAutoAccept(dialerOutcome.connection.trusted, true, true))
        } finally {
            pool.shutdownNow()
            left.close()
            right.close()
        }
    }

    @Test
    fun alreadyTrustedPeersBecomeAuthenticated() {
        val (a, b, endpoints) = newPair()
        val left = endpoints.first
        val right = endpoints.second
        val dialerPeers = registry()
        dialerPeers.evaluate(b.deviceId, b.publicKey, "Watch")
        assertTrue(dialerPeers.trust(b.deviceId))
        val responderPeers = registry()
        responderPeers.evaluate(a.deviceId, a.publicKey, "Phone")
        assertTrue(responderPeers.trust(a.deviceId))

        val pool = pool()
        try {
            val dialerFuture = pool.submit<HandshakeOutcome> {
                HandshakeManager(a, dialerPeers).handshake(left, LinkChannel.RFCOMM_SECURE, dialer = true)
            }
            val responderFuture = pool.submit<HandshakeOutcome> {
                HandshakeManager(b, responderPeers).handshake(right, LinkChannel.RFCOMM_SECURE, dialer = false)
            }
            val dialerOutcome = await(dialerFuture) as HandshakeOutcome.Open
            val responderOutcome = await(responderFuture) as HandshakeOutcome.Open

            assertEquals(PeerSecurity.AUTHENTICATED, dialerOutcome.connection.security)
            assertEquals(PeerSecurity.AUTHENTICATED, responderOutcome.connection.security)
            assertTrue(dialerOutcome.connection.trusted)
            assertTrue(TransferAcceptPolicy.canAutoAccept(dialerOutcome.connection.trusted, true, false))
        } finally {
            pool.shutdownNow()
            left.close()
            right.close()
        }
    }

    @Test
    fun revokedPeerIsRejectedBeforeSecureSession() {
        val (a, b, endpoints) = newPair()
        val left = endpoints.first
        val right = endpoints.second
        val dialerPeers = registry()
        dialerPeers.evaluate(b.deviceId, b.publicKey, "Watch")
        assertTrue(dialerPeers.trust(b.deviceId))
        assertTrue(dialerPeers.revoke(b.deviceId))

        val pool = pool()
        try {
            val dialerFuture = pool.submit<HandshakeOutcome> {
                HandshakeManager(a, dialerPeers).handshake(left, LinkChannel.BLE_GATT, dialer = true)
            }
            val responderFuture = pool.submit<HandshakeOutcome> {
                HandshakeManager(b, registry()).handshake(right, LinkChannel.BLE_GATT, dialer = false)
            }
            val rejected = await(dialerFuture) as HandshakeOutcome.Rejected
            assertTrue(rejected.reportToUser)
            assertEquals("设备已被撤销信任", rejected.reason)
            assertTrue(await(responderFuture) is HandshakeOutcome.Rejected)
        } finally {
            // 撤销发生在对端写 ACK 之后：关闭管道解除对端阻塞。
            left.close()
            right.close()
            pool.shutdownNow()
        }
    }

    @Test
    fun legacyResponderFallsBackToPlaintext() {
        val (a, _, endpoints) = newPair()
        val left = endpoints.first
        val right = endpoints.second
        val pool = pool()
        try {
            val dialerFuture = pool.submit<HandshakeOutcome> {
                HandshakeManager(a, registry()).handshake(left, LinkChannel.RFCOMM_SPP, dialer = true)
            }
            val legacy = pool.submit {
                // 9.2.0 应答端：只回 HELLO_ACK，不带任何身份字段。
                val hello = Messages.parseHello(FrameCodec.read(right.input).payload)
                val ack = hello.copy(
                    role = BtConstants.ROLE_RESPONDER,
                    deviceId = "legacy-watch",
                    name = "Legacy Watch",
                    identityKey = null,
                    authNonce = null,
                    authSig = null,
                )
                FrameCodec.write(right.output, MessageType.HELLO_ACK, Messages.encodeHello(ack))
            }
            val outcome = await(dialerFuture) as HandshakeOutcome.Open
            legacy.get(15, TimeUnit.SECONDS)

            assertEquals(PeerSecurity.LEGACY, outcome.connection.security)
            assertFalse(outcome.connection.encrypted)
            assertFalse(outcome.connection.trusted)
            assertNull(outcome.connection.sessionId)
            assertFalse(TransferAcceptPolicy.canAutoResumeSend(outcome.connection.encrypted))
        } finally {
            pool.shutdownNow()
            left.close()
            right.close()
        }
    }

    @Test
    fun partialIdentityFieldsAreRejected() {
        val (a, b, endpoints) = newPair()
        val left = endpoints.first
        val right = endpoints.second
        val pool = pool()
        try {
            val dialerFuture = pool.submit<HandshakeOutcome> {
                HandshakeManager(a, registry()).handshake(left, LinkChannel.BLE_GATT, dialer = true)
            }
            val partial = pool.submit {
                val hello = Messages.parseHello(FrameCodec.read(right.input).payload)
                // 只有公钥、没有 nonce/签名：既不是旧版也不是完整握手。
                val ack = hello.copy(
                    role = BtConstants.ROLE_RESPONDER,
                    deviceId = "partial-device",
                    identityKey = b.publicKey,
                    authNonce = null,
                    authSig = null,
                )
                FrameCodec.write(right.output, MessageType.HELLO_ACK, Messages.encodeHello(ack))
            }
            val rejected = await(dialerFuture) as HandshakeOutcome.Rejected
            assertTrue(rejected.reportToUser)
            assertEquals("设备身份字段不完整", rejected.reason)
            partial.get(15, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
            left.close()
            right.close()
        }
    }

    @Test
    fun legacyDialerIsAcceptedAsPlaintextByNewResponder() {
        val (_, b, endpoints) = newPair()
        val left = endpoints.first
        val right = endpoints.second
        val pool = pool()
        try {
            val responderFuture = pool.submit<HandshakeOutcome> {
                HandshakeManager(b, registry()).handshake(right, LinkChannel.RFCOMM_INSECURE, dialer = false)
            }
            val legacy = pool.submit {
                val hello = Hello(
                    protocol = BtConstants.PROTOCOL_VERSION,
                    deviceId = "legacy-phone",
                    name = "Legacy Phone",
                    model = "Old",
                    app = "SummerRead",
                    role = BtConstants.ROLE_DIALER,
                )
                FrameCodec.write(left.output, MessageType.HELLO, Messages.encodeHello(hello))
                val ack = Messages.parseHello(FrameCodec.read(left.input).payload)
                assertNull(ack.identityKey)
                assertNull(ack.authNonce)
                assertNull(ack.authSig)
            }
            val outcome = await(responderFuture) as HandshakeOutcome.Open
            legacy.get(15, TimeUnit.SECONDS)

            assertEquals(PeerSecurity.LEGACY, outcome.connection.security)
            assertFalse(outcome.connection.encrypted)
            assertEquals("legacy-phone", outcome.connection.peer.deviceId)
        } finally {
            pool.shutdownNow()
            left.close()
            right.close()
        }
    }
}
