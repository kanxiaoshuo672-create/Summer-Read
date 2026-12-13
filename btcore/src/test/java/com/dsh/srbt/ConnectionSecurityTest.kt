package com.dsh.srbt

import com.dsh.srbt.link.LinkChannel
import com.dsh.srbt.link.LinkStream
import com.dsh.srbt.link.PeerConnection
import com.dsh.srbt.link.PeerSecurity
import com.dsh.srbt.link.TransportSecurity
import com.dsh.srbt.model.BtPeer
import com.dsh.srbt.model.ConnectionKey
import com.dsh.srbt.model.TransferAcceptPolicy
import com.dsh.srbt.security.SecureSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * 连接级安全策略：通道等级、明文回退与自动接收边界。
 * 这些是纯逻辑断言，不涉及真实蓝牙或 Keystore。
 */
class ConnectionSecurityTest {
    private class StubStream : LinkStream {
        override val input: InputStream = ByteArrayInputStream(ByteArray(0))
        override val output: OutputStream = ByteArrayOutputStream()
        override val remoteAddress: String = "00:11:22:33:44:55"
        override fun close() = Unit
    }

    private val peer = BtPeer("device-b", "Watch", "Watch5", "SummerRead", "00:11:22:33:44:55")
    private val key = ConnectionKey("device-a", "device-b")

    private fun session(): SecureSession = SecureSession(
        sendKey = ByteArray(32),
        receiveKey = ByteArray(32),
        sendNoncePrefix = ByteArray(4),
        receiveNoncePrefix = ByteArray(4),
        finishKey = ByteArray(32),
        sessionId = "0011223344556677",
    )

    private fun connection(
        security: PeerSecurity,
        channel: LinkChannel = LinkChannel.BLE_GATT,
        secureSession: SecureSession? = null,
    ) = PeerConnection(StubStream(), peer, key, true, channel, security, secureSession)

    @Test
    fun channelTransportSecurityIsMappedHonestly() {
        assertEquals(TransportSecurity.LINK_ENCRYPTED, LinkChannel.BLE_L2CAP_SECURE.transportSecurity)
        assertEquals(TransportSecurity.LINK_ENCRYPTED, LinkChannel.RFCOMM_SECURE.transportSecurity)
        assertEquals(TransportSecurity.LINK_UNVERIFIED, LinkChannel.BLE_GATT.transportSecurity)
        assertEquals(TransportSecurity.LINK_PLAINTEXT, LinkChannel.BLE_L2CAP_INSECURE.transportSecurity)
        assertEquals(TransportSecurity.LINK_PLAINTEXT, LinkChannel.RFCOMM_INSECURE.transportSecurity)
        assertEquals(TransportSecurity.LINK_PLAINTEXT, LinkChannel.RFCOMM_SPP.transportSecurity)
    }

    @Test
    fun legacyPlaintextConnectionIsNeverTrustedOrAutoAccepted() {
        val legacy = connection(PeerSecurity.LEGACY)

        assertFalse(legacy.encrypted)
        assertFalse(legacy.trusted)
        assertNull(legacy.sessionId)
        // 即使打开 autoAccept、存在可续传任务，明文会话也不能自动接收。
        assertFalse(TransferAcceptPolicy.canAutoAccept(legacy.trusted, true, true))
        assertFalse(TransferAcceptPolicy.canAutoAccept(legacy.trusted, false, true))
        // 重连后的自动续传同样不能在明文连接上发生。
        assertFalse(TransferAcceptPolicy.canAutoResumeSend(legacy.encrypted))
    }

    @Test
    fun unverifiedEncryptedConnectionNeedsUserConfirmation() {
        val unverified = connection(PeerSecurity.UNVERIFIED, LinkChannel.RFCOMM_SECURE, session())

        assertTrue(unverified.encrypted)
        assertFalse("未确认身份不能自动接收", unverified.trusted)
        assertTrue(TransferAcceptPolicy.canAutoResumeSend(unverified.encrypted))
        assertEquals("0011223344556677", unverified.sessionId)
        assertEquals(TransportSecurity.LINK_ENCRYPTED, unverified.transportSecurity)

        unverified.markTrusted()
        assertEquals(PeerSecurity.AUTHENTICATED, unverified.security)
        assertTrue(unverified.trusted)
        assertTrue(TransferAcceptPolicy.canAutoAccept(unverified.trusted, true, false))
    }

    @Test
    fun legacyConnectionCannotBePromotedByAcceptingAFile() {
        val legacy = connection(PeerSecurity.LEGACY, LinkChannel.BLE_L2CAP_INSECURE)

        legacy.markTrusted()
        assertEquals(PeerSecurity.LEGACY, legacy.security)
        assertFalse(legacy.trusted)
    }

    @Test
    fun securityLabelsDoNotClaimUnprotectedConnectionsAreSafe() {
        assertFalse(PeerSecurity.LEGACY.label.contains("已认证"))
        assertTrue(PeerSecurity.AUTHENTICATED.label.contains("加密"))
        assertTrue(PeerSecurity.UNVERIFIED.label.contains("未确认"))
    }
}
