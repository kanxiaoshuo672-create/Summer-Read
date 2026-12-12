package com.dsh.srbt

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

enum class ConnectionPhase { IDLE, LISTENING, CONNECTING, HANDSHAKING, CONNECTED }

/**
 * Owns the secure RFCOMM server and the outgoing client, and guarantees a single active peer.
 *
 * Both apps run the same code. When both dial at the same time two sockets appear; every socket
 * gets a deterministic key (initiatorDeviceId|responderDeviceId), both ends keep the smaller key
 * and close the other one. No file data is sent before that decision, so a duplicate socket can
 * never splice bytes into an active transfer.
 */
class ConnectionManager(
    context: Context,
    private val identity: BtIdentity,
    private val host: Host,
) {
    interface Host {
        fun onPhase(phase: ConnectionPhase, peer: BtPeer?)
        fun onFrame(connection: PeerConnection, frame: Frame)
        fun onConnected(connection: PeerConnection)
        fun onDisconnected(reason: String)
        fun onError(message: String)
        fun canReplaceActive(): Boolean
    }

    private val appContext = context.applicationContext
    private val tag = "SummerBT"
    private val pool = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "srbt-conn").apply { isDaemon = true }
    }
    private val lock = Any()
    private val pending = mutableListOf<PeerConnection>()
    private val settle = Runnable { settlePending() }

    @Volatile private var serverSocket: BluetoothServerSocket? = null
    @Volatile private var listening = false
    @Volatile private var connecting = false
    @Volatile private var active: PeerConnection? = null
    @Volatile private var phase = ConnectionPhase.IDLE
    @Volatile private var stopping = false
    private val connectGeneration = AtomicInteger(0)

    val isListening: Boolean get() = listening
    val current: PeerConnection? get() = active
    val currentPhase: ConnectionPhase get() = phase

    fun startListening(): Boolean {
        synchronized(lock) {
            if (listening) return true
            val adapter = BtPermissions.adapter(appContext) ?: run {
                host.onError("此设备没有蓝牙适配器")
                return false
            }
            if (!BtPermissions.canConnect(appContext)) {
                host.onError("缺少蓝牙连接权限")
                return false
            }
            if (!runCatching { adapter.isEnabled }.getOrDefault(false)) {
                host.onError("蓝牙未开启")
                return false
            }
            val server = try {
                adapter.listenUsingRfcommWithServiceRecord(BtConstants.SERVICE_NAME, BtConstants.SERVICE_UUID)
            } catch (error: SecurityException) {
                host.onError("蓝牙权限被拒绝")
                return false
            } catch (error: IOException) {
                host.onError("无法启动蓝牙服务：${error.message ?: "IO 错误"}")
                return false
            }
            serverSocket = server
            listening = true
            stopping = false
            updatePhase(if (active != null) ConnectionPhase.CONNECTED else ConnectionPhase.LISTENING)
            pool.execute { acceptLoop(server) }
            return true
        }
    }

    fun stopListening() {
        val waiting: List<PeerConnection>
        synchronized(lock) {
            listening = false
            runCatching { serverSocket?.close() }
            serverSocket = null
            waiting = pending.toList()
            pending.clear()
            if (active == null) updatePhase(ConnectionPhase.IDLE)
        }
        waiting.forEach {
            it.sendBusy("已停止等待连接")
            it.close()
        }
    }

    fun connect(address: String) {
        val existing = active
        if (existing != null) {
            if (existing.peer.address.equals(address, ignoreCase = true)) return
            disconnect("切换到其他设备")
        }
        if (connecting) return
        if (!BtPermissions.canConnect(appContext)) {
            host.onError("缺少蓝牙连接权限")
            return
        }
        val adapter = BtPermissions.adapter(appContext)
        if (adapter == null || !runCatching { adapter.isEnabled }.getOrDefault(false)) {
            host.onError("蓝牙未开启")
            return
        }
        connecting = true
        val generation = connectGeneration.incrementAndGet()
        updatePhase(ConnectionPhase.CONNECTING)
        pool.execute { dial(adapter, address, generation) }
    }

    fun disconnect(reason: String = "已断开连接") {
        connectGeneration.incrementAndGet()
        val old: PeerConnection?
        val oldPending: List<PeerConnection>
        synchronized(lock) {
            old = active
            active = null
            oldPending = pending.toList()
            pending.clear()
        }
        old?.close()
        oldPending.forEach { it.sendBusy("连接已断开"); it.close() }
        connecting = false
        updatePhase(if (listening) ConnectionPhase.LISTENING else ConnectionPhase.IDLE)
        if (old != null) host.onDisconnected(reason)
    }

    fun shutdown() {
        stopping = true
        disconnect("应用已关闭")
        stopListening()
        pool.shutdownNow()
    }

    private fun acceptLoop(server: BluetoothServerSocket) {
        while (!stopping && listening) {
            val socket = try {
                server.accept()
            } catch (_: IOException) {
                break
            } catch (_: SecurityException) {
                host.onError("蓝牙权限被拒绝")
                break
            }
            pool.execute { respond(socket) }
        }
    }

    private fun dial(adapter: BluetoothAdapter, address: String, generation: Int) {
        var socket: BluetoothSocket? = null
        try {
            val device = try {
                adapter.getRemoteDevice(address)
            } catch (_: IllegalArgumentException) {
                host.onError("设备地址无效")
                return
            }
            socket = openRfcomm(adapter, device) ?: return
            if (generation != connectGeneration.get()) {
                runCatching { socket.close() }
                return
            }

            val hello = Hello(
                protocol = BtConstants.PROTOCOL_VERSION,
                deviceId = identity.deviceId,
                name = identity.displayName,
                model = identity.model,
                app = "SummerRead",
                role = BtConstants.ROLE_DIALER,
            )
            updatePhase(ConnectionPhase.HANDSHAKING)
            val remote: Hello
            try {
                FrameCodec.write(socket.outputStream, MessageType.HELLO, Messages.encodeHello(hello))
                val frame = FrameCodec.read(socket.inputStream)
                if (frame.type != MessageType.HELLO_ACK) throw BtProtocolException("expected hello ack")
                remote = Messages.parseHello(frame.payload)
                if (remote.protocol != BtConstants.PROTOCOL_VERSION) {
                    throw BtProtocolException("协议版本不一致")
                }
            } catch (error: BtProtocolException) {
                throw error
            } catch (error: Exception) {
                Log.w(tag, "handshake read/write failed", error)
                throw BtProtocolException("已连上手表但握手失败，请确认两端都是 9.1.0 且协议一致")
            }
            if (remote.deviceId == identity.deviceId) {
                throw BtProtocolException("不能连接本机")
            }
            if (generation != connectGeneration.get()) {
                runCatching { socket.close() }
                return
            }
            val peer = BtPeer(remote.deviceId, remote.name, remote.model, remote.app, address)
            val connection = PeerConnection(
                socket,
                peer,
                ConnectionKey(identity.deviceId, remote.deviceId),
                dialer = true,
            )
            addCandidate(connection, generation)
        } catch (error: Exception) {
            runCatching { socket?.close() }
            Log.w(tag, "dial failed: ${error.javaClass.simpleName}", error)
            val message = when (error) {
                is BtProtocolException -> error.message ?: "蓝牙协议错误"
                is SecurityException -> "蓝牙权限被拒绝"
                else -> "连接失败：请确认手表已打开「蓝牙传书 → 允许连接」，且两端已在系统蓝牙中配对"
            }
            host.onError(message)
            updatePhase(if (listening) ConnectionPhase.LISTENING else ConnectionPhase.IDLE)
        } finally {
            connecting = false
        }
    }

    /**
     * SDP records can be stale right after the remote app starts listening. Retry once with a
     * fresh socket instead of surfacing Android's raw "read failed, socket might closed" string.
     */
    private fun openRfcomm(adapter: BluetoothAdapter, device: android.bluetooth.BluetoothDevice): BluetoothSocket? {
        var lastError: Exception? = null
        for (attempt in 0 until 2) {
            var candidate: BluetoothSocket? = null
            val flag = AtomicBoolean(false)
            var timedOut = false
            try {
                runCatching { adapter.cancelDiscovery() }
                candidate = device.createRfcommSocketToServiceRecord(BtConstants.SERVICE_UUID)
                val cancel = armTimeout(candidate, BtConstants.CONNECT_TIMEOUT_MS, flag) {
                    Log.w(tag, "connect timeout attempt=$attempt")
                }
                try {
                    candidate.connect()
                } finally {
                    cancel()
                }
                if (!flag.get()) return candidate
                runCatching { candidate.close() }
            } catch (error: Exception) {
                lastError = error
                timedOut = flag.get()
                runCatching { candidate?.close() }
                Log.w(tag, "connect attempt=$attempt failed timedOut=$timedOut", error)
            }
            // A real timeout means the peer is unreachable; a second 10 s wait only makes the
            // UI feel hung. Retry quickly only when SDP failed fast.
            if (timedOut) break
            if (attempt == 0) {
                try {
                    Thread.sleep(900L)
                } catch (_: InterruptedException) {
                    return null
                }
            }
        }
        Log.w(tag, "rfcomm open failed", lastError)
        host.onError("连接失败：请确认手表已打开「蓝牙传书 → 允许连接」，且手表支持经典蓝牙 RFCOMM")
        return null
    }

    private fun respond(socket: BluetoothSocket) {
        updatePhase(ConnectionPhase.HANDSHAKING)
        val watchdog = AtomicBoolean(false)
        try {
            val cancel = armTimeout(socket, BtConstants.HANDSHAKE_TIMEOUT_MS, watchdog) {
                host.onError("对方握手超时")
            }
            val frame: Frame
            val hello: Hello
            try {
                frame = FrameCodec.read(socket.inputStream)
                if (frame.type != MessageType.HELLO) throw BtProtocolException("expected hello")
                hello = Messages.parseHello(frame.payload)
                if (hello.protocol != BtConstants.PROTOCOL_VERSION) {
                    throw BtProtocolException("协议版本不一致")
                }
                if (hello.deviceId == identity.deviceId) throw BtProtocolException("不能连接本机")
                val ack = Hello(
                    protocol = BtConstants.PROTOCOL_VERSION,
                    deviceId = identity.deviceId,
                    name = identity.displayName,
                    model = identity.model,
                    app = "SummerRead",
                    role = BtConstants.ROLE_RESPONDER,
                )
                FrameCodec.write(socket.outputStream, MessageType.HELLO_ACK, Messages.encodeHello(ack))
            } finally {
                cancel()
            }
            val peer = BtPeer(
                hello.deviceId,
                hello.name,
                hello.model,
                hello.app,
                runCatching { socket.remoteDevice.address }.getOrDefault(""),
            )
            val connection = PeerConnection(
                socket,
                peer,
                ConnectionKey(hello.deviceId, identity.deviceId),
                dialer = false,
            )
            addCandidate(connection)
        } catch (error: Exception) {
            runCatching { socket.close() }
            Log.w(tag, "respond failed: ${error.javaClass.simpleName}", error)
            // A rejected duplicate or a scanner probe is not worth surfacing as an app error.
            if (error is BtProtocolException) {
                host.onError(error.message ?: "蓝牙协议错误")
            }
        } finally {
            if (active == null) updatePhaseIfNeeded()
        }
    }

    private fun addCandidate(connection: PeerConnection, generation: Int? = null) {
        synchronized(lock) {
            if (stopping || (generation != null && generation != connectGeneration.get())) {
                connection.close()
                return
            }
            // A duplicate from the same peer while active: resolve immediately, not after settle.
            pending.add(connection)
            updatePhaseIfNeeded()
        }
        pool.execute {
            Thread.sleep(BtConstants.SETTLE_MS)
            settlePending()
        }
    }

    private fun settlePending() {
        var winner: PeerConnection? = null
        val losers = mutableListOf<PeerConnection>()
        synchronized(lock) {
            if (pending.isEmpty()) return
            val keyList = pending.map { it.key }
            val index = DuplicateResolver.choose(keyList)
            if (index < 0) return
            val pick = pending[index]
            val rest = pending.filterIndexed { i, _ -> i != index }
            pending.clear()
            val current = active
            if (current == null) {
                active = pick
                winner = pick
                losers += rest
            } else if (current.isOpen && (!host.canReplaceActive() || pick.key >= current.key)) {
                // Keep the connection that the whole transfer state belongs to.
                losers += rest
                losers += pick
            } else {
                // No bytes have been exchanged yet, so replacing the loser is safe.
                active = null
                current.close()
                active = pick
                winner = pick
                losers += rest
            }
        }
        losers.forEach {
            it.sendBusy("已有连接")
            it.close()
        }
        val selected = winner ?: run {
            updatePhaseIfNeeded()
            return
        }
        if (!selected.isOpen) {
            updatePhaseIfNeeded()
            return
        }
        // Bind the file manager before the read thread starts: a peer that already promoted its
        // side can have an OFFER waiting on the socket, and it must not be dropped.
        updatePhase(ConnectionPhase.CONNECTED)
        host.onConnected(selected)
        startReader(selected)
    }

    private fun startReader(connection: PeerConnection) {
        connection.startReader(
            { frame ->
                when (frame.type) {
                    MessageType.PING -> connection.send(MessageType.PONG, ByteArray(0))
                    MessageType.PONG -> Unit
                    else -> host.onFrame(connection, frame)
                }
            },
            { _ ->
                val wasActive = synchronized(lock) {
                    if (active === connection) {
                        active = null
                        true
                    } else {
                        pending.remove(connection)
                        false
                    }
                }
                if (wasActive) {
                    updatePhase(if (listening) ConnectionPhase.LISTENING else ConnectionPhase.IDLE)
                    host.onDisconnected("蓝牙连接已断开")
                }
            },
        )
    }

    private fun updatePhase(next: ConnectionPhase) {
        phase = next
        host.onPhase(next, active?.peer)
    }

    private fun updatePhaseIfNeeded() {
        when {
            active != null -> updatePhase(ConnectionPhase.CONNECTED)
            pending.isNotEmpty() -> updatePhase(ConnectionPhase.HANDSHAKING)
            listening -> updatePhase(ConnectionPhase.LISTENING)
            else -> updatePhase(ConnectionPhase.IDLE)
        }
    }

    private fun armTimeout(
        socket: BluetoothSocket,
        timeoutMs: Long,
        flag: AtomicBoolean,
        onTimeout: () -> Unit,
    ): () -> Unit {
        val thread = Thread({
            try {
                Thread.sleep(timeoutMs)
            } catch (_: InterruptedException) {
                return@Thread
            }
            if (flag.compareAndSet(false, true)) {
                onTimeout()
                runCatching { socket.close() }
            }
        }, "srbt-timeout")
        thread.isDaemon = true
        thread.start()
        return { flag.set(true) }
    }
}
