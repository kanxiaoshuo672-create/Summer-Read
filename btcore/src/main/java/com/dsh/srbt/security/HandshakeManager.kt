package com.dsh.srbt.security

import com.dsh.srbt.link.BtProtocolException
import com.dsh.srbt.link.FrameCodec
import com.dsh.srbt.link.LinkChannel
import com.dsh.srbt.link.LinkDeadline
import com.dsh.srbt.link.LinkStream
import com.dsh.srbt.link.PeerConnection
import com.dsh.srbt.link.PeerSecurity
import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.BtIdentity
import com.dsh.srbt.model.BtPeer
import com.dsh.srbt.model.ConnectionKey
import com.dsh.srbt.model.Hello
import com.dsh.srbt.model.MessageType
import com.dsh.srbt.model.Messages
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 握手阶段需要的最小身份能力。
 *
 * 单独抽成接口是为了让 [HandshakeManager] 能在 JVM 测试里注入假身份，而不必构造
 * 依赖 Android SharedPreferences / Keystore 的 [BtIdentity]。
 */
internal interface HandshakeIdentity {
    val deviceId: String
    val displayName: String
    val model: String
    val publicKey: String
    fun sign(data: ByteArray): String
}

/** 生产实现：把 [BtIdentity] 适配成 [HandshakeIdentity]。 */
internal class BtHandshakeIdentity(private val identity: BtIdentity) : HandshakeIdentity {
    override val deviceId: String get() = identity.deviceId
    override val displayName: String get() = identity.displayName
    override val model: String get() = identity.model
    override val publicKey: String get() = identity.publicKey
    override fun sign(data: ByteArray): String = identity.signAuth(data)
}

/** 握手结果：成功带连接，失败带原因以及是否需要对用户展示。 */
internal sealed class HandshakeOutcome {
    class Open(val connection: PeerConnection) : HandshakeOutcome()

    /**
     * @param reason 协议/安全失败原因，成功连接的旧版对端不会产生这个结果。
     * @param reportToUser 只有主动拨号才算“用户这次操作”，被动接入的失败不覆盖它。
     */
    class Rejected(val reason: String?, val reportToUser: Boolean) : HandshakeOutcome()
}

/**
 * 负责 SRBT 的身份握手与安全会话建立：
 *
 * 1. 交换 `HELLO` / `HELLO_ACK`，校验协议版本、不能连本机、身份字段完整性；
 * 2. 校验对方长期密钥签名；
 * 3. 按可信设备注册表判定 `AUTHENTICATED / UNVERIFIED / LEGACY`；
 * 4. 非 legacy 时完成 [SecureHandshake]，握手后的帧全部加密；
 * 5. 任何异常关闭流并按 [HandshakeOutcome.Rejected] 返回，不回退明文。
 *
 * 这里不做通道选择、连接仲裁或读线程管理，那些属于连接协调层。
 */
internal class HandshakeManager(
    private val identity: HandshakeIdentity,
    private val peers: PeerRegistry,
    private val warn: (String) -> Unit = {},
    private val info: (String) -> Unit = {},
) {
    fun handshake(stream: LinkStream, channel: LinkChannel, dialer: Boolean): HandshakeOutcome {
        val timedOut = AtomicBoolean(false)
        val cancel = LinkDeadline.arm(BtConstants.HANDSHAKE_TIMEOUT_MS, timedOut) {
            runCatching { stream.close() }
        }
        try {
            val dialerNonce = if (dialer) PeerAuth.newNonce() else null
            var localAuthNonce: String? = dialerNonce
            var remoteAuthNonce: String? = null
            val hello = Hello(
                protocol = BtConstants.PROTOCOL_VERSION,
                deviceId = identity.deviceId,
                name = identity.displayName,
                model = identity.model,
                app = "SummerRead",
                role = if (dialer) BtConstants.ROLE_DIALER else BtConstants.ROLE_RESPONDER,
                identityKey = identity.publicKey,
                authNonce = dialerNonce,
                authSig = dialerNonce?.let {
                    identity.sign(PeerAuth.transcript(BtConstants.ROLE_DIALER, identity.deviceId, it))
                },
            )
            val remote: Hello
            if (dialer) {
                FrameCodec.write(stream.output, MessageType.HELLO, Messages.encodeHello(hello))
                val frame = FrameCodec.read(stream.input)
                if (frame.type != MessageType.HELLO_ACK) throw BtProtocolException("expected hello ack")
                remote = Messages.parseHello(frame.payload)
                validateAuthShape(remote)
                remoteAuthNonce = remote.authNonce
                if (hasCompleteAuth(remote)) {
                    val data = PeerAuth.transcript(
                        BtConstants.ROLE_RESPONDER,
                        remote.deviceId,
                        remote.authNonce!!,
                        identity.deviceId,
                        dialerNonce,
                    )
                    if (!PeerAuth.verify(remote.identityKey!!, data, remote.authSig!!)) {
                        throw BtProtocolException("设备身份签名验证失败")
                    }
                }
            } else {
                val frame = FrameCodec.read(stream.input)
                if (frame.type != MessageType.HELLO) throw BtProtocolException("expected hello")
                remote = Messages.parseHello(frame.payload)
                if (remote.protocol != BtConstants.PROTOCOL_VERSION) {
                    throw BtProtocolException("协议版本不一致")
                }
                if (remote.deviceId == identity.deviceId) throw BtProtocolException("不能连接本机")
                validateAuthShape(remote)
                remoteAuthNonce = remote.authNonce
                val ack = if (hasCompleteAuth(remote)) {
                    val data = PeerAuth.transcript(
                        BtConstants.ROLE_DIALER,
                        remote.deviceId,
                        remote.authNonce!!,
                    )
                    if (!PeerAuth.verify(remote.identityKey!!, data, remote.authSig!!)) {
                        throw BtProtocolException("设备身份签名验证失败")
                    }
                    val serverNonce = PeerAuth.newNonce()
                    localAuthNonce = serverNonce
                    hello.copy(
                        role = BtConstants.ROLE_RESPONDER,
                        authNonce = serverNonce,
                        authSig = identity.sign(
                            PeerAuth.transcript(
                                BtConstants.ROLE_RESPONDER,
                                identity.deviceId,
                                serverNonce,
                                remote.deviceId,
                                remote.authNonce,
                            ),
                        ),
                    )
                } else {
                    // 旧版对端不发送身份字段；ACK 也不携带，双方明确进入 legacy。
                    hello.copy(
                        role = BtConstants.ROLE_RESPONDER,
                        identityKey = null,
                        authNonce = null,
                        authSig = null,
                    )
                }
                FrameCodec.write(stream.output, MessageType.HELLO_ACK, Messages.encodeHello(ack))
            }
            if (remote.protocol != BtConstants.PROTOCOL_VERSION) {
                throw BtProtocolException("协议版本不一致")
            }
            if (remote.deviceId == identity.deviceId) throw BtProtocolException("不能连接本机")
            val peer = BtPeer(
                remote.deviceId,
                remote.name,
                remote.model,
                remote.app,
                stream.remoteAddress,
            )
            val key = if (dialer) {
                ConnectionKey(identity.deviceId, remote.deviceId)
            } else {
                ConnectionKey(remote.deviceId, identity.deviceId)
            }
            // 先按可信设备注册表判定等级：撤销信任、身份换钥在这里就拒绝，
            // 不能先建立会话再拒绝，也不能把未知设备当成可信。
            val security = securityFor(remote)
            val secure = if (security != PeerSecurity.LEGACY) {
                val localNonce = localAuthNonce
                val remoteNonce = remoteAuthNonce
                if (localNonce == null || remoteNonce == null) {
                    throw BtProtocolException("安全会话缺少握手 nonce")
                }
                SecureHandshake.establish(
                    stream = stream,
                    dialer = dialer,
                    localDeviceId = identity.deviceId,
                    localPublicKey = identity.publicKey,
                    sign = { identity.sign(it) },
                    remoteDeviceId = remote.deviceId,
                    remotePublicKey = remote.identityKey!!,
                    localAuthNonce = localNonce,
                    remoteAuthNonce = remoteNonce,
                )
            } else {
                null
            }
            if (security != PeerSecurity.LEGACY && secure == null) {
                throw BtProtocolException("身份认证通过但安全会话未建立")
            }
            if (secure == null) {
                // 旧版对端只能走 legacy 明文；它不会被登记为可信，也不能自动接收。
                warn("legacy plaintext peer ${remote.deviceId} on ${channel.short}: manual accept only")
            } else {
                info(
                    "secure session ${secure.sessionId} with ${remote.deviceId} on ${channel.short} " +
                        "(app=encrypted, link=${channel.transportSecurity.label})",
                )
            }
            return HandshakeOutcome.Open(
                PeerConnection(
                    stream = stream,
                    peer = peer,
                    key = key,
                    dialer = dialer,
                    channel = channel,
                    security = security,
                    secureSession = secure,
                ),
            )
        } catch (error: Exception) {
            warn("handshake failed on $channel: ${error.message}")
            runCatching { stream.close() }
            return HandshakeOutcome.Rejected(
                reason = error.message,
                reportToUser = dialer && error is BtProtocolException,
            )
        } finally {
            cancel()
        }
    }

    private fun hasCompleteAuth(hello: Hello): Boolean =
        hello.identityKey != null && hello.authNonce != null && hello.authSig != null

    private fun validateAuthShape(hello: Hello) {
        val any = hello.identityKey != null || hello.authNonce != null || hello.authSig != null
        if (any && !hasCompleteAuth(hello)) {
            // 不能把“只带一部分身份字段”的包降级成 legacy；这既不是旧版，
            // 也不是完整握手，直接拒绝。
            throw BtProtocolException("设备身份字段不完整")
        }
    }

    private fun securityFor(remote: Hello): PeerSecurity {
        if (!hasCompleteAuth(remote)) return PeerSecurity.LEGACY
        return when (peers.evaluate(remote.deviceId, remote.identityKey!!, remote.name)) {
            PeerTrust.TRUSTED -> PeerSecurity.AUTHENTICATED
            PeerTrust.NEW, PeerTrust.UNVERIFIED -> PeerSecurity.UNVERIFIED
            PeerTrust.REVOKED -> throw BtProtocolException("设备已被撤销信任")
            PeerTrust.IDENTITY_CHANGED -> throw BtProtocolException("设备身份密钥已变化")
        }
    }
}
