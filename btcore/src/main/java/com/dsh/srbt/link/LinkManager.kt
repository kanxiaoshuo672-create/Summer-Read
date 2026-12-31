package com.dsh.srbt.link

import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.BtDeviceInfo
import com.dsh.srbt.model.BtIdentity
import com.dsh.srbt.model.BtPeer
import com.dsh.srbt.model.BtPermissions
import com.dsh.srbt.model.LinkState
import com.dsh.srbt.security.BtHandshakeIdentity
import com.dsh.srbt.security.HandshakeManager
import com.dsh.srbt.security.HandshakeOutcome
import com.dsh.srbt.security.PeerRegistry
import com.dsh.srbt.security.SharedPreferencesPeerStore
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
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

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

        /** 默认实现保持旧宿主兼容；新宿主可读取真实关闭原因。 */
        fun onDisconnected(reason: String, info: LinkCloseInfo) {
            onDisconnected(reason)
        }
        fun onError(message: String)
        fun onProgress(message: String)
        fun canReplaceActive(): Boolean
        fun onBleDevice(device: BtDeviceInfo)
    }

    private val appContext = context.applicationContext
    private val tag = "SummerLink"

    /** 每个监听 socket 一个常驻接受线程（最多 2 个 L2CAP + 2 个 RFCOMM）。 */
    private val acceptPool = Executors.newFixedThreadPool(4) { runnable ->
        Thread(runnable, "srbt-accept").apply { isDaemon = true }
    }

    /**
     * 拨号与握手的工作线程有界：旧实现用 CachedThreadPool，持续拒绝/重连时会无限
     * 建线程。队列满时拒绝新任务并关闭 socket，而不是继续堆积。
     */
    private val workPool = ThreadPoolExecutor(
        1,
        6,
        30L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(16),
    ) { runnable -> Thread(runnable, "srbt-work").apply { isDaemon = true } }

    private val handshakeManager = HandshakeManager(
        identity = BtHandshakeIdentity(identity),
        peers = peers,
        warn = { Log.w(tag, it) },
        info = { Log.i(tag, it) },
    )

    /** 每种物理通道只负责建链；握手、仲裁、读线程都在其它层。 */
    private val transports: Map<LinkChannel, LinkTransport> = listOf(
        L2capTransport(LinkChannel.BLE_L2CAP_SECURE, secure = true, ::resolveBleDevice),
        L2capTransport(LinkChannel.BLE_L2CAP_INSECURE, secure = false, ::resolveBleDevice),
        GattTransport(appContext, ::resolveBleDevice),
        RfcommTransport(
            LinkChannel.RFCOMM_SECURE,
            BtConstants.SERVICE_UUID,
            secure = true,
            { adapter },
            ::resolveClassicDevice,
        ),
        RfcommTransport(
            LinkChannel.RFCOMM_SPP,
            BtConstants.SPP_UUID,
            secure = true,
            { adapter },
            ::resolveClassicDevice,
        ),
        RfcommTransport(
            LinkChannel.RFCOMM_INSECURE,
            BtConstants.SERVICE_UUID_INSECURE,
            secure = false,
            { adapter },
            ::resolveClassicDevice,
        ),
    ).associateBy { it.channel }
    private val lock = Any()
    private val l2capServers = mutableListOf<Pair<BluetoothServerSocket, LinkChannel>>()
    private val rfcommServers = mutableListOf<Pair<BluetoothServerSocket, LinkChannel>>()

    /** BLE devices from the latest scan, including the [BluetoothDevice] with its address type. */
    private val scanDevices = ConcurrentHashMap<String, BluetoothDevice>()
    private val discovered = ConcurrentHashMap<String, BtDeviceInfo>()

    private val connections = ConnectionCoordinator(
        host = host,
        listening = { listening },
        accepting = { !stopping },
        log = { Log.w(tag, it) },
    )

    @Volatile private var gattServer: GattServerChannel? = null
    @Volatile private var securePsm = 0
    @Volatile private var insecurePsm = 0
    @Volatile private var caps = 0
    @Volatile private var listening = false
    /** 最近一次主动拨号握手失败的原因；只用于把安全失败如实告诉用户。 */
    @Volatile private var lastHandshakeError: String? = null
    @Volatile private var scanning = false
    @Volatile private var stopping = false
    @Volatile private var advertiseCallback: AdvertiseCallback? = null
    @Volatile private var scanCallback: ScanCallback? = null

    val isListening: Boolean get() = listening
    val isScanning: Boolean get() = scanning
    val current: PeerConnection? get() = connections.active
    val currentPhase: ConnectionPhase get() = connections.phase
    /** 仅供同模块的诊断/测试读取的连接状态机快照。 */
    internal val linkState: LinkState get() = connections.state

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
        l2capServers.toList().forEach { (server, channel) -> acceptPool.execute { acceptLoop(server, channel) } }
        rfcommServers.toList().forEach { (server, channel) -> acceptPool.execute { acceptLoop(server, channel) } }
        Log.i(tag, "listening channels=${describeChannels()} psm=$securePsm/$insecurePsm")
        connections.refreshPhase()
        return true
    }

    fun stopListening() {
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
        }
        connections.closePending("已停止等待连接")
        connections.refreshPhase()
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
                connections.markScanning(false)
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
            connections.markScanning(true)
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
        connections.markScanning(false)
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
        val existing = current
        if (existing != null) {
            if (existing.peer.address.equals(request.address, ignoreCase = true)) return
            disconnect("切换到其他设备")
        }
        val generation = connections.beginConnect()
        lastHandshakeError = null
        host.onProgress("准备连接 ${request.displayName}…")
        try {
            workPool.execute { runLadder(request, generation) }
        } catch (_: RejectedExecutionException) {
            Log.w(tag, "connect rejected: worker pool saturated")
            connections.finishConnect(generation)
            host.onError("连接任务繁忙，请稍后重试")
        }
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
        val queue = ArrayDeque(TransportSelector.select(info, bleReady))
        if (queue.isEmpty()) {
            host.onProgress("正在搜索手表的 BLE 广播…")
            val found = waitForBleDevice(info.address, BtConstants.BLE_LOOKUP_TIMEOUT_MS)
            if (found != null) {
                info = found
                bleReady = true
                queue.addAll(TransportSelector.select(found, bleReady = true).filter { it.ble })
            }
        }
        if (queue.isEmpty()) {
            connections.finishConnect(generation)
            host.onError("没有可用通道：请先配对，或在手表打开「蓝牙传书」后搜索附近设备")
            return
        }
        val failures = mutableListOf<String>()
        var index = 0
        try {
            while (queue.isNotEmpty() && connections.isCurrent(generation)) {
                val channel = queue.removeFirst()
                val transport = transports[channel]
                if (transport == null) {
                    failures += channel.short
                    continue
                }
                index++
                host.onProgress("第 $index 个通道：正在尝试 ${channel.label}…")
                val connection = try {
                    when (val opened = transport.open(info)) {
                        is LinkOpenResult.Connected ->
                            openConnection(opened.stream, channel, dialer = true)
                        is LinkOpenResult.Failed -> {
                            Log.w(tag, "channel $channel failed: ${opened.reason}", opened.cause)
                            null
                        }
                    }
                } catch (error: Exception) {
                    Log.w(tag, "channel $channel failed", error)
                    null
                }
                if (connection != null) {
                    val won = connections.addCandidate(connection, generation)
                    if (won) {
                        lastHandshakeError = null
                        host.onProgress("已通过 ${connection.channel.label} 连接")
                    }
                    // Either this channel won, another candidate won, or the dial was cancelled:
                    // in every case the ladder must stop instead of opening more channels.
                    if (won || current != null || !connections.isCurrent(generation)) return
                }
                failures += channel.short
                if (queue.isEmpty() && !bleReady) {
                    bleReady = true
                    val found = waitForBleDevice(info.address, BtConstants.BLE_LOOKUP_TIMEOUT_MS)
                    if (found != null) {
                        info = found
                        queue.addAll(TransportSelector.select(found, bleReady = true).filter { it.ble })
                    }
                }
            }
        } finally {
            connections.finishConnect(generation)
        }
        if (!connections.isCurrent(generation)) return
        val securityDetail = lastHandshakeError
        val reason = if (failures.isEmpty()) "连接已取消" else buildString {
            append("连接失败（").append(failures.joinToString("、")).append("）")
            if (securityDetail != null) append("：").append(securityDetail)
            append("。请确认手表已打开「蓝牙传书」并保持页面可见")
        }
        host.onError(reason)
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

    // ------------------------------------------------------------------ handshake

    /** 握手与安全会话由 [HandshakeManager] 负责；这里只把失败原因转成用户提示。 */
    private fun openConnection(stream: LinkStream, channel: LinkChannel, dialer: Boolean): PeerConnection? =
        when (val outcome = handshakeManager.handshake(stream, channel, dialer)) {
            is HandshakeOutcome.Open -> outcome.connection
            is HandshakeOutcome.Rejected -> {
                if (outcome.reportToUser) lastHandshakeError = outcome.reason
                null
            }
        }

    /**
     * 文件传输开始/结束：只更新连接状态机（CONNECTED ↔ TRANSFERRING），
     * 对外的 [ConnectionPhase] 仍是 CONNECTED，不改变用户可见文案。
     */
    fun setTransferActive(active: Boolean) = connections.markTransferActive(active)

    /** 自动重连排队/取消/成功：状态机记录 RECONNECTING，不改写对外 phase。 */
    fun setReconnecting(reconnecting: Boolean) = connections.markReconnecting(reconnecting)

    /** 用户接受文件/显式确认后，把当前身份从“未确认”提升为可信。 */
    fun trustCurrentPeer(): Boolean {
        val connection = current ?: return false
        if (connection.security == PeerSecurity.LEGACY) return false
        if (!peers.trust(connection.peer.deviceId)) return false
        connection.markTrusted()
        return true
    }

    fun revokePeer(deviceId: String): Boolean {
        val revoked = peers.revoke(deviceId)
        if (revoked && current?.peer?.deviceId == deviceId) disconnect("已撤销该设备的信任")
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
            val stream = SocketLinkStream(socket)
            if (!submitHandshake(stream, channel)) runCatching { socket.close() }
        }
    }

    private fun onGattStream(stream: GattStream) {
        submitHandshake(stream, LinkChannel.BLE_GATT)
    }

    /**
     * 被动接入的握手放到有界工作池；池满时直接关闭流，不无限等待也不建新线程。
     */
    private fun submitHandshake(stream: LinkStream, channel: LinkChannel): Boolean =
        try {
            workPool.execute {
                val connection = openConnection(stream, channel, dialer = false)
                if (connection == null) runCatching { stream.close() }
                else connections.addCandidate(connection, null)
            }
            true
        } catch (_: RejectedExecutionException) {
            Log.w(tag, "handshake rejected: worker pool saturated on $channel")
            false
        }

    fun disconnect(reason: String = "已断开连接") {
        connections.disconnect(reason)
    }

    fun shutdown() {
        stopping = true
        disconnect("应用已关闭")
        stopScan()
        stopListening()
        acceptPool.shutdownNow()
        workPool.shutdownNow()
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

}
