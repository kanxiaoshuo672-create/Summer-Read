package com.dsh.srbt

import com.dsh.srbt.link.ConnectionCoordinator
import com.dsh.srbt.link.ConnectionPhase
import com.dsh.srbt.link.Frame
import com.dsh.srbt.link.LinkChannel
import com.dsh.srbt.link.LinkManager
import com.dsh.srbt.link.LinkStream
import com.dsh.srbt.link.PeerConnection
import com.dsh.srbt.link.PeerSecurity
import com.dsh.srbt.model.BtDeviceInfo
import com.dsh.srbt.model.BtPeer
import com.dsh.srbt.model.ConnectionKey
import com.dsh.srbt.model.LinkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream

/**
 * 连接协调与状态机的 JVM 测试：候选收敛、断开、代数失效、传输/重连状态。
 * 用假字节流，不涉及 Android 蓝牙栈。
 */
class ConnectionCoordinatorTest {
    private class StubStream : LinkStream {
        private val pipe = PipedInputStream()
        // 必须连一个保持打开、不写数据的写端，读线程才会阻塞而不是立刻 EOF。
        private val writer = PipedOutputStream(pipe)
        private val sink = ByteArrayOutputStream()
        override val input: InputStream = pipe
        override val output: OutputStream = sink
        override val remoteAddress: String = "00:11:22:33:44:55"

        @Volatile var closed = false

        override fun close() {
            closed = true
            runCatching { writer.close() }
            runCatching { pipe.close() }
        }

        fun written(): ByteArray = sink.toByteArray()
    }

    private class RecordingHost(var replaceable: Boolean = true) : LinkManager.Host {
        val phases = mutableListOf<ConnectionPhase>()
        val connected = mutableListOf<PeerConnection>()
        val disconnected = mutableListOf<String>()
        val frames = mutableListOf<Frame>()

        override fun onPhase(phase: ConnectionPhase, peer: BtPeer?) {
            phases += phase
        }

        override fun onFrame(connection: PeerConnection, frame: Frame) {
            frames += frame
        }

        override fun onConnected(connection: PeerConnection) {
            connected += connection
        }

        override fun onDisconnected(reason: String) {
            disconnected += reason
        }

        override fun onError(message: String) = Unit
        override fun onProgress(message: String) = Unit
        override fun canReplaceActive(): Boolean = replaceable
        override fun onBleDevice(device: BtDeviceInfo) = Unit
    }

    private fun peer(deviceId: String = "device-b"): BtPeer =
        BtPeer(deviceId, "Watch", "Watch5", "SummerRead", "00:11:22:33:44:55")

    private fun connection(
        deviceId: String = "device-b",
        channel: LinkChannel = LinkChannel.BLE_GATT,
        stream: StubStream = StubStream(),
    ): Pair<PeerConnection, StubStream> {
        val value = PeerConnection(
            stream = stream,
            peer = peer(deviceId),
            key = ConnectionKey("device-a", deviceId),
            dialer = true,
            channel = channel,
            security = PeerSecurity.AUTHENTICATED,
        )
        return value to stream
    }

    private fun coordinator(
        host: RecordingHost,
        listening: () -> Boolean = { false },
        accepting: () -> Boolean = { true },
    ) = ConnectionCoordinator(host, listening, accepting, settleMillis = 0)

    @Test
    fun firstCandidateBecomesActiveAndPublishesConnected() {
        val host = RecordingHost()
        val coordinator = coordinator(host)
        val generation = coordinator.beginConnect()
        assertEquals(ConnectionPhase.CONNECTING, coordinator.phase)

        val (connection, _) = connection()
        assertTrue(coordinator.addCandidate(connection, generation))

        assertSame(connection, coordinator.active)
        assertEquals(LinkState.CONNECTED, coordinator.state)
        assertEquals(ConnectionPhase.CONNECTED, coordinator.phase)
        assertEquals(listOf(connection), host.connected)
        assertTrue(host.phases.contains(ConnectionPhase.CONNECTED))
    }

    @Test
    fun activeConnectionCannotBeReplacedDuringTransfer() {
        val host = RecordingHost(replaceable = false)
        val coordinator = coordinator(host)
        val generation = coordinator.beginConnect()
        val (first, _) = connection(deviceId = "device-a")
        assertTrue(coordinator.addCandidate(first, generation))

        val (second, secondStream) = connection(deviceId = "device-0", channel = LinkChannel.RFCOMM_SECURE)
        assertFalse(coordinator.addCandidate(second, generation))

        assertSame(first, coordinator.active)
        assertTrue(secondStream.closed)
        // 落选方会收到 BUSY 帧。
        assertTrue(secondStream.written().isNotEmpty())
        assertEquals(1, host.connected.size)
    }

    @Test
    fun staleGenerationCandidatesAreClosedImmediately() {
        val host = RecordingHost()
        val coordinator = coordinator(host)
        val oldGeneration = coordinator.beginConnect()
        coordinator.beginConnect()

        val (connection, stream) = connection()
        assertFalse(coordinator.addCandidate(connection, oldGeneration))
        assertTrue(stream.closed)
        assertNull(coordinator.active)
    }

    @Test
    fun disconnectClosesActiveAndPublishesIdle() {
        val host = RecordingHost()
        val coordinator = coordinator(host)
        val generation = coordinator.beginConnect()
        val (connection, stream) = connection()
        assertTrue(coordinator.addCandidate(connection, generation))

        assertTrue(coordinator.disconnect("bye"))

        assertNull(coordinator.active)
        assertTrue(stream.closed)
        assertEquals(ConnectionPhase.IDLE, coordinator.phase)
        assertEquals(listOf("bye"), host.disconnected)
        assertEquals(LinkState.DISCONNECTED, coordinator.state)
    }

    @Test
    fun transferAndReconnectStatesDoNotChangeVisiblePhase() {
        val host = RecordingHost()
        var listening = false
        val coordinator = coordinator(host, listening = { listening })
        val generation = coordinator.beginConnect()
        val (connection, _) = connection()
        assertTrue(coordinator.addCandidate(connection, generation))
        assertEquals(ConnectionPhase.CONNECTED, coordinator.phase)

        coordinator.markTransferActive(true)
        assertEquals(LinkState.TRANSFERRING, coordinator.state)
        assertEquals(ConnectionPhase.CONNECTED, coordinator.phase)

        coordinator.markTransferActive(false)
        assertEquals(LinkState.CONNECTED, coordinator.state)

        coordinator.disconnect("drop")
        listening = true
        coordinator.refreshPhase()
        assertEquals(ConnectionPhase.LISTENING, coordinator.phase)

        coordinator.markReconnecting(true)
        assertEquals(LinkState.RECONNECTING, coordinator.state)
        assertEquals("重连排队不改变可见阶段", ConnectionPhase.LISTENING, coordinator.phase)

        coordinator.markReconnecting(false)
        assertEquals(LinkState.DISCONNECTED, coordinator.state)
    }

    @Test
    fun scanningStateIsOnlyUsedWhenDisconnected() {
        val host = RecordingHost()
        var listening = false
        val coordinator = coordinator(host, listening = { listening })
        coordinator.markScanning(true)
        assertEquals(LinkState.SCANNING, coordinator.state)
        assertEquals(ConnectionPhase.IDLE, coordinator.phase)

        listening = true
        coordinator.refreshPhase()
        assertEquals(ConnectionPhase.LISTENING, coordinator.phase)
        coordinator.markScanning(false)
        assertEquals(LinkState.DISCONNECTED, coordinator.state)
    }

    @Test
    fun rejectedCandidateKeepsExistingConnection() {
        val host = RecordingHost()
        val coordinator = coordinator(host)
        val generation = coordinator.beginConnect()
        val (first, _) = connection(deviceId = "device-a")
        assertTrue(coordinator.addCandidate(first, generation))

        // 相同 key、rank 更大的通道不应替换。
        val (worse, _) = connection(deviceId = "device-a", channel = LinkChannel.RFCOMM_INSECURE)
        assertFalse(coordinator.addCandidate(worse, generation))
        assertSame(first, coordinator.active)
        assertNotNull(host.connected.firstOrNull())
    }
}
