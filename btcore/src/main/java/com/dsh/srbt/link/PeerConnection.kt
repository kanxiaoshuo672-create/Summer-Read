package com.dsh.srbt.link

import com.dsh.srbt.model.BtPeer
import com.dsh.srbt.model.ConnectionKey
import com.dsh.srbt.model.MessageType
import com.dsh.srbt.model.Messages
import com.dsh.srbt.security.SecureSession
import java.io.EOFException
import java.io.IOException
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

    /** 连接代数或传输尝试标识；由 [ConnectionCoordinator] 在成为活动连接时写入。 */
    @Volatile
    var generation: Int = 0
        private set

    /** 最近一次发送失败的完整上下文；只保留元数据，不保存消息正文。 */
    @Volatile
    var lastSendFailure: SendFailure? = null
        private set

    @Volatile
    private var localClose = false

    @Volatile
    var readFailure: Throwable? = null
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

    internal fun markGeneration(value: Int) {
        generation = value
    }

    fun attemptId(): String = "${channel.short}#$generation"

    private val input: InputStream = stream.input
    private val output: OutputStream = stream.output
    private val closed = AtomicBoolean(false)

    val isOpen: Boolean get() = !closed.get()

    /**
     * 保留原有 Boolean 返回语义，同时在失败时记录异常类型、消息、通道、消息类型、
     * 对端标识和连接是否已关闭。成功路径不分配额外对象。
     */
    fun send(type: Int, payload: ByteArray): Boolean {
        if (closed.get()) {
            // 不要覆盖已经记录的真实读写异常；只有在没有更早原因时才补一个 Closed 标记。
            if (lastSendFailure == null) {
                lastSendFailure = SendFailure(
                    exceptionType = "Closed",
                    message = "连接已关闭",
                    channel = channel.label,
                    messageType = type,
                    peerDeviceId = peer.deviceId,
                    closed = true,
                )
            }
            return false
        }
        return try {
            if (secureSession != null) secureSession.write(output, type, payload)
            else FrameCodec.write(output, type, payload)
            if (lastSendFailure != null) lastSendFailure = null
            true
        } catch (error: Exception) {
            lastSendFailure = SendFailure(
                exceptionType = error.javaClass.name,
                message = error.message ?: "",
                channel = channel.label,
                messageType = type,
                peerDeviceId = peer.deviceId,
                closed = true,
            )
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
                readFailure = throwable
            } finally {
                close()
                onClosed(error)
            }
        }, "srbt-read-${peer.address.takeLast(5)}")
        thread.isDaemon = true
        thread.start()
    }

    /** 按真实异常分类本次关闭，不再把所有原因猜成 disconnected。 */
    internal fun closeInfo(error: Throwable? = readFailure): LinkCloseInfo {
        // Closed 只是“关闭后又被调用 send”的标记，不代表真实发送异常。
        val sendFailure = lastSendFailure?.takeUnless { it.exceptionType == "Closed" }
        val category = when {
            localClose -> LinkCloseCategory.LOCAL_DISCONNECT
            sendFailure != null -> LinkCloseCategory.SEND_ERROR
            error == null -> LinkCloseCategory.PEER_CLOSED
            error is BtProtocolException -> LinkCloseCategory.READ_ERROR
            error is EOFException -> LinkCloseCategory.PEER_CLOSED
            error is IOException && error.message?.startsWith("GATT") == true -> LinkCloseCategory.READ_ERROR
            error is IOException -> LinkCloseCategory.SOCKET_IO
            else -> LinkCloseCategory.UNKNOWN
        }
        return LinkCloseInfo(
            category = category,
            exceptionType = sendFailure?.exceptionType ?: error?.javaClass?.name,
            message = sendFailure?.message ?: error?.message,
            channel = channel.label,
            peerDeviceId = peer.deviceId,
            peerAddress = peer.address,
            generation = generation,
            closedLocally = localClose,
        )
    }

    internal fun closeLocally() {
        localClose = true
        close()
    }

    fun close() {
        if (closed.compareAndSet(false, true)) {
            stream.close()
        }
    }
}
