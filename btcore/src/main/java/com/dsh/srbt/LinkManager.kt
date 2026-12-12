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
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import android.util.Log
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * One connection layer for every supported transport.
 *
 * The watcher listens on all of them at once (BLE L2CAP secure/insecure, BLE GATT, classic
 * RFCOMM secure/insecure) and advertises exactly which ones are up. The dialing side walks a
 * ladder in [LinkChannel] order and stops at the first channel whose handshake succeeds, so a
 * device that blocks one transport can still transfer over another without the user choosing.
 *
 * Only one [PeerConnection] may be active; simultaneous candidates resolve with the same
 * deterministic key as before, plus the channel rank as tie-break.
 */
class LinkManager(
    context: Context,
    private val identity: BtIdentity,
    private val host: Host,
) {
    private val peers = PeerRegistry(
        SharedPreferencesPeerStore(
            context.applicationContext.getSharedPreferences("srbt_peers", Context.MODE_PRIVATE),
        ),
    )
    interface Host {
        fun onPhase(phase: ConnectionPhase, peer: BtPeer?)
        fun onFrame(connection: PeerConnection, frame: Frame)
        fun onConnected(connection: PeerConnection)
        fun onDisconnected(reason: String)
        fun onError(message: String)
        fun onProgress(message: String)
        fun canReplaceActive(): Boolean
        fun onBleDevice(device: BtDeviceInfo)
    }

    private val appContext = context.applicationContext
    private val tag = "SummerLink"
    private val pool = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "srbt-link").apply { isDaemon = true }
    }
    private val lock = Any()
    private val pending = mutableListOf<PeerConnection>()
    private val l2capServers = mutableListOf<Pair<BluetoothServerSocket, LinkChannel>>()
    private val rfcommServers = mutableListOf<Pair<BluetoothServerSocket, LinkChannel>>()

    /** BLE devices from the latest scan, including the [BluetoothDevice] with its address type. */
    private val scanDevices = ConcurrentHashMap<String, BluetoothDevice>()
    private val discovered = ConcurrentHashMap<String, BtDeviceInfo>()
    private val connectGeneration = AtomicInteger(0)

    @Volatile private var gattServer: GattServerChannel? = null
    @Volatile private var securePsm = 0
    @Volatile private var insecurePsm = 0
    @Volatile private var caps = 0
    @Volatile private var listening = false
    @Volatile private var connecting = false
    /** 最近一次主动拨号握手失败的原因；只用于把安全失败如实告诉用户。 */
    @Volatile private var lastHandshakeError: String? = null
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

    // ------------------------------------------------------------------ listening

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

            securePsm = 0
            insecurePsm = 0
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
            if (secure != null) {
                l2capServers += secure to LinkChannel.BLE_L2CAP_SECURE
                securePsm = secure.psm
            }
            if (insecure != null) {
                l2capServers += insecure to LinkChannel.BLE_L2CAP_INSECURE
                insecurePsm = insecure.psm
            }

            val rfcommSecure = try {
                adapter.listenUsingRfcommWithServiceRecord(BtConstants.SERVICE_NAME, BtConstants.SERVICE_UUID)
            } catch (error: Exception) {
                Log.w(tag, "secure RFCOMM listen failed", error)
                null
            }
            val rfcommInsecure = try {
                adapter.listenUsingInsecureRfcommWithServiceRecord(
                    BtConstants.SERVICE_NAME,
                    BtConstants.SERVICE_UUID_INSECURE,
                )
            } catch (error: Exception) {
                Log.w(tag, "insecure RFCOMM listen failed", error)
                null
            }
            if (rfcommSecure != null) {
                rfcommServers += rfcommSecure to LinkChannel.RFCOMM_SECURE
            }
            if (rfcommInsecure != null) {
                rfcommServers += rfcommInsecure to LinkChannel.RFCOMM_INSECURE
            }

            val gatt = GattServerChannel(appContext, ::onGattStream, { Log.i(tag, it) })
            val gattOk = try {
                gatt.start()
            } catch (error: Exception) {
                Log.w(tag, "GATT server start failed", error)
                false
            }
            if (gattOk) gattServer = gatt else runCatching { gatt.close() }

            var nextCaps = 0
            if (securePsm > 0 || insecurePsm > 0) nextCaps = nextCaps or LinkCaps.L2CAP
            if (gattOk) nextCaps = nextCaps or LinkCaps.GATT
            if (rfcommSecure != null || rfcommInsecure != null) nextCaps = nextCaps or LinkCaps.RFCOMM
            if (nextCaps == 0) {
                host.onError("无法启动任何蓝牙通道，请确认系统支持 BLE 外设或经典蓝牙")
                return false
            }
            caps = nextCaps
            listening = true
            stopping = false
        }
        startAdvertising(securePsm, insecurePsm, caps)
        l2capServers.toList().forEach { (server, channel) -> pool.execute { acceptLoop(server, channel) } }
        rfcommServers.toList().forEach { (server, channel) -> pool.execute { acceptLoop(server, channel) } }
        Log.i(tag, "listening channels=${describeChannels()} psm=$securePsm/$insecurePsm")
        updatePhase(if (active != null) ConnectionPhase.CONNECTED else ConnectionPhase.LISTENING)
        return true
    }

    fun stopListening() {
        val waiting: List<PeerConnection>
        synchronized(lock) {
            listening = false
            stopAdvertising()
            l2capServers.forEach { (server, _) -> runCatching { server.close() } }
            rfcommServers.forEach { (server, _) -> runCatching { server.close() } }
            l2capServers.clear()
            rfcommServers.clear()
            gattServer?.close()
            gattServer = null
            securePsm = 0
            insecurePsm = 0
            caps = 0
            waiting = pending.toList()
            pending.clear()
        }
        waiting.forEach {
            it.sendBusy("已停止等待连接")
            it.close()
        }
        if (active == null) updatePhase(ConnectionPhase.IDLE)
    }

    /** Human-readable list of the channels this device currently accepts. */
    fun describeChannels(): String {
        val parts = mutableListOf<String>()
        if (caps and LinkCaps.L2CAP != 0) {
            parts += if (securePsm > 0 && insecurePsm > 0) "BLE L2CAP"
            else if (securePsm > 0) "BLE L2CAP 加密"
            else "BLE L2CAP"
        }
        if (caps and LinkCaps.GATT != 0) parts += "BLE GATT"
        if (caps and LinkCaps.RFCOMM != 0) parts += "经典 RFCOMM"
        return if (parts.isEmpty()) "无通道" else parts.joinToString(" + ")
    }

    // ------------------------------------------------------------------ discovery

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

    /**
     * Starts a scan and waits until this address advertises SummerRead, so a user who taps
     * "connect" on a paired device does not have to search first.
     */
    fun waitForBleDevice(address: String, timeoutMs: Long): BtDeviceInfo? {
        discovered[address]?.let { if (it.ble) return it }
        val started = startScan()
        try {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                discovered[address]?.let { if (it.ble) return it }
                if (stopping) return null
                try {
                    Thread.sleep(120L)
                } catch (_: InterruptedException) {
                    return null
                }
            }
        } finally {
            if (started) stopScan()
        }
        return discovered[address]?.takeIf { it.ble }
    }

    fun findDevice(address: String): BtDeviceInfo? = discovered[address]

    private fun handleScanResult(result: ScanResult) {
        val record = result.scanRecord ?: return
        val data = record.getServiceData(ParcelUuid(BtConstants.SERVICE_UUID)) ?: return
        val advert = AdvertCodec.decode(data) ?: return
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
            securePsm = advert.securePsm.takeIf { it > 0 },
            insecurePsm = advert.insecurePsm.takeIf { it > 0 },
            ble = true,
            supportsL2cap = advert.supportsL2cap,
            supportsGatt = advert.supportsGatt,
            supportsRfcomm = advert.supportsRfcomm,
        )
        scanDevices[device.address] = device
        discovered[device.address] = info
        host.onBleDevice(info)
    }

    // ------------------------------------------------------------------ dialing

    fun connect(request: BtDeviceInfo) {
        if (!BtPermissions.canConnect(appContext)) {
            host.onError("缺少蓝牙连接权限")
            return
        }
        if (!runCatching { adapter?.isEnabled == true }.getOrDefault(false)) {
            host.onError("蓝牙未开启")
            return
        }
        val existing = active
        if (existing != null) {
            if (existing.peer.address.equals(request.address, ignoreCase = true)) return
            disconnect("切换到其他设备")
        }
        connectGeneration.incrementAndGet()
        val generation = connectGeneration.get()
        lastHandshakeError = null
        connecting = true
        updatePhase(ConnectionPhase.CONNECTING)
        host.onProgress("准备连接 ${request.displayName}…")
        pool.execute { runLadder(request, generation) }
    }

    private fun runLadder(request: BtDeviceInfo, generation: Int) {
        var info = request
        var bleReady = info.ble
        if (!bleReady) {
            // A paired device is usually remembered without its advertisement data. A short
            // scan first is faster than walking three RFCOMM dials that a BLE-only watch
            // cannot answer; if nothing advertises, classic RFCOMM below is still tried.
            host.onProgress("正在快速搜索手表广播…")
            val found = waitForBleDevice(info.address, 2_500L)
            if (found != null) {
                info = found
                bleReady = true
            }
        }
        val queue = ArrayDeque<Attempt>()
        if (bleReady) queue.addAll(bleAttempts(info))
        queue.addAll(rfcommAttempts(info))
        if (queue.isEmpty()) {
            host.onProgress("正在搜索手表的 BLE 广播…")
            val found = waitForBleDevice(info.address, BtConstants.BLE_LOOKUP_TIMEOUT_MS)
            if (found != null) {
                info = found
                bleReady = true
                queue.addAll(bleAttempts(found))
            }
        }
        if (queue.isEmpty()) {
            connecting = false
            host.onError("没有可用通道：请先配对，或在手表打开「蓝牙传书」后搜索附近设备")
            updatePhase(if (listening) ConnectionPhase.LISTENING else ConnectionPhase.IDLE)
            return
        }
        val failures = mutableListOf<String>()
        var index = 0
        try {
            while (queue.isNotEmpty() && generation == connectGeneration.get()) {
                val attempt = queue.removeFirst()
                index++
                host.onProgress("第 $index 个通道：正在尝试 ${attempt.channel.label}…")
                val connection = try {
                    attempt.dial()
                } catch (error: Exception) {
                    Log.w(tag, "channel ${attempt.channel} failed", error)
                    null
                }
                if (connection != null) {
                    val won = addCandidate(connection, generation)
                    if (won) {
                        lastHandshakeError = null
                        host.onProgress("已通过 ${connection.channel.label} 连接")
                    }
                    // Either this channel won, another candidate won, or the dial was cancelled:
                    // in every case the ladder must stop instead of opening more channels.
                    if (won || active != null || generation != connectGeneration.get()) return
                }
                failures += attempt.channel.short
                if (queue.isEmpty() && !bleReady) {
                    bleReady = true
                    val found = waitForBleDevice(info.address, BtConstants.BLE_LOOKUP_TIMEOUT_MS)
                    if (found != null) {
                        info = found
                        queue.addAll(bleAttempts(found))
                    }
                }
            }
        } finally {
            if (generation == connectGeneration.get()) {
                connecting = false
                if (active == null) {
                    updatePhase(if (listening) ConnectionPhase.LISTENING else ConnectionPhase.IDLE)
                }
            }
        }
        if (generation != connectGeneration.get()) return
        val securityDetail = lastHandshakeError
        val reason = if (failures.isEmpty()) "连接已取消" else buildString {
            append("连接失败（").append(failures.joinToString("、")).append("）")
            if (securityDetail != null) append("：").append(securityDetail)
            append("。请确认手表已打开「蓝牙传书」并保持页面可见")
        }
        host.onError(reason)
    }

    private data class Attempt(val channel: LinkChannel, val dial: () -> PeerConnection?)

    private fun bleAttempts(info: BtDeviceInfo): List<Attempt> = buildList {
        if (info.supportsL2cap && (info.securePsm ?: 0) > 0) {
            add(Attempt(LinkChannel.BLE_L2CAP_SECURE) { dialL2cap(info, secure = true) })
        }
        if (info.supportsL2cap && (info.insecurePsm ?: 0) > 0) {
            add(Attempt(LinkChannel.BLE_L2CAP_INSECURE) { dialL2cap(info, secure = false) })
        }
        if (info.supportsGatt) {
            add(Attempt(LinkChannel.BLE_GATT) { dialGatt(info) })
        }
    }

    private fun rfcommAttempts(info: BtDeviceInfo): List<Attempt> {
        if (!info.bonded) return emptyList()
        return listOf(
            Attempt(LinkChannel.RFCOMM_SECURE) {
                dialRfcomm(info, BtConstants.SERVICE_UUID, secure = true)
            },
            Attempt(LinkChannel.RFCOMM_SPP) {
                dialRfcomm(info, BtConstants.SPP_UUID, secure = true)
            },
            Attempt(LinkChannel.RFCOMM_INSECURE) {
                dialRfcomm(info, BtConstants.SERVICE_UUID_INSECURE, secure = false)
            },
        )
    }

    /**
     * BLE connections must reuse the [BluetoothDevice] from the scan result: it carries the
     * remote address type (public / random / resolvable) that [BluetoothAdapter.getRemoteDevice]
     * cannot know. Using the wrong type is a classic "scanned but cannot connect" failure.
     */
    private fun resolveBleDevice(address: String): BluetoothDevice? {
        scanDevices[address]?.let { return it }
        scanDevices.entries.firstOrNull { it.key.equals(address, ignoreCase = true) }?.let { return it.value }
        return resolveClassicDevice(address)
    }

    /** Classic RFCOMM always talks to the public BD_ADDR, never to an LE random address. */
    private fun resolveClassicDevice(address: String): BluetoothDevice? = try {
        adapter?.getRemoteDevice(address)
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun dialL2cap(info: BtDeviceInfo, secure: Boolean): PeerConnection? {
        val psm = if (secure) info.securePsm ?: 0 else info.insecurePsm ?: 0
        if (psm <= 0) return null
        val device = resolveBleDevice(info.address) ?: return null
        val socket = try {
            if (secure) device.createL2capChannel(psm) else device.createInsecureL2capChannel(psm)
        } catch (error: Exception) {
            Log.w(tag, "L2CAP open failed secure=$secure psm=$psm", error)
            return null
        }
        val timedOut = AtomicBoolean(false)
        val cancel = armClose(BtConstants.L2CAP_TIMEOUT_MS, timedOut) { runCatching { socket.close() } }
        try {
            socket.connect()
        } catch (error: Exception) {
            Log.w(tag, "L2CAP connect failed secure=$secure psm=$psm", error)
            runCatching { socket.close() }
            return null
        } finally {
            cancel()
        }
        if (timedOut.get()) {
            runCatching { socket.close() }
            return null
        }
        val channel = if (secure) LinkChannel.BLE_L2CAP_SECURE else LinkChannel.BLE_L2CAP_INSECURE
        return handshake(SocketLinkStream(socket), channel, dialer = true)
    }

    private fun dialGatt(info: BtDeviceInfo): PeerConnection? {
        val device = resolveBleDevice(info.address) ?: return null
        val client = GattClientChannel(appContext, device) { message ->
            Log.i(tag, "GATT: $message")
        }
        if (!client.start()) {
            client.close()
            return null
        }
        val stream = try {
            client.awaitStream()
        } catch (_: InterruptedException) {
            client.close()
            return null
        }
        if (stream == null) {
            Log.w(tag, "GATT stream unavailable: ${client.problem()}")
            client.close()
            return null
        }
        return handshake(stream, LinkChannel.BLE_GATT, dialer = true)
    }

    private fun dialRfcomm(info: BtDeviceInfo, service: UUID, secure: Boolean): PeerConnection? {
        val localAdapter = adapter ?: return null
        val device = resolveClassicDevice(info.address) ?: return null
        runCatching { localAdapter.cancelDiscovery() }
        val socket: BluetoothSocket = try {
            if (secure) device.createRfcommSocketToServiceRecord(service)
            else device.createInsecureRfcommSocketToServiceRecord(service)
        } catch (error: Exception) {
            Log.w(tag, "RFCOMM create failed ${service.toString().take(8)}", error)
            return null
        }
        val timedOut = AtomicBoolean(false)
        val cancel = armClose(BtConstants.RFCOMM_TIMEOUT_MS, timedOut) { runCatching { socket.close() } }
        try {
            socket.connect()
        } catch (error: Exception) {
            Log.w(tag, "RFCOMM connect failed ${service.toString().take(8)}", error)
            runCatching { socket.close() }
            return null
        } finally {
            cancel()
        }
        if (timedOut.get()) {
            runCatching { socket.close() }
            return null
        }
        val channel = when {
            service == BtConstants.SPP_UUID -> LinkChannel.RFCOMM_SPP
            secure -> LinkChannel.RFCOMM_SECURE
            else -> LinkChannel.RFCOMM_INSECURE
        }
        return handshake(SocketLinkStream(socket), channel, dialer = true)
    }

    // ------------------------------------------------------------------ handshake

    private fun handshake(stream: LinkStream, channel: LinkChannel, dialer: Boolean): PeerConnection? {
        val timedOut = AtomicBoolean(false)
        val cancel = armClose(BtConstants.HANDSHAKE_TIMEOUT_MS, timedOut) { runCatching { stream.close() } }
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
                    identity.signAuth(PeerAuth.transcript(BtConstants.ROLE_DIALER, identity.deviceId, it))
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
                        authSig = identity.signAuth(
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
                    sign = { identity.signAuth(it) },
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
                Log.w(tag, "legacy plaintext peer ${remote.deviceId} on ${channel.short}: manual accept only")
            } else {
                Log.i(
                    tag,
                    "secure session ${secure.sessionId} with ${remote.deviceId} on ${channel.short} " +
                        "(app=encrypted, link=${channel.transportSecurity.label})",
                )
            }
            return PeerConnection(
                stream = stream,
                peer = peer,
                key = key,
                dialer = dialer,
                channel = channel,
                security = security,
                secureSession = secure,
            )
        } catch (error: Exception) {
            Log.w(tag, "handshake failed on $channel: ${error.message}")
            // 只有主动拨号才代表用户这次操作；被动接入的失败不能覆盖它。
            if (dialer && error is BtProtocolException) lastHandshakeError = error.message
            runCatching { stream.close() }
            return null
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

    /** 用户接受文件/显式确认后，把当前身份从“未确认”提升为可信。 */
    fun trustCurrentPeer(): Boolean {
        val current = active ?: return false
        if (current.security == PeerSecurity.LEGACY) return false
        if (!peers.trust(current.peer.deviceId)) return false
        current.markTrusted()
        return true
    }

    fun revokePeer(deviceId: String): Boolean {
        val revoked = peers.revoke(deviceId)
        if (revoked && active?.peer?.deviceId == deviceId) disconnect("已撤销该设备的信任")
        return revoked
    }

    fun isPeerTrusted(deviceId: String): Boolean = peers.isTrusted(deviceId)

    // ------------------------------------------------------------------ accept & arbitration

    private fun acceptLoop(server: BluetoothServerSocket, channel: LinkChannel) {
        while (!stopping && listening) {
            val socket = try {
                server.accept()
            } catch (_: IOException) {
                break
            } catch (_: SecurityException) {
                break
            }
            pool.execute {
                val connection = handshake(SocketLinkStream(socket), channel, dialer = false)
                if (connection == null) runCatching { socket.close() }
                else addCandidate(connection, null)
            }
        }
    }

    private fun onGattStream(stream: GattStream) {
        pool.execute {
            val connection = handshake(stream, LinkChannel.BLE_GATT, dialer = false)
            if (connection != null) addCandidate(connection, null)
        }
    }

    private fun addCandidate(connection: PeerConnection, generation: Int?): Boolean {
        synchronized(lock) {
            if (stopping || (generation != null && generation != connectGeneration.get())) {
                connection.close()
                return false
            }
            pending.add(connection)
            updatePhaseIfNeededLocked()
        }
        try {
            Thread.sleep(BtConstants.SETTLE_MS)
        } catch (_: InterruptedException) {
            // Fall through and let settle decide.
        }
        settlePending()
        return synchronized(lock) { active === connection }
    }

    private fun settlePending() {
        var winner: PeerConnection? = null
        val losers = mutableListOf<PeerConnection>()
        var empty = false
        synchronized(lock) {
            if (pending.isEmpty()) {
                empty = true
            } else {
                val index = chooseBest(pending)
                val pick = pending[index]
                val rest = pending.filterIndexed { i, _ -> i != index }
                pending.clear()
                val current = active
                if (current == null) {
                    active = pick
                    winner = pick
                    losers += rest
                } else if (current.isOpen && (!host.canReplaceActive() || !prefersNew(pick, current))) {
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
        }
        if (empty) {
            updatePhaseIfNeeded()
            return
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

    private fun chooseBest(list: List<PeerConnection>): Int {
        var best = 0
        for (index in 1 until list.size) {
            val candidate = list[index]
            val current = list[best]
            val compare = candidate.key.compareTo(current.key)
            if (compare < 0 || (compare == 0 && candidate.channel.rank < current.channel.rank)) best = index
        }
        return best
    }

    private fun prefersNew(candidate: PeerConnection, current: PeerConnection): Boolean {
        val compare = candidate.key.compareTo(current.key)
        return compare < 0 || (compare == 0 && candidate.channel.rank < current.channel.rank)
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
                    host.onDisconnected("${connection.channel.label} 连接已断开")
                }
            },
        )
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

    // ------------------------------------------------------------------ advertising

    private fun startAdvertising(securePsm: Int, insecurePsm: Int, caps: Int) {
        val advertiser = runCatching { adapter?.bluetoothLeAdvertiser }.getOrNull() ?: return
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .build()
        val payload = AdvertiseData.Builder()
            .addServiceData(
                ParcelUuid(BtConstants.SERVICE_UUID),
                AdvertCodec.encode(securePsm, insecurePsm, caps),
            )
            .setIncludeDeviceName(false)
            .build()
        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                Log.i(tag, "advertising psm=$securePsm/$insecurePsm caps=$caps")
            }

            override fun onStartFailure(errorCode: Int) {
                Log.w(tag, "advertise failed: $errorCode")
                host.onError("BLE 广播失败（$errorCode），对方无法搜索到这台设备")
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

    // ------------------------------------------------------------------ state

    private fun armClose(timeoutMs: Long, fired: AtomicBoolean, close: () -> Unit): () -> Unit {
        val cancelled = AtomicBoolean(false)
        val thread = Thread({
            try {
                Thread.sleep(timeoutMs)
            } catch (_: InterruptedException) {
                return@Thread
            }
            if (cancelled.get()) return@Thread
            if (fired.compareAndSet(false, true)) {
                runCatching { close() }
            }
        }, "srbt-timeout")
        thread.isDaemon = true
        thread.start()
        return { cancelled.set(true) }
    }

    private fun updatePhase(next: ConnectionPhase) {
        phase = next
        host.onPhase(next, active?.peer)
    }

    private fun updatePhaseIfNeeded() {
        val next = when {
            active != null -> ConnectionPhase.CONNECTED
            pending.isNotEmpty() || connecting -> ConnectionPhase.HANDSHAKING
            listening -> ConnectionPhase.LISTENING
            else -> ConnectionPhase.IDLE
        }
        updatePhase(next)
    }

    private fun updatePhaseIfNeededLocked() {
        if (active != null) phase = ConnectionPhase.CONNECTED
        else if (pending.isNotEmpty() || connecting) phase = ConnectionPhase.HANDSHAKING
        else if (listening) phase = ConnectionPhase.LISTENING
        else phase = ConnectionPhase.IDLE
    }
}
