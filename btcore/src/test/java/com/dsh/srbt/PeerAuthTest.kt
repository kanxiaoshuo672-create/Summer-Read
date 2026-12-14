package com.dsh.srbt

import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.Hello
import com.dsh.srbt.model.Messages
import com.dsh.srbt.security.PeerAuth
import com.dsh.srbt.security.PeerRegistry
import com.dsh.srbt.security.PeerStore
import com.dsh.srbt.security.PeerTrust
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerAuthTest {
    private val first = PeerAuth.generateKeyPair()
    private val second = PeerAuth.generateKeyPair()

    @Test
    fun signatureBindsRoleDeviceAndNonce() {
        val nonce = PeerAuth.newNonce()
        val data = PeerAuth.transcript(BtConstants.ROLE_DIALER, "device-a", nonce)
        val signature = PeerAuth.sign(first.private, data)
        assertTrue(PeerAuth.verify(PeerAuth.encodePublicKey(first.public), data, signature))

        val otherNonce = PeerAuth.transcript(BtConstants.ROLE_DIALER, "device-a", PeerAuth.newNonce())
        assertFalse(PeerAuth.verify(PeerAuth.encodePublicKey(first.public), otherNonce, signature))
        assertFalse(PeerAuth.verify(PeerAuth.encodePublicKey(second.public), data, signature))
    }

    @Test
    fun tamperedSignatureAndMalformedKeyAreRejected() {
        val data = PeerAuth.transcript(BtConstants.ROLE_RESPONDER, "device-b", PeerAuth.newNonce(), "device-a", "n")
        val signature = PeerAuth.sign(second.private, data)
        val tampered = signature.substring(0, 10) +
            (if (signature[10] == 'A') 'B' else 'A') +
            signature.substring(11)
        assertFalse(PeerAuth.verify(PeerAuth.encodePublicKey(second.public), data, tampered))
        assertFalse(PeerAuth.verify("not-a-key", data, signature))
        assertFalse(PeerAuth.verify(PeerAuth.encodePublicKey(second.public), data, "x".repeat(2048)))
    }

    @Test
    fun nonceIsRandomAndWellFormed() {
        val a = PeerAuth.newNonce()
        val b = PeerAuth.newNonce()
        assertTrue(a != b)
        assertTrue(PeerAuth.validNonce(a))
        assertFalse(PeerAuth.validNonce(""))
        assertFalse(PeerAuth.validNonce("bad nonce with spaces"))
    }

    @Test
    fun helloRoundTripsOptionalAuthAndLegacyStaysNull() {
        val authenticated = Hello(
            protocol = BtConstants.PROTOCOL_VERSION,
            deviceId = "device-a",
            name = "A",
            model = "M",
            app = "SummerRead",
            role = BtConstants.ROLE_DIALER,
            identityKey = PeerAuth.encodePublicKey(first.public),
            authNonce = PeerAuth.newNonce(),
            authSig = "c".repeat(64),
        )
        assertEquals(authenticated, Messages.parseHello(Messages.encodeHello(authenticated)))

        val legacy = authenticated.copy(identityKey = null, authNonce = null, authSig = null)
        val parsed = Messages.parseHello(Messages.encodeHello(legacy))
        assertNull(parsed.identityKey)
        assertNull(parsed.authNonce)
        assertNull(parsed.authSig)
    }
}

class PeerRegistryTest {
    private class MemoryStore : PeerStore {
        var value: String? = null
        override fun read(): String? = value
        override fun write(value: String) {
            this.value = value
        }
    }

    private val store = MemoryStore()
    private val registry = PeerRegistry(store)
    private val keyA = PeerAuth.encodePublicKey(PeerAuth.generateKeyPair().public)
    private val keyB = PeerAuth.encodePublicKey(PeerAuth.generateKeyPair().public)

    @Test
    fun firstUseIsUnverifiedAndManualTrustIsRequired() {
        assertEquals(PeerTrust.NEW, registry.evaluate("device-a", keyA, "A", 100))
        assertEquals(PeerTrust.UNVERIFIED, registry.evaluate("device-a", keyA, "A2", 200))
        assertFalse(registry.isTrusted("device-a"))
        assertTrue(registry.trust("device-a", 300))
        assertEquals(PeerTrust.TRUSTED, registry.evaluate("device-a", keyA, "A2", 400))
        assertTrue(registry.isTrusted("device-a"))
    }

    @Test
    fun keyChangeAndRevocationFailClosed() {
        registry.evaluate("device-a", keyA, "A", 100)
        registry.trust("device-a", 200)
        assertTrue(registry.revoke("device-a", 250))
        assertEquals(PeerTrust.REVOKED, registry.evaluate("device-a", keyA, "A", 300))
        assertFalse(registry.trust("device-a", 350))

        registry.evaluate("device-b", keyA, "B", 500)
        assertEquals(PeerTrust.IDENTITY_CHANGED, registry.evaluate("device-b", keyB, "B", 600))
    }

    @Test
    fun fullRegistryEvictsOldestUnverifiedInsteadOfLockingOutNewPeers() {
        for (index in 0 until 256) {
            assertEquals(PeerTrust.NEW, registry.evaluate("dev-$index", keyA, "P$index", 100L + index))
        }
        assertEquals(PeerTrust.NEW, registry.evaluate("new-device", keyA, "new", 10_000))
        // 最早写入的未确认设备被淘汰；重新出现时应按首次设备处理，而不是卡在
        // IDENTITY_CHANGED 上。
        assertEquals(PeerTrust.NEW, registry.evaluate("dev-0", keyA, "P0", 10_001))
    }

    @Test
    fun corruptRegistryDoesNotTrustAnyone() {
        store.value = "{broken"
        assertFalse(registry.isTrusted("device-a"))
        assertEquals(PeerTrust.NEW, registry.evaluate("device-a", keyA, "A", 100))
        assertFalse(registry.isTrusted("device-a"))
    }
}
