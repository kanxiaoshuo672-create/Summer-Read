package com.dsh.srbt.link

import android.bluetooth.BluetoothSocket
import java.io.InputStream
import java.io.OutputStream

/**
 * A bidirectional byte stream that can carry SRBT frames. Classic RFCOMM and BLE L2CAP are
 * plain sockets, the BLE GATT channel adapts its write/notify callbacks to the same shape so
 * [PeerConnection], ACKs and resume logic stay transport independent.
 */
interface LinkStream {
    val input: InputStream
    val output: OutputStream
    val remoteAddress: String
    fun close()
}

internal class SocketLinkStream(private val socket: BluetoothSocket) : LinkStream {
    override val input: InputStream = socket.inputStream
    override val output: OutputStream = socket.outputStream
    override val remoteAddress: String
        get() = runCatching { socket.remoteDevice.address }.getOrDefault("")

    override fun close() {
        runCatching { socket.close() }
    }
}
