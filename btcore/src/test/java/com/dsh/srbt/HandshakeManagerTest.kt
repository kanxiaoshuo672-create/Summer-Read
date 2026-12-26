package com.dsh.srbt

import com.dsh.srbt.link.FrameCodec
import com.dsh.srbt.link.LinkChannel
import com.dsh.srbt.link.PeerSecurity
import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.Hello
import com.dsh.srbt.model.MessageType
import com.dsh.srbt.model.Messages
import com.dsh.srbt.model.TransferAcceptPolicy
import com.dsh.srbt.security.HandshakeManager
import com.dsh.srbt.security.HandshakeOutcome
import com.dsh.srbt.security.PeerAuth
import com.dsh.srbt.security.PeerRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * 握手状态机的 JVM 测试：新↔新、旧版回退、部分身份字段、撤销信任。
 * 用管道模拟字节流，不涉及 Android 蓝牙栈。
 */
class HandshakeManagerTest {
    private fun registry(): PeerRegistry = PeerRegistry(MemoryPeerStore())

    private fun newPair(): Triple<TestIdentity, TestIdentity, Pair<PipedLinkEndpoint, PipedLinkEndpoint>> {
        val a = TestIdentity("device-a", "Phone")
        val b = TestIdentity("device-b", "Watch")
        return Triple(a, b, pipedEndpoints())
    }

    @Test
    fun newPeersEstablishEncryptedUnverifiedSession() {
        val (a, b, endpoints) = newPair()
        val left = endpoints.first
        val right = endpoints.second
        val pool = handshakePool()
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

        val pool = handshakePool()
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

        val pool = handshakePool()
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
        val pool = handshakePool()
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
        val pool = handshakePool()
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
        val pool = handshakePool()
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
