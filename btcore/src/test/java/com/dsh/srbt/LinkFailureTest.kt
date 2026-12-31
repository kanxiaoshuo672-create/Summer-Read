package com.dsh.srbt

import com.dsh.srbt.link.ConnectionCoordinator
import com.dsh.srbt.link.ConnectionPhase
import com.dsh.srbt.link.Frame
import com.dsh.srbt.link.LinkChannel
import com.dsh.srbt.link.LinkCloseCategory
import com.dsh.srbt.link.LinkCloseInfo
import com.dsh.srbt.link.LinkManager
import com.dsh.srbt.link.LinkStream
import com.dsh.srbt.link.PeerConnection
import com.dsh.srbt.link.PeerSecurity
import com.dsh.srbt.model.BtDeviceInfo
import com.dsh.srbt.model.BtPeer
import com.dsh.srbt.model.ConnectionKey
import com.dsh.srbt.model.MessageType
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 连接异常原因不得被丢弃或统一猜成 disconnected。 */
class LinkFailureTest {
    private class ListStream(
        override val input: InputStream,
        override val output: OutputStream = ByteArrayOutputStream(),
    ) : LinkStream {
        override val remoteAddress: String = "00:11:22:33:44:55"
        override fun close() = Unit
    }

    private fun connection(stream: LinkStream): PeerConnection = PeerConnection(
        stream = stream,
        peer = BtPeer("device-b", "Watch", "Watch5", "SummerRead", "00:11:22:33:44:55"),
        key = ConnectionKey("device-a", "device-b"),
        dialer = true,
        channel = LinkChannel.BLE_GATT,
        security = PeerSecurity.AUTHENTICATED,
    )

    @Test
    fun sendFailureKeepsContextAndIsNotOverwrittenByClosedMarker() {
        val stream = ListStream(
            input = ByteArrayInputStream(ByteArray(0)),
            output = object : OutputStream() {
                override fun write(one: Int) = throw IOException("socket boom")
                override fun write(source: ByteArray, offset: Int, length: Int) = throw IOException("socket boom")
            },
        )
        val conn = connection(stream)
        assertFalse(conn.send(MessageType.CHUNK, ByteArray(4)))
        val first = conn.lastSendFailure
        assertNotNull(first)
        assertEquals("java.io.IOException", first!!.exceptionType)
        assertEquals("socket boom", first.message)
        assertEquals(MessageType.CHUNK, first.messageType)
        assertEquals("BLE GATT", first.channel)
        assertEquals("device-b", first.peerDeviceId)
        assertTrue(first.closed)
        assertEquals(LinkCloseCategory.SEND_ERROR, conn.closeInfo(null).category)

        // 关闭后再次 send 只能返回 false，不能抹掉第一次真实异常。
        assertFalse(conn.send(MessageType.DONE, ByteArray(0)))
        assertEquals("java.io.IOException", conn.lastSendFailure?.exceptionType)
    }

    @Test
    fun peerEofIsClassifiedAsPeerClosedNotSocketIo() {
        val conn = connection(ListStream(ByteArrayInputStream(ByteArray(0))))
        val closed = CountDownLatch(1)
        conn.startReader({}, { closed.countDown() })
        assertTrue(closed.await(2, TimeUnit.SECONDS))
        assertEquals(LinkCloseCategory.PEER_CLOSED, conn.closeInfo().category)
    }

    @Test
    fun protocolReadErrorIsPreserved() {
        // 16 字节全零帧头 => bad frame magic => BtProtocolException，而不是 disconnected。
        val conn = connection(ListStream(ByteArrayInputStream(ByteArray(16))))
        val closed = CountDownLatch(1)
        conn.startReader({}, { closed.countDown() })
        assertTrue(closed.await(2, TimeUnit.SECONDS))
        assertEquals(LinkCloseCategory.READ_ERROR, conn.closeInfo().category)
        assertEquals("com.dsh.srbt.model.BtProtocolException", conn.closeInfo().exceptionType)
    }

    @Test
    fun coordinatorPassesThrowableClassificationToHost() {
        val host = CapturingHost()
        val coordinator = ConnectionCoordinator(host, { false }, { true }, settleMillis = 0)
        val generation = coordinator.beginConnect()
        val failing = object : InputStream() {
            override fun read(): Int = throw IOException("socket read boom")
            override fun read(target: ByteArray, offset: Int, length: Int): Int =
                throw IOException("socket read boom")
        }
        val conn = connection(ListStream(failing, ByteArrayOutputStream()))
        assertTrue(coordinator.addCandidate(conn, generation))
        assertTrue(host.disconnected.await(2, TimeUnit.SECONDS))
        val info = host.info
        assertNotNull(info)
        assertEquals(LinkCloseCategory.SOCKET_IO, info!!.category)
        assertEquals("java.io.IOException", info.exceptionType)
        assertTrue(host.reason.contains("Socket IO"))
    }

    private class CapturingHost : LinkManager.Host {
        val disconnected = CountDownLatch(1)
        @Volatile var reason: String = ""
        @Volatile var info: LinkCloseInfo? = null

        override fun onPhase(phase: ConnectionPhase, peer: BtPeer?) = Unit
        override fun onFrame(connection: PeerConnection, frame: Frame) = Unit
        override fun onConnected(connection: PeerConnection) = Unit
        override fun onDisconnected(reason: String) = Unit
        override fun onDisconnected(reason: String, info: LinkCloseInfo) {
            this.reason = reason
            this.info = info
            disconnected.countDown()
        }
        override fun onError(message: String) = Unit
        override fun onProgress(message: String) = Unit
        override fun canReplaceActive(): Boolean = true
        override fun onBleDevice(device: BtDeviceInfo) = Unit
    }
}
