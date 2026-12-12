package com.dsh.srbt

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
    AUTHENTICATED("设备已认证"),
    UNVERIFIED("设备身份未确认"),
    LEGACY("旧版未认证"),
}

class PeerConnection internal constructor(
    private val stream: LinkStream,
    val peer: BtPeer,
    val key: ConnectionKey,
    val dialer: Boolean,
    val channel: LinkChannel,
    security: PeerSecurity = PeerSecurity.LEGACY,
) {
    @Volatile
    var security: PeerSecurity = security
        private set

    /** 只有用户确认过身份的设备才允许自动接收。 */
    val trusted: Boolean get() = security == PeerSecurity.AUTHENTICATED

    internal fun markTrusted() {
        if (security == PeerSecurity.UNVERIFIED) security = PeerSecurity.AUTHENTICATED
    }
    private val input: InputStream = stream.input
    private val output: OutputStream = stream.output
    private val closed = AtomicBoolean(false)

    val isOpen: Boolean get() = !closed.get()

    fun send(type: Int, payload: ByteArray): Boolean {
        if (closed.get()) return false
        return try {
            FrameCodec.write(output, type, payload)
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
                    val frame = FrameCodec.read(input)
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
