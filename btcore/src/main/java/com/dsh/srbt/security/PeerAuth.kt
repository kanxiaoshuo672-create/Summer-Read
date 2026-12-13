package com.dsh.srbt.security

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * 设备身份认证的最小核心。
 *
 * 这里只证明“对端持有它声明的长期私钥”，不提供保密性；文件帧的 AES-GCM
 * 会话加密是后续独立步骤。设备 ID 仍只是索引，不能当作秘密凭证。
 *
 * 签名使用 EC P-256 + SHA-256；每次连接生成新的 32 字节 nonce，签名覆盖角色、
 * 设备 ID 和双方 nonce，避免把旧握手消息直接照搬。
 */
internal object PeerAuth {
    const val VERSION = 1
    const val NONCE_BYTES = 32
    const val MAX_PUBLIC_KEY_CHARS = 512
    const val MAX_SIGNATURE_CHARS = 1024

    private val random = SecureRandom()

    fun newNonce(): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(NONCE_BYTES).also(random::nextBytes))

    fun generateKeyPair(): KeyPair {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"), random)
        return generator.generateKeyPair()
    }

    fun encodePublicKey(key: PublicKey): String =
        Base64.getEncoder().encodeToString(key.encoded)

    fun decodePublicKey(encoded: String): PublicKey? {
        if (encoded.length > MAX_PUBLIC_KEY_CHARS) return null
        return try {
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(encoded)))
        } catch (_: Exception) {
            null
        }
    }

    fun sign(privateKey: PrivateKey, data: ByteArray): String {
        val signature = Signature.getInstance("SHA256withECDSA")
        signature.initSign(privateKey)
        signature.update(data)
        return Base64.getEncoder().encodeToString(signature.sign())
    }

    fun verify(publicKeyEncoded: String, data: ByteArray, signatureEncoded: String): Boolean {
        if (signatureEncoded.length > MAX_SIGNATURE_CHARS) return false
        return try {
            val key = decodePublicKey(publicKeyEncoded) ?: return false
            val signature = Signature.getInstance("SHA256withECDSA")
            signature.initVerify(key)
            signature.update(data)
            signature.verify(Base64.getDecoder().decode(signatureEncoded))
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 握手签名的规范化字节串。使用长度前缀而不是字符串拼接，设备名/id 中的
     * 分隔符不能改变字段边界。
     */
    fun transcript(
        role: String,
        deviceId: String,
        nonce: String,
        peerDeviceId: String? = null,
        peerNonce: String? = null,
    ): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(VERSION)
            writeField(out, "SRBT-AUTH")
            writeField(out, role)
            writeField(out, deviceId)
            writeField(out, nonce)
            writeField(out, peerDeviceId.orEmpty())
            writeField(out, peerNonce.orEmpty())
        }
        return bytes.toByteArray()
    }

    fun validNonce(nonce: String): Boolean =
        nonce.length in 20..64 && nonce.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    private fun writeField(out: DataOutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        out.writeInt(bytes.size)
        out.write(bytes)
    }
}

/** 长期身份密钥的持久化；放在应用私有 prefs，不写日志、不参与备份。 */
internal class PeerIdentityKeys(private val privateKey: PrivateKey, val publicKey: String) {
    fun sign(data: ByteArray): String = PeerAuth.sign(privateKey, data)

    companion object {
        private const val PRIVATE = "authPrivateKey"
        private const val PUBLIC = "authPublicKey"

        fun loadOrCreate(prefs: android.content.SharedPreferences): PeerIdentityKeys {
            val privateRaw = prefs.getString(PRIVATE, null)
            val publicRaw = prefs.getString(PUBLIC, null)
            if (privateRaw != null && publicRaw != null) {
                runCatching {
                    val key = KeyFactory.getInstance("EC")
                        .generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(privateRaw)))
                    return PeerIdentityKeys(key, publicRaw)
                }
            }
            val pair = PeerAuth.generateKeyPair()
            val privateEncoded = Base64.getEncoder().encodeToString(pair.private.encoded)
            val publicEncoded = PeerAuth.encodePublicKey(pair.public)
            prefs.edit().putString(PRIVATE, privateEncoded).putString(PUBLIC, publicEncoded).apply()
            return PeerIdentityKeys(pair.private, publicEncoded)
        }
    }
}
