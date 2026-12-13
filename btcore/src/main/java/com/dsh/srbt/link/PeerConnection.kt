package com.dsh.srbt.link

import com.dsh.srbt.model.BtPeer
import com.dsh.srbt.model.ConnectionKey
import com.dsh.srbt.model.MessageType
import com.dsh.srbt.model.Messages
import com.dsh.srbt.security.SecureSession
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A completed handshake. Frames are only exchanged after the connection manager has promoted
 * this peer, so both ends resolve simultaneous dials before any file bytes flow.
 *
 * The transport is a [LinkStream], not a socket: the same connection object serves BLE L2CAP,
 * BLE GATT and classic RFCOMM.
 */
enum class PeerSecurity(val label: String) {
    AUTHENTICATED("设备已认证 · 加密"),
    UNVERIFIED("加密会话 · 身份未确认"),
    LEGACY("旧版未加密"),
}

class PeerConnection internal constructor(
    private val stream: LinkStream,
    val peer: BtPeer,
    val key: ConnectionKey,
    val dialer: Boolean,
    val channel: LinkChannel,
    security: PeerSecurity = PeerSecurity.LEGACY,
    private val secureSession: SecureSession? = null,
) {
    @Volatile
    var security: PeerSecurity = security
        private set

    /** 是否已建立应用层 AES-GCM 会话；legacy 连接为 false。 */
    val encrypted: Boolean get() = secureSession != null

    /** 本次握手生成的安全会话标识，只用于日志与排障，不能当作凭证。 */
    val sessionId: String? get() = secureSession?.sessionId

    /** 传输通道自身的保护等级，与应用层加密无关。 */
    val transportSecurity: TransportSecurity get() = channel.transportSecurity

    /** 只有“用户确认过身份且会话已加密”的设备才允许自动接收。 */
    val trusted: Boolean get() = security == PeerSecurity.AUTHENTICATED && encrypted

    internal fun markTrusted() {
        if (security == PeerSecurity.UNVERIFIED && encrypted) security = PeerSecurity.AUTHENTICATED
    }
    private val input: InputStream = stream.input
    private val output: OutputStream = stream.output
    private val closed = AtomicBoolean(false)

    val isOpen: Boolean get() = !closed.get()

    fun send(type: Int, payload: ByteArray): Boolean {
        if (closed.get()) return false
        return try {
            if (secureSession != null) secureSession.write(output, type, payload)
            else FrameCodec.write(output, type, payload)
            true
        } catch (_: Exception) {
            close()
            false
        }
    }

    fun sendBusy(reason: String) {
        send(MessageType.BUSY, Messages.encodeBusy(reason))
    }

    internal fun startReader(onFrame: (Frame) -> Unit, onClosed: (Throwable?) -> Unit) {
        val thread = Thread({
            var error: Throwable? = null
            try {
                while (!closed.get()) {
                    val frame = if (secureSession != null) secureSession.read(input)
                    else FrameCodec.read(input)
                    onFrame(frame)
                }
            } catch (throwable: Throwable) {
                error = throwable
            } finally {
                close()
                onClosed(error)
            }
        }, "srbt-read-${peer.address.takeLast(5)}")
        thread.isDaemon = true
        thread.start()
    }

    fun close() {
        if (closed.compareAndSet(false, true)) {
            stream.close()
        }
    }
}
