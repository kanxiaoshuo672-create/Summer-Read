package com.dsh.srbt

import android.bluetooth.BluetoothSocket
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A completed handshake. Frames are only exchanged after the connection manager has promoted
 * this peer, so both ends resolve simultaneous dials before any file bytes flow.
 */
class PeerConnection internal constructor(
    private val socket: BluetoothSocket,
    val peer: BtPeer,
    val key: ConnectionKey,
    val dialer: Boolean,
) {
    private val input: InputStream = socket.inputStream
    private val output: OutputStream = socket.outputStream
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
            runCatching { socket.close() }
        }
    }
}
