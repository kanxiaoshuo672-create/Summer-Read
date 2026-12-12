package com.dsh.srbt

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import android.util.Log
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * BLE transport using LE L2CAP Connection-oriented Channels (CoC), available since API 29.
 *
 * Why not GATT: L2CAP CoC exposes a byte stream, so the existing SRBT framing, ACK and resume
 * logic can be reused unchanged. Why not classic RFCOMM: some watches (e.g. ColorOS Watch on
 * Android 11) expose A2DP/HFP but no SPP service record, so an RFCOMM server never appears in SDP.
 *
 * Both ends advertise a PSM pair (authenticated + unauthenticated). A client tries the
 * authenticated PSM first and falls back to the unauthenticated one if the LE link has no bond.
 */
class BleConnectionManager(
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
        fun onBleDevice(device: BtDeviceInfo)
    }

    private val appContext = context.applicationContext
    private val tag = "SummerBLE"
    private val pool = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "srbt-ble").apply { isDaemon = true }
    }
    private val lock = Any()
    private val pending = mutableListOf<PeerConnection>()
    private val discovered = java.util.concurrent.ConcurrentHashMap<String, BtDeviceInfo>()
    private val connectGeneration = AtomicInteger(0)

    @Volatile private var secureServer: BluetoothServerSocket? = null
    @Volatile private var insecureServer: BluetoothServerSocket? = null
    @Volatile private var securePsm = 0
    @Volatile private var insecurePsm = 0
    @Volatile private var listening = false
    @Volatile private var connecting = false
    @Volatile private var scanning = false
    @Volatile private var active: PeerConnection? = null
    @Volatile private var phase = ConnectionPhase.IDLE
    @Volatile private var stopping = false
    @Volatile private var advertiseCallback: AdvertiseCallback? = null
    @Volatile private var scanCallback: ScanCallback? = null

    val isListening: Boolean get() = listening
    val isScanning: Boolean get() = scanning
    val current: PeerConnection? get() = active
    val currentPhase: ConnectionPhase get() = phase

    private val adapter: BluetoothAdapter?
        get() = (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    fun startListening(): Boolean {
        synchronized(lock) {
            if (listening) return true
            val adapter = adapter ?: run {
                host.onError("此设备没有蓝牙适配器")
                return false
            }
            if (!BtPermissions.canConnect(appContext)) {
                host.onError("缺少蓝牙连接权限")
                return false
            }
            if (!BtPermissions.canAdvertise(appContext)) {
                host.onError("缺少蓝牙广播权限")
                return false
            }
            if (!runCatching { adapter.isEnabled }.getOrDefault(false)) {
                host.onError("蓝牙未开启")
                return false
            }
            val advertiser = runCatching { adapter.bluetoothLeAdvertiser }.getOrNull() ?: run {
                host.onError("此设备不支持 BLE 广播或缺少广播权限，无法被搜索到")
                return false
            }
            val secure = try {
                adapter.listenUsingL2capChannel()
            } catch (error: Exception) {
                Log.w(tag, "secure L2CAP listen failed", error)
                null
            }
            val insecure = try {
                adapter.listenUsingInsecureL2capChannel()
            } catch (error: Exception) {
                Log.w(tag, "insecure L2CAP listen failed", error)
                null
            }
            if (secure == null && insecure == null) {
                host.onError("无法启动 BLE L2CAP 服务：${lastErrorText()}")
                return false
            }
            secureServer = secure
            insecureServer = insecure
            securePsm = secure?.psm ?: 0
            insecurePsm = insecure?.psm ?: 0
            listening = true
            stopping = false
            startAdvertising(advertiser)
            secure?.let { pool.execute { acceptLoop(it) } }
            insecure?.let { pool.execute { acceptLoop(it) } }
            updatePhase(if (active != null) ConnectionPhase.CONNECTED else ConnectionPhase.LISTENING)
            return true
        }
    }

    fun stopListening() {
        val waiting: List<PeerConnection>
        synchronized(lock) {
            listening = false
            stopAdvertising()
            runCatching { secureServer?.close() }
            runCatching { insecureServer?.close() }
            secureServer = null
            insecureServer = null
            securePsm = 0
            insecurePsm = 0
            waiting = pending.toList()
            pending.clear()
            if (active == null) updatePhase(ConnectionPhase.IDLE)
        }
        waiting.forEach {
            it.sendBusy("已停止等待连接")
            it.close()
        }
    }

    fun startScan(): Boolean {
        if (scanning) return true
        val adapter = adapter ?: run {
            host.onError("此设备没有蓝牙")
            return false
        }
        if (!BtPermissions.canScan(appContext)) {
            host.onError(BtPermissions.humanMessage(BtPermissions.missingForScan(appContext)))
            return false
        }
        if (!runCatching { adapter.isEnabled }.getOrDefault(false)) {
            host.onError("蓝牙未开启")
            return false
        }
        val scanner = runCatching { adapter.bluetoothLeScanner }.getOrNull() ?: run {
            host.onError("此设备不支持 BLE 搜索或缺少搜索权限")
            return false
        }
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handleScanResult(result)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach(::handleScanResult)
            }

            override fun onScanFailed(errorCode: Int) {
                scanning = false
                Log.w(tag, "BLE scan failed: $errorCode")
                host.onError("BLE 搜索失败（$errorCode）")
            }
        }
        // No advertisement filter: the 128-bit service UUID is carried in service data (the
        // legacy advertisement is already near the 31-byte limit), and some stacks do not
        // match a service-data UUID through ScanFilter. Scan briefly and parse ourselves.
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        return try {
            scanner.startScan(null, settings, callback)
            scanCallback = callback
            scanning = true
            true
        } catch (error: SecurityException) {
            host.onError("缺少蓝牙搜索权限")
            false
        } catch (error: Exception) {
            Log.w(tag, "startScan failed", error)
            host.onError("无法开始 BLE 搜索")
            false
        }
    }

    fun stopScan() {
        if (!scanning) return
        scanning = false
        val callback = scanCallback
        scanCallback = null
        runCatching { adapter?.bluetoothLeScanner?.stopScan(callback) }
    }

    fun findDevice(address: String): BtDeviceInfo? = discovered[address]

    fun connect(address: String, securePsm: Int, insecurePsm: Int) {
        val existing = active
        if (existing != null) {
            if (existing.peer.address.equals(address, ignoreCase = true)) return
            disconnect("切换到其他设备")
        }
        if (connecting) return
        if (securePsm <= 0 && insecurePsm <= 0) {
            host.onError("没有发现手表的 BLE 服务，请先搜索附近设备")
            return
        }
        connecting = true
        val generation = connectGeneration.incrementAndGet()
        updatePhase(ConnectionPhase.CONNECTING)
        pool.execute { dial(address, securePsm, insecurePsm, generation) }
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
        oldPending.forEach {
            it.sendBusy("连接已断开")
            it.close()
        }
        connecting = false
        updatePhase(if (listening) ConnectionPhase.LISTENING else ConnectionPhase.IDLE)
        if (old != null) host.onDisconnected(reason)
    }

    fun shutdown() {
        stopping = true
        disconnect("应用已关闭")
        stopScan()
        stopListening()
        pool.shutdownNow()
    }

    private fun startAdvertising(advertiser: android.bluetooth.le.BluetoothLeAdvertiser) {
        val data = ByteArray(5)
        data[0] = 1
        putShort(data, 1, securePsm)
        putShort(data, 3, insecurePsm)
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .build()
        // Do not also add a 128-bit service UUID: UUID + service data + flags would exceed the
        // legacy 31-byte advertisement limit.
        val payload = AdvertiseData.Builder()
            .addServiceData(ParcelUuid(BtConstants.SERVICE_UUID), data)
            .setIncludeDeviceName(false)
            .build()
        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                Log.i(tag, "BLE advertising psm=$securePsm/$insecurePsm")
            }

            override fun onStartFailure(errorCode: Int) {
                Log.w(tag, "BLE advertise failed: $errorCode")
                host.onError("BLE 广播失败（$errorCode），手机无法搜索到手表")
            }
        }
        advertiseCallback = callback
        try {
            advertiser.startAdvertising(settings, payload, callback)
        } catch (error: Exception) {
            Log.w(tag, "startAdvertising failed", error)
            host.onError("无法启动 BLE 广播")
        }
    }

    private fun stopAdvertising() {
        val callback = advertiseCallback
        advertiseCallback = null
        if (callback != null) {
            runCatching { adapter?.bluetoothLeAdvertiser?.stopAdvertising(callback) }
        }
    }

    private fun handleScanResult(result: ScanResult) {
        val record = result.scanRecord ?: return
        val data = record.getServiceData(ParcelUuid(BtConstants.SERVICE_UUID)) ?: return
        if (data.size < 5 || data[0].toInt() != 1) return
        val secure = readShort(data, 1)
        val insecure = readShort(data, 3)
        if (secure <= 0 && insecure <= 0) return
        val device = result.device
        val name = runCatching { device.name }.getOrNull()
            ?: record.deviceName
            ?: "SummerRead 设备"
        val bonded = runCatching { device.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)
        val info = BtDeviceInfo(
            address = device.address,
            name = name,
            bonded = bonded,
            rssi = result.rssi,
            securePsm = secure.takeIf { it > 0 },
            insecurePsm = insecure.takeIf { it > 0 },
            ble = true,
        )
        discovered[device.address] = info
        host.onBleDevice(info)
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

    private fun dial(address: String, securePsm: Int, insecurePsm: Int, generation: Int) {
        var socket: BluetoothSocket? = null
        try {
            val localAdapter = adapter ?: throw IOException("no adapter")
            val device = try {
                localAdapter.getRemoteDevice(address)
            } catch (_: IllegalArgumentException) {
                host.onError("设备地址无效")
                return
            }
            socket = openSocket(device, securePsm, insecurePsm)
            if (socket == null) return
            if (generation != connectGeneration.get()) {
                runCatching { socket.close() }
                return
            }
            updatePhase(ConnectionPhase.HANDSHAKING)
            val hello = Hello(
                protocol = BtConstants.PROTOCOL_VERSION,
                deviceId = identity.deviceId,
                name = identity.displayName,
                model = identity.model,
                app = "SummerRead",
                role = BtConstants.ROLE_DIALER,
            )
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
                Log.w(tag, "BLE handshake failed", error)
                throw BtProtocolException("BLE 已连上手表但握手失败，请确认两端版本一致")
            }
            if (remote.deviceId == identity.deviceId) throw BtProtocolException("不能连接本机")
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
            Log.w(tag, "BLE dial failed", error)
            val message = when (error) {
                is BtProtocolException -> error.message ?: "BLE 协议错误"
                is SecurityException -> "蓝牙权限被拒绝"
                else -> "BLE 连接失败：请确认手表已打开「蓝牙传书」并允许连接，且已开启蓝牙"
            }
            host.onError(message)
            updatePhase(if (listening) ConnectionPhase.LISTENING else ConnectionPhase.IDLE)
        } finally {
            connecting = false
        }
    }

    private fun openSocket(device: BluetoothDevice, securePsm: Int, insecurePsm: Int): BluetoothSocket? {
        val candidates = buildList {
            if (securePsm > 0) add(true to securePsm)
            if (insecurePsm > 0) add(false to insecurePsm)
        }
        for ((secure, psm) in candidates) {
            var candidate: BluetoothSocket? = null
            val flag = AtomicBoolean(false)
            try {
                candidate = if (secure) {
                    device.createL2capChannel(psm)
                } else {
                    device.createInsecureL2capChannel(psm)
                }
                val cancel = armTimeout(candidate, BtConstants.CONNECT_TIMEOUT_MS, flag) {
                    Log.w(tag, "L2CAP connect timeout secure=$secure psm=$psm")
                }
                try {
                    candidate.connect()
                } finally {
                    cancel()
                }
                if (!flag.get()) return candidate
                runCatching { candidate.close() }
            } catch (error: Exception) {
                Log.w(tag, "L2CAP connect failed secure=$secure psm=$psm", error)
                runCatching { candidate?.close() }
            }
        }
        host.onError("BLE 连接失败：请确认手表已打开「蓝牙传书」并允许连接")
        return null
    }

    private fun respond(socket: BluetoothSocket) {
        updatePhase(ConnectionPhase.HANDSHAKING)
        val flag = AtomicBoolean(false)
        try {
            val cancel = armTimeout(socket, BtConstants.HANDSHAKE_TIMEOUT_MS, flag) {
                Log.w(tag, "BLE handshake timeout")
            }
            val hello: Hello
            try {
                val frame = FrameCodec.read(socket.inputStream)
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
            Log.w(tag, "BLE respond failed", error)
            if (error is BtProtocolException) host.onError(error.message ?: "BLE 协议错误")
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
            val index = DuplicateResolver.choose(pending.map { it.key })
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
                losers += rest
                losers += pick
            } else {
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
                    host.onDisconnected("BLE 连接已断开")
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
        }, "srbt-ble-timeout")
        thread.isDaemon = true
        thread.start()
        return { flag.set(true) }
    }

    private fun putShort(data: ByteArray, offset: Int, value: Int) {
        data[offset] = (value and 0xff).toByte()
        data[offset + 1] = ((value ushr 8) and 0xff).toByte()
    }

    private fun readShort(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xff) or ((data[offset + 1].toInt() and 0xff) shl 8)

    private fun lastErrorText(): String = "请确认手表支持 BLE 外设模式"
}
