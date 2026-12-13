package com.dsh.srbt.security

import com.dsh.srbt.link.BtProtocolException
import com.dsh.srbt.link.Frame
import com.dsh.srbt.link.FrameCodec
import com.dsh.srbt.link.LinkStream
import com.dsh.srbt.link.PeerConnection
import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.MessageType
import com.dsh.srbt.model.Messages
import com.dsh.srbt.model.SecureFinishMessage
import com.dsh.srbt.model.SecureKeyMessage
import java.security.MessageDigest
import java.util.Base64

/**
 * 在身份互验之后建立应用层 AES-GCM 会话。
 *
 * 消息仍是普通 SRBT 帧，只在握手阶段使用；finish 互验成功后由
 * [PeerConnection] 切换到 v2 加密帧。任何密钥、签名或 MAC 失败都会直接断开，
 * 不回退到明文。
 *
 * transcript 绑定顺序：
 *   key:     role|deviceId|localAuthNonce|remoteAuthNonce|ephemeralKey|random
 *   responder 额外绑定 client ephemeralKey/random
 *   finish:  label|clientRandom|serverRandom|clientKey|serverKey|dialerId|responderId
 */
internal object SecureHandshake {
    fun establish(
        stream: LinkStream,
        dialer: Boolean,
        localDeviceId: String,
        localPublicKey: String,
        sign: (ByteArray) -> String,
        remoteDeviceId: String,
        remotePublicKey: String,
        localAuthNonce: String,
        remoteAuthNonce: String,
    ): SecureSession {
        return if (dialer) {
            dialer(
                stream, localDeviceId, localPublicKey, sign,
                remoteDeviceId, remotePublicKey, localAuthNonce, remoteAuthNonce,
            )
        } else {
            responder(
                stream, localDeviceId, localPublicKey, sign,
                remoteDeviceId, remotePublicKey, localAuthNonce, remoteAuthNonce,
            )
        }
    }

    private fun dialer(
        stream: LinkStream,
        localId: String,
        localPublic: String,
        sign: (ByteArray) -> String,
        remoteId: String,
        remotePublic: String,
        localNonce: String,
        remoteNonce: String,
    ): SecureSession {
        val ephemeral = SecureCrypto.generateEphemeral()
        val clientPublic = SecureCrypto.encodePublic(ephemeral.public)
        val clientRandom = SecureCrypto.randomToken()
        val keySignature = sign(
            SecureCrypto.transcript(
                "key",
                BtConstants.ROLE_DIALER,
                localId,
                localNonce,
                remoteNonce,
                clientPublic,
                clientRandom,
            ),
        )
        write(
            stream,
            MessageType.SECURE_KEY,
            Messages.encodeSecureKey(SecureKeyMessage(clientPublic, clientRandom, keySignature)),
        )
        val remoteKey = parseKey(read(stream, MessageType.SECURE_KEY))
        val expected = SecureCrypto.transcript(
            "key",
            BtConstants.ROLE_RESPONDER,
            remoteId,
            remoteNonce,
            localNonce,
            remoteKey.publicKey,
            remoteKey.random,
            clientPublic,
            clientRandom,
        )
        if (!PeerAuth.verify(remotePublic, expected, remoteKey.signature)) {
            throw BtProtocolException("安全会话密钥签名验证失败")
        }
        val peerEphemeral = SecureCrypto.decodePublic(remoteKey.publicKey)
            ?: throw BtProtocolException("对端临时公钥无效")
        val session = SecureCrypto.deriveSession(
            sharedSecret = SecureCrypto.sharedSecret(ephemeral.private, peerEphemeral),
            clientRandom = clientRandom,
            serverRandom = remoteKey.random,
            clientPublic = clientPublic,
            serverPublic = remoteKey.publicKey,
            dialerId = localId,
            responderId = remoteId,
            dialer = true,
        )
        val clientMac = finishMac(
            session.finishKey, "client-finish", clientRandom, remoteKey.random,
            clientPublic, remoteKey.publicKey, localId, remoteId,
        )
        write(stream, MessageType.SECURE_FINISH, Messages.encodeSecureFinish(SecureFinishMessage(clientMac)))
        val remoteFinish = Messages.parseSecureFinish(read(stream, MessageType.SECURE_FINISH).payload)
        val expectedMac = finishMac(
            session.finishKey, "server-finish", clientRandom, remoteKey.random,
            clientPublic, remoteKey.publicKey, localId, remoteId,
        )
        if (!sameMac(remoteFinish.mac, expectedMac)) {
            throw BtProtocolException("安全会话 finish 验证失败")
        }
        return session
    }

    private fun responder(
        stream: LinkStream,
        localId: String,
        localPublic: String,
        sign: (ByteArray) -> String,
        remoteId: String,
        remotePublic: String,
        localNonce: String,
        remoteNonce: String,
    ): SecureSession {
        val remoteKey = parseKey(read(stream, MessageType.SECURE_KEY))
        val expected = SecureCrypto.transcript(
            "key",
            BtConstants.ROLE_DIALER,
            remoteId,
            remoteNonce,
            localNonce,
            remoteKey.publicKey,
            remoteKey.random,
        )
        if (!PeerAuth.verify(remotePublic, expected, remoteKey.signature)) {
            throw BtProtocolException("安全会话密钥签名验证失败")
        }
        val peerEphemeral = SecureCrypto.decodePublic(remoteKey.publicKey)
            ?: throw BtProtocolException("对端临时公钥无效")
        val ephemeral = SecureCrypto.generateEphemeral()
        val serverPublic = SecureCrypto.encodePublic(ephemeral.public)
        val serverRandom = SecureCrypto.randomToken()
        val signature = sign(
            SecureCrypto.transcript(
                "key",
                BtConstants.ROLE_RESPONDER,
                localId,
                localNonce,
                remoteNonce,
                serverPublic,
                serverRandom,
                remoteKey.publicKey,
                remoteKey.random,
            ),
        )
        write(
            stream,
            MessageType.SECURE_KEY,
            Messages.encodeSecureKey(SecureKeyMessage(serverPublic, serverRandom, signature)),
        )
        val session = SecureCrypto.deriveSession(
            sharedSecret = SecureCrypto.sharedSecret(ephemeral.private, peerEphemeral),
            clientRandom = remoteKey.random,
            serverRandom = serverRandom,
            clientPublic = remoteKey.publicKey,
            serverPublic = serverPublic,
            dialerId = remoteId,
            responderId = localId,
            dialer = false,
        )
        val remoteFinish = Messages.parseSecureFinish(read(stream, MessageType.SECURE_FINISH).payload)
        val expectedClientMac = finishMac(
            session.finishKey, "client-finish", remoteKey.random, serverRandom,
            remoteKey.publicKey, serverPublic, remoteId, localId,
        )
        if (!sameMac(remoteFinish.mac, expectedClientMac)) {
            throw BtProtocolException("安全会话 finish 验证失败")
        }
        val serverMac = finishMac(
            session.finishKey, "server-finish", remoteKey.random, serverRandom,
            remoteKey.publicKey, serverPublic, remoteId, localId,
        )
        write(stream, MessageType.SECURE_FINISH, Messages.encodeSecureFinish(SecureFinishMessage(serverMac)))
        return session
    }

    private fun finishMac(
        key: ByteArray,
        label: String,
        clientRandom: String,
        serverRandom: String,
        clientPublic: String,
        serverPublic: String,
        dialerId: String,
        responderId: String,
    ): String = SecureCrypto.finishMac(
        key, label, clientRandom, serverRandom, clientPublic, serverPublic, dialerId, responderId,
    )

    private fun parseKey(frame: Frame): SecureKeyMessage = Messages.parseSecureKey(frame.payload)

    private fun read(stream: LinkStream, expected: Int): Frame {
        val frame = FrameCodec.read(stream.input)
        if (frame.type != expected) throw BtProtocolException("unexpected secure handshake frame")
        return frame
    }

    private fun write(stream: LinkStream, type: Int, payload: ByteArray) {
        FrameCodec.write(stream.output, type, payload)
    }

    private fun sameMac(actual: String, expected: String): Boolean = try {
        MessageDigest.isEqual(
            Base64.getDecoder().decode(actual),
            Base64.getDecoder().decode(expected),
        )
    } catch (_: Exception) {
        false
    }
}
