package com.dsh.srbt

import com.dsh.srbt.link.BtProtocolException
import com.dsh.srbt.link.ConnectionPhase
import com.dsh.srbt.link.Frame
import com.dsh.srbt.link.LinkManager
import com.dsh.srbt.link.PeerConnection
import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.BtDeviceInfo
import com.dsh.srbt.model.BtIdentity
import com.dsh.srbt.model.BtPeer
import com.dsh.srbt.model.BtPermissions
import com.dsh.srbt.model.ListenerRegistry
import com.dsh.srbt.model.MessageType
import com.dsh.srbt.model.Messages
import com.dsh.srbt.model.TaskState
import com.dsh.srbt.model.TextMessage
import com.dsh.srbt.model.TransferAcceptPolicy
import com.dsh.srbt.model.TransferTask
import com.dsh.srbt.transfer.FileTransferManager
import com.dsh.srbt.transfer.TaskStore
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * 进程级蓝牙门面：发现、链路管理、文件传输的唯一所有者。
 *
 * ## 状态机
 * ```
 * IDLE ──startListening()──► LISTENING ──peer connect──► CONNECTING ──► HANDSHAKING ──► CONNECTED
 *   ▲                              │                                                   │
 *   └──────── stopListening()/disconnect() ◄───────────────────────────────────────────┘
 * ```
 * - 连接阶段由 [LinkManager] 推进；[EngineState.phase] 是只读快照，UI 不应自行推断。
 * - 连接断开后只有在存在未完成任务且用户没有手动断开时才自动重连（最多
 *   [BtConstants.RECONNECT_ATTEMPTS] 次），手动断开/蓝牙关闭会取消重连。
 * - 扫描与连接互斥：连接建立前会停止扫描；BLE 广播匹配到 pending 地址时才自动连接。
 *
 * ## 通道回退
 * 对端按 [LinkChannel.rank] 从高到低尝试（L2CAP → RFCOMM → BLE GATT），
 * 只有上层通道打开失败才降级；已经建立的连接不会被新通道静默替换，
 * 除非没有进行中的文件传输（[LinkManager.Host.canReplaceActive]）。
 * 每条通道的安全等级见 [PeerConnection.security]，旧版明文连接不允许自动续传。
 *
 * ## 线程模型
 * - [LinkManager]/[FileTransferManager] 的回调运行在各自 IO/调度线程；
 *   [Listener] 通知是同步的，可能来自任意后台线程，UI 必须自行切主线程。
 * - [scheduler] 是单线程守护调度器，承载扫描超时与重连退避；不要在回调里阻塞它。
 * - [state]/[prefs] 的共享字段用 `@Volatile` 或 [synchronized] 保护；监听器集合
 *   由 [ListenerRegistry] 负责线程安全。
 */
class BtEngine private constructor(context: Context) {
    interface Listener {
        fun onStateChanged(state: EngineState) {}
        fun onDevicesChanged(devices: List<BtDeviceInfo>) {}
        fun onTasksChanged(tasks: List<TransferTask>) {}
        fun onTextMessage(message: TextMessage, from: BtPeer?) {}
        fun onOffer(task: TransferTask) {}
        fun onNotice(message: String) {}
    }

    data class EngineState(
        val adapterAvailable: Boolean = false,
        val adapterEnabled: Boolean = false,
        val listening: Boolean = false,
        val scanning: Boolean = false,
        val phase: ConnectionPhase = ConnectionPhase.IDLE,
        val peer: BtPeer? = null,
        val localName: String = "",
        val lastError: String? = null,
        /** Label of the transport carrying the active connection, e.g. "BLE GATT". */
        val channel: String? = null,
        /** Transports this device currently accepts connections on. */
        val channels: String = "",
        /** "设备已认证 · 加密" / "加密会话 · 身份未确认" / "旧版未加密"；没有连接时为 null。 */
        val security: String? = null,
    )

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("srbt_engine", Context.MODE_PRIVATE)
    val identity = BtIdentity(appContext)
    val store = TaskStore(appContext)
    private val listeners = ListenerRegistry<Listener>()
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "srbt-sched").apply { isDaemon = true }
    }
    private val discovered = java.util.concurrent.ConcurrentHashMap<String, BtDeviceInfo>()
    private val lastMessages = java.util.ArrayDeque<TextMessage>()
    private val pendingOffers = java.util.concurrent.ConcurrentHashMap<String, TransferTask>()

    @Volatile private var state = EngineState(localName = identity.displayName)
    @Volatile private var receiverRegistered = false
    @Volatile private var reconnectAttempts = 0
    @Volatile private var scanStopTask: java.util.concurrent.ScheduledFuture<*>? = null
    @Volatile private var reconnectFuture: java.util.concurrent.ScheduledFuture<*>? = null
    @Volatile private var lastPeerAddress: String? = prefs.getString("lastPeerAddress", null)
    @Volatile private var manualDisconnect = false
    @Volatile private var scanToken = 0
    @Volatile private var pendingBleAddress: String? = null
    @Volatile private var pendingBleName: String? = null
    @Volatile private var pendingAutoConnect = false

    private val transferCallbacks = TransferCallbacks()
    private val fileManager: FileTransferManager = FileTransferManager(appContext, identity, store, transferCallbacks)

    /** Set by the host app to move a verified temp file into its library. */
    @Volatile var publishCallback: ((TransferTask, File) -> FileTransferManager.PublishResult)? = null

    private val linkHost = LinkHost()
    private val connections: LinkManager = LinkManager(appContext, identity, linkHost)

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val enabled = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR) ==
                        BluetoothAdapter.STATE_ON
                    updateState { it.copy(adapterEnabled = enabled) }
                    if (!enabled) {
                        pendingOffers.clear()
                        connections.disconnect("蓝牙已关闭")
                        fileManager.unbind()
                    } else if (prefs.getBoolean("wantListening", false)) {
                        reconnectAttempts = 0
                        connections.startListening()
                        scheduleReconnect()
                    }
                }
                BluetoothDevice.ACTION_FOUND -> {
                    val device = deviceExtra(intent) ?: return
                    val name = runCatching { device.name }.getOrNull()
                    val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE)
                        .takeIf { it != Short.MIN_VALUE }?.toInt()
                    val bonded = runCatching { device.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)
                    if (!discovered.containsKey(device.address)) {
                        discovered[device.address] = BtDeviceInfo(device.address, name, bonded, rssi)
                        notifyDevices()
                    }
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    updateState { it.copy(scanning = false) }
                    notifyDevices()
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> notifyDevices()
                BluetoothDevice.ACTION_UUID -> {
                    val device = deviceExtra(intent)
                    val uuids = uuidArray(intent)?.mapNotNull { it?.uuid }
                    Log.i("SummerBT", "SDP ${device?.address}: ${uuids?.joinToString()}")
                    val ours = BtConstants.SERVICE_UUID
                    val spp = BtConstants.SPP_UUID
                    val short = uuids?.joinToString(",") { it.toString().take(8) }.orEmpty()
                    val text = when {
                        uuids.isNullOrEmpty() ->
                            "SDP 未返回服务：手表可能未监听，或只支持 BLE"
                        ours in uuids && spp in uuids ->
                            "SDP 已发现 SummerRead 与经典 SPP，可以连接"
                        ours in uuids ->
                            "SDP 已发现 SummerRead 服务，可以连接"
                        spp in uuids ->
                            "SDP 只发现经典 SPP，手表端 SummerRead 未监听"
                        else ->
                            "SDP 未发现 SummerRead/SPP（${uuids.size} 项），可能只支持 BLE"
                    }
                    notice(if (short.isEmpty()) text else "$text [$short]")
                }
            }
        }
    }

    init {
        registerReceiver()
        val adapter = BtPermissions.adapter(appContext)
        val enabled = adapter != null && runCatching { adapter.isEnabled }.getOrDefault(false)
        updateState {
            it.copy(
                adapterAvailable = adapter != null,
                adapterEnabled = enabled,
                listening = false,
                localName = identity.displayName,
            )
        }
        fileManager.autoAccept = prefs.getBoolean("autoAccept", false)
        maybeAutoResumeOnStart()
    }

    fun addListener(listener: Listener) {
        listeners.add(listener)
        listener.onStateChanged(state)
        listener.onDevicesChanged(devices())
        listener.onTasksChanged(store.all())
        pendingOffers.values.toList().forEach { listener.onOffer(it) }
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun snapshot(): EngineState = state

    fun tasks(): List<TransferTask> = store.all()

    fun recentMessages(): List<TextMessage> = synchronized(lastMessages) { lastMessages.toList() }

    fun devices(): List<BtDeviceInfo> {
        val paired = pairedDevices().associateBy { it.address }
        val merged = LinkedHashMap<String, BtDeviceInfo>()
        paired.values.forEach { merged[it.address] = it }
        discovered.values.forEach { found ->
            val old = merged[found.address]
            merged[found.address] = if (old != null) old.copy(
                rssi = found.rssi ?: old.rssi,
                name = found.name ?: old.name,
                securePsm = found.securePsm ?: old.securePsm,
                insecurePsm = found.insecurePsm ?: old.insecurePsm,
                ble = found.ble || old.ble,
                supportsL2cap = found.supportsL2cap || old.supportsL2cap,
                supportsGatt = found.supportsGatt || old.supportsGatt,
                supportsRfcomm = found.supportsRfcomm || old.supportsRfcomm,
            ) else found
        }
        return merged.values.sortedWith(
            compareByDescending<BtDeviceInfo> { it.bonded }.thenBy { it.name ?: it.address },
        )
    }

    @SuppressLint("MissingPermission")
    fun pairedDevices(): List<BtDeviceInfo> {
        if (!BtPermissions.canConnect(appContext)) return emptyList()
        val adapter = BtPermissions.adapter(appContext) ?: return emptyList()
        return try {
            adapter.bondedDevices.orEmpty().mapNotNull { device ->
                BtDeviceInfo(device.address, runCatching { device.name }.getOrNull(), true)
            }
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    fun scan(): Boolean {
        if (!BtPermissions.canScan(appContext)) {
            notice(BtPermissions.humanMessage(BtPermissions.missingForScan(appContext)))
            return false
        }
        if (!isAdapterEnabled()) {
            notice("请先开启蓝牙")
            return false
        }
        scanToken++
        val token = scanToken
        discovered.values.removeAll { it.securePsm == null && it.insecurePsm == null && it.ble }
        if (!connections.startScan()) {
            updateState { it.copy(scanning = false) }
            return false
        }
        updateState { it.copy(scanning = true, lastError = null) }
        scanStopTask?.cancel(false)
        scanStopTask = scheduler.schedule({
            if (token == scanToken) {
                connections.stopScan()
                updateState { it.copy(scanning = false) }
                if (pendingBleAddress != null) {
                    pendingBleAddress = null
                    pendingAutoConnect = false
                    notice("没有搜索到手表的 BLE 服务，请确认手表已打开蓝牙传书")
                }
            }
        }, 15, TimeUnit.SECONDS)
        notifyDevices()
        return true
    }

    fun cancelScan() {
        scanToken++
        pendingBleAddress = null
        pendingBleName = null
        pendingAutoConnect = false
        connections.stopScan()
        updateState { it.copy(scanning = false) }
        notifyDevices()
    }

    fun startListening(): Boolean {
        manualDisconnect = false
        val ok = connections.startListening()
        if (ok) {
            prefs.edit().putBoolean("wantListening", true).apply()
            updateState {
                it.copy(
                    listening = true,
                    lastError = null,
                    channels = connections.describeChannels(),
                )
            }
        }
        notifyDevices()
        return ok
    }

    fun stopListening() {
        connections.stopListening()
        prefs.edit().putBoolean("wantListening", false).apply()
        updateState { it.copy(listening = false, channels = "") }
    }

    fun wantsListening(): Boolean = prefs.getBoolean("wantListening", false)

    fun connect(address: String) {
        manualDisconnect = false
        val known = discovered[address] ?: devices().firstOrNull { it.address.equals(address, ignoreCase = true) }
        val info = known ?: BtDeviceInfo(address, null, bonded = isBonded(address))
        connections.connect(info)
    }

    fun describeBle(address: String): String? {
        val info = discovered[address] ?: devices().firstOrNull { it.address.equals(address, ignoreCase = true) }
        if (info != null && info.ble) {
            val text = describeText(info)
            notice(text)
            return text
        }
        pendingBleAddress = address
        pendingBleName = info?.name
        pendingAutoConnect = false
        if (!connections.isScanning) scan()
        notice("正在搜索手表的多通道广播…")
        return null
    }

    private fun describeText(info: BtDeviceInfo): String {
        val parts = mutableListOf<String>()
        if ((info.securePsm ?: 0) > 0 || (info.insecurePsm ?: 0) > 0) {
            parts += "L2CAP ${info.securePsm ?: 0}/${info.insecurePsm ?: 0}"
        }
        if (info.supportsGatt) parts += "GATT"
        if (info.supportsRfcomm) parts += "RFCOMM"
        return if (parts.isEmpty()) "未发现可用通道" else "可用通道：" + parts.joinToString(" + ")
    }

    private fun isBonded(address: String): Boolean = try {
        BtPermissions.adapter(appContext)?.getRemoteDevice(address)?.bondState == BluetoothDevice.BOND_BONDED
    } catch (_: Exception) {
        false
    }

    fun disconnect() {
        manualDisconnect = true
        reconnectFuture?.cancel(false)
        reconnectFuture = null
        connections.disconnect("已断开连接")
    }

    fun setDisplayName(name: String) {
        identity.displayName = name
        updateState { it.copy(localName = identity.displayName) }
    }

    fun setReceiveSizeLimit(limit: (String) -> Long) {
        fileManager.sizeLimit = limit
    }

    fun setAutoAccept(enabled: Boolean) {
        prefs.edit().putBoolean("autoAccept", enabled).apply()
        fileManager.autoAccept = enabled
    }

    fun autoAccept(): Boolean = prefs.getBoolean("autoAccept", false)

    fun sendText(text: String): Boolean {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > BtConstants.MAX_TEXT_BYTES) {
            notice("消息太长")
            return false
        }
        val connection = connections.current ?: run {
            notice("尚未连接设备")
            return false
        }
        return connection.send(
            MessageType.TEXT,
            Messages.encodeText(TextMessage(UUID.randomUUID().toString(), text, System.currentTimeMillis())),
        )
    }

    fun enqueueFiles(files: List<File>) {
        fileManager.enqueueFiles(files)
    }

    /** 把 Summer Read 生成的备份 ZIP 加入发送队列；其他 ZIP 不会被接收端当成备份。 */
    fun enqueueBackup(file: File) {
        fileManager.enqueueBackup(file)
    }

    fun enqueueUris(uris: List<Uri>) {
        fileManager.enqueueUris(uris)
    }

    fun acceptOffer(taskId: String) {
        pendingOffers.remove(taskId)
        val task = store.findReceive(taskId)
        val current = connections.current
        if (task == null || !TransferAcceptPolicy.canAccept(task, current?.peer?.deviceId)) {
            // 通知/任务可能来自已经断开的旧设备。不能因为用户点了旧按钮就把当前
            // 连接升级为受信设备。
            notice("该文件报价已失效，请让发送方重新发送")
            return
        }
        // 用户手动接受文件即视为确认当前设备身份；旧版 legacy 无法提升。
        connections.trustCurrentPeer()
        fileManager.acceptOffer(taskId, true)
    }

    /** 当前连接若是未确认的新身份，用户可在界面上显式确认。 */
    fun trustCurrentPeer(): Boolean = connections.trustCurrentPeer()

    /** 撤销设备信任；若正是当前连接会立即断开。 */
    fun revokePeer(deviceId: String): Boolean = connections.revokePeer(deviceId)

    fun rejectOffer(taskId: String, reason: String = "接收方拒绝") {
        pendingOffers.remove(taskId)
        fileManager.acceptOffer(taskId, false, reason)
    }

    fun cancelTask(taskId: String) = fileManager.cancelTask(taskId)

    /** 删除一条已结束的传输记录；进行中的任务返回 false。 */
    fun deleteTask(taskId: String): Boolean {
        if (!fileManager.deleteTask(taskId)) return false
        pendingOffers.remove(taskId)
        notifyTasks()
        return true
    }

    fun pauseTask(taskId: String) = fileManager.pauseTask(taskId)

    fun retryTask(taskId: String) = fileManager.retryTask(taskId)

    /** Fetches the remote SDP UUIDs so the UI can tell RFCOMM/SPP support from a raw timeout. */
    fun fetchUuids(address: String): Boolean {
        if (!BtPermissions.canConnect(appContext)) {
            notice("缺少蓝牙连接权限")
            return false
        }
        return try {
            val device = BtPermissions.adapter(appContext)?.getRemoteDevice(address)
                ?: return false
            val started = device.fetchUuidsWithSdp()
            if (!started) notice("无法发起 SDP 查询")
            else notice("正在查询手表蓝牙服务…")
            started
        } catch (_: SecurityException) {
            notice("蓝牙权限被拒绝")
            false
        } catch (_: IllegalArgumentException) {
            notice("设备地址无效")
            false
        }
    }

    fun createBond(address: String): Boolean {
        if (!BtPermissions.canConnect(appContext)) {
            notice("缺少蓝牙连接权限")
            return false
        }
        return try {
            val device = BtPermissions.adapter(appContext)?.getRemoteDevice(address) ?: return false
            if (device.bondState == BluetoothDevice.BOND_BONDED) return true
            device.createBond()
        } catch (_: SecurityException) {
            notice("配对需要蓝牙权限")
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    fun isAdapterEnabled(): Boolean =
        runCatching { BtPermissions.adapter(appContext)?.isEnabled == true }.getOrDefault(false)

    private fun maybeAutoResumeOnStart() {
        val address = lastPeerAddress ?: return
        val unfinished = store.all().any {
            it.state == TaskState.INTERRUPTED || it.state == TaskState.QUEUED ||
                it.state == TaskState.WAITING_ACCEPT
        }
        if (!unfinished) return
        scheduler.schedule({
            if (state.adapterEnabled && connections.current == null) connect(address)
        }, 2_500L, TimeUnit.MILLISECONDS)
    }

    private fun scheduleReconnect() {
        if (manualDisconnect) return
        if (lastPeerAddress == null) return
        val unfinished = store.all().any {
            it.state == TaskState.INTERRUPTED || it.state == TaskState.QUEUED ||
                it.state == TaskState.TRANSFERRING || it.state == TaskState.WAITING_ACCEPT
        }
        if (!unfinished) return
        if (reconnectAttempts >= BtConstants.RECONNECT_ATTEMPTS) return
        reconnectAttempts++
        reconnectFuture?.cancel(false)
        val address = lastPeerAddress ?: return
        connections.setReconnecting(true)
        reconnectFuture = scheduler.schedule({
            if (connections.current == null && state.adapterEnabled) {
                connect(address)
            }
        }, BtConstants.RECONNECT_DELAY_MS, TimeUnit.MILLISECONDS)
    }

    private fun notifyTasks() {
        val tasks = store.all()
        val offered = tasks.filter { it.state == TaskState.WAITING_ACCEPT }.mapTo(HashSet()) { it.id }
        pendingOffers.keys.filter { it !in offered }.forEach { pendingOffers.remove(it) }
        notifyListeners { it.onTasksChanged(tasks) }
    }

    private fun notifyDevices() {
        val list = devices()
        updateState { it.copy(scanning = it.scanning) }
        notifyListeners { it.onDevicesChanged(list) }
    }

    private fun notice(message: String) {
        updateState { it.copy(lastError = message) }
        notifyListeners { it.onNotice(message) }
    }

    private fun updateState(block: (EngineState) -> EngineState) {
        synchronized(this) {
            state = block(state)
        }
        notifyListeners { it.onStateChanged(state) }
    }

    private fun notifyListeners(block: (Listener) -> Unit) {
        listeners.forEach(block)
    }

    private fun registerReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_UUID)
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                // Bluetooth discovery/state broadcasts come from the system process. A
                // NOT_EXPORTED receiver may miss them; these broadcasts are protected.
                appContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                appContext.registerReceiver(receiver, filter)
            }
            receiverRegistered = true
        } catch (_: Exception) {
            // The engine still works without live discovery callbacks.
        }
    }

    private fun deviceExtra(intent: Intent): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }

    private fun uuidArray(intent: Intent): Array<ParcelUuid?>? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableArrayExtra(BluetoothDevice.EXTRA_UUID, ParcelUuid::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayExtra(BluetoothDevice.EXTRA_UUID) as? Array<ParcelUuid?>
        }

    fun shutdown() {
        listeners.clear()
        runCatching { if (receiverRegistered) appContext.unregisterReceiver(receiver) }
        receiverRegistered = false
        scanStopTask?.cancel(false)
        reconnectFuture?.cancel(false)
        scheduler.shutdownNow()
        fileManager.shutdown()
        connections.shutdown()
    }

    /**
     * FileTransferManager → BtEngine 的适配器：把任务/报价/通知转成引擎监听事件，
     * 并保持“进行中的传输不允许被新连接替换”这一状态约束。
     */
    private inner class TransferCallbacks : FileTransferManager.Listener {
        override fun onOffer(task: TransferTask) {
            pendingOffers[task.id] = task
            notifyListeners { it.onOffer(task) }
            notifyTasks()
        }

        override fun onTaskChanged(task: TransferTask) {
            notifyTasks()
            connections.setTransferActive(fileManager.hasActiveTransfer())
        }

        override fun onTransferCompleted(task: TransferTask) {
            notifyTasks()
            notifyListeners { it.onNotice("已接收《${task.savedName ?: task.fileName}》") }
        }

        override fun onNotice(message: String) {
            notifyListeners { it.onNotice(message) }
        }

        override fun publish(task: TransferTask, temp: File): FileTransferManager.PublishResult =
            publishCallback?.invoke(task, temp) ?: FileTransferManager.PublishResult(false, reason = "未配置保存位置")
        }

    /**
     * LinkManager → BtEngine 的适配器：连接阶段、数据帧、重连与 BLE 发现都只在
     * 这里改变引擎状态，避免 BtEngine 直接实现底层回调接口。
     */
    private inner class LinkHost : LinkManager.Host {
        override fun onPhase(phase: ConnectionPhase, peer: BtPeer?) {
            updateState {
                it.copy(
                    phase = phase,
                    peer = if (phase == ConnectionPhase.CONNECTED) peer ?: it.peer else null,
                    listening = connections.isListening,
                    channels = if (connections.isListening) connections.describeChannels() else "",
                )
            }
        }

        override fun onFrame(connection: PeerConnection, frame: Frame) {
            when (frame.type) {
                MessageType.TEXT -> {
                    val text = try {
                        Messages.parseText(frame.payload)
                    } catch (_: BtProtocolException) {
                        return
                    }
                    synchronized(lastMessages) {
                        lastMessages.addFirst(text)
                        while (lastMessages.size > 30) lastMessages.removeLast()
                    }
                    notifyListeners { it.onTextMessage(text, connection.peer) }
                }
                MessageType.ERROR -> {
                    notifyListeners { it.onNotice("对方报告错误：${Messages.parseError(frame.payload)}") }
                }
                MessageType.HELLO, MessageType.HELLO_ACK, MessageType.PING, MessageType.PONG -> Unit
                else -> fileManager.onFrame(frame)
            }
        }

        override fun onConnected(connection: PeerConnection) {
            manualDisconnect = false
            reconnectAttempts = 0
            connections.setReconnecting(false)
            reconnectFuture?.cancel(false)
            reconnectFuture = null
            lastPeerAddress = connection.peer.address
            prefs.edit().putString("lastPeerAddress", connection.peer.address).apply()
            // 新连接不能继承上一条连接的待确认报价；Connecting 也可能是替换活动连接，
            // 不保证先走到 onDisconnected。
            pendingOffers.clear()
            fileManager.bind(connection)
            updateState {
                it.copy(
                    phase = ConnectionPhase.CONNECTED,
                    peer = connection.peer,
                    listening = connections.isListening,
                    lastError = null,
                    channel = connection.channel.label,
                    security = connection.security.label,
                    channels = if (connections.isListening) connections.describeChannels() else it.channels,
                )
            }
            notifyListeners {
                it.onNotice(
                    "已通过 ${connection.channel.label} 连接 ${connection.peer.name}（${connection.security.label}）",
                )
            }
            fileManager.resumeQueuedSends()
            if (!connection.encrypted && fileManager.hasPendingSends()) {
                // 明文连接不自动续传：这属于用户没有授权过的降级。
                notifyListeners { it.onNotice("当前是旧版未加密连接，未自动续传；需要时请手动继续发送") }
            }
        }

        override fun onDisconnected(reason: String) {
            pendingOffers.clear()
            fileManager.unbind()
            updateState {
                it.copy(
                    phase = if (connections.isListening) ConnectionPhase.LISTENING else ConnectionPhase.IDLE,
                    peer = null,
                    channel = null,
                    security = null,
                )
            }
            notifyListeners { it.onNotice(reason) }
            scheduleReconnect()
        }

        override fun onError(message: String) {
            updateState { it.copy(lastError = message, channel = null) }
            notifyListeners { it.onNotice(message) }
            if (connections.current == null) scheduleReconnect()
        }

        override fun onProgress(message: String) {
            // Progress belongs in the status card, not in a toast for every channel.
            updateState { it.copy(lastError = message) }
        }

        override fun canReplaceActive(): Boolean = !fileManager.hasActiveTransfer()

        override fun onBleDevice(device: BtDeviceInfo) {
            discovered[device.address] = device
            notifyDevices()
            val pending = pendingBleAddress
            if (pending != null &&
                (device.address.equals(pending, ignoreCase = true) ||
                    device.name?.equals(pendingBleName ?: "", ignoreCase = true) == true)
            ) {
                pendingBleAddress = null
                pendingBleName = null
                connections.stopScan()
                updateState { it.copy(scanning = false) }
                if (pendingAutoConnect) {
                    connections.connect(device)
                } else {
                    notice(describeText(device))
                }
                pendingAutoConnect = false
            }
        }
        }

    companion object {
        @Volatile private var instance: BtEngine? = null

        fun get(context: Context): BtEngine = instance ?: synchronized(this) {
            instance ?: BtEngine(context.applicationContext).also { instance = it }
        }
    }
}
