package com.dsh.link

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import com.dsh.srbt.BtDeviceInfo
import com.dsh.srbt.BtEngine
import com.dsh.srbt.BtPeer
import com.dsh.srbt.BtPermissions
import com.dsh.srbt.ConnectionPhase
import com.dsh.srbt.TaskState
import com.dsh.srbt.TextMessage
import com.dsh.srbt.TransferTask

/**
 * Summer Link UI host. The UI itself is Compose Material 3 Expressive in [SummerLinkApp];
 * this Activity only owns the engine, permissions, intents and service lifecycle.
 */
class MainActivity : ComponentActivity() {
    private lateinit var engine: BtEngine
    private val handler = Handler(Looper.getMainLooper())
    private var lastNotice = ""
    private var offerDialogVisible = false

    internal var uiState by mutableStateOf(BtEngine.EngineState())
    internal var devicesState by mutableStateOf<List<BtDeviceInfo>>(emptyList())
    internal var tasksState by mutableStateOf<List<TransferTask>>(emptyList())
    internal var offerState by mutableStateOf<TransferTask?>(null)
    internal var permissionsTick by mutableIntStateOf(0)
    internal var autoAcceptState by mutableStateOf(false)

    private val taskRender = Runnable { tasksState = engine.tasks() }

    private val listener = object : BtEngine.Listener {
        override fun onStateChanged(state: BtEngine.EngineState) {
            runOnUiThread {
                uiState = state
                devicesState = engine.devices()
            }
        }

        override fun onDevicesChanged(devices: List<BtDeviceInfo>) {
            runOnUiThread { devicesState = devices }
        }

        override fun onTasksChanged(tasks: List<TransferTask>) {
            handler.removeCallbacks(taskRender)
            handler.postDelayed(taskRender, 180L)
        }

        override fun onTextMessage(message: TextMessage, from: BtPeer?) {
            runOnUiThread { toast("收到 ${from?.name ?: "手表"} 的消息：${message.text}") }
        }

        override fun onOffer(task: TransferTask) {
            runOnUiThread {
                if (!offerDialogVisible) offerState = task
            }
        }

        override fun onNotice(message: String) {
            runOnUiThread {
                if (message != lastNotice) {
                    lastNotice = message
                    toast(message)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xFF0D1315.toInt()
        window.navigationBarColor = 0xFF0D1315.toInt()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        engine = BtEngine.get(this)
        uiState = engine.snapshot()
        devicesState = engine.devices()
        tasksState = engine.tasks()
        autoAcceptState = engine.autoAccept()
        engine.addListener(listener)

        val compose = ComposeView(this).apply {
            setContent {
                SummerLinkTheme {
                    SummerLinkApp(this@MainActivity)
                }
            }
        }
        setContentView(compose)

        handleShareIntent(intent)
        requestStartupPermissions()
        if (engine.wantsListening() && BtPermissions.canConnect(this)) {
            ensureService()
            engine.startListening()
        }
        if (engine.snapshot().listening) toast("正在等待手表连接")
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    override fun onDestroy() {
        engine.removeListener(listener)
        handler.removeCallbacks(taskRender)
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        permissionsTick++
        if (engine.wantsListening() && BtPermissions.canConnect(this) && !engine.snapshot().listening) {
            ensureService()
            engine.startListening()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_PICK && resultCode == RESULT_OK && data != null) {
            val uris = collectUris(data)
            if (uris.isNotEmpty()) {
                ensureService()
                engine.enqueueUris(uris)
                tasksState = engine.tasks()
                toast("已加入发送队列（${uris.size} 个文件）")
            } else {
                toast("没有可发送的 TXT / EPUB")
            }
        }
    }

    // ---- actions used by Compose ----

    fun requestBtPermissions() {
        val permissions = (BtPermissions.requiredForScan(this) + BtPermissions.requiredForNotifications(this))
            .distinct()
        requestPermissions(permissions.toTypedArray(), REQUEST_BT)
    }

    fun requestEnableBluetooth() {
        try {
            startActivityForResult(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE), REQUEST_ENABLE_BT)
        } catch (_: Exception) {
            toast("无法打开蓝牙开关")
        }
    }

    fun toggleScan() {
        val state = engine.snapshot()
        if (!state.adapterAvailable) {
            toast("此手机没有蓝牙")
            return
        }
        if (!state.adapterEnabled) {
            requestEnableBluetooth()
            return
        }
        if (BtPermissions.missingForScan(this).isNotEmpty()) {
            requestBtPermissions()
            return
        }
        if (state.scanning) engine.cancelScan() else engine.scan()
    }

    fun toggleListening() {
        val state = engine.snapshot()
        if (!state.adapterEnabled) {
            requestEnableBluetooth()
            return
        }
        if (!state.listening && BtPermissions.missingForScan(this).isNotEmpty()) {
            requestBtPermissions()
            return
        }
        if (state.listening) {
            engine.stopListening()
            LinkService.stop(this)
        } else {
            ensureService()
            engine.startListening()
        }
    }

    fun connectDevice(device: BtDeviceInfo) {
        if (!engine.isAdapterEnabled()) {
            toast("请先开启蓝牙")
            return
        }
        if (BtPermissions.missingForConnect(this).isNotEmpty()) {
            requestBtPermissions()
            return
        }
        val state = engine.snapshot()
        if (state.phase == ConnectionPhase.CONNECTED && state.peer?.address == device.address) {
            toast("已经连接")
            return
        }
        if (!device.bonded) {
            if (engine.createBond(device.address)) toast("正在配对，完成后点「连接」")
            return
        }
        ensureService()
        engine.connect(device.address)
        toast("正在连接 ${device.displayName}")
    }

    fun diagnose(device: BtDeviceInfo) {
        if (!engine.isAdapterEnabled()) {
            toast("请先开启蓝牙")
            return
        }
        if (BtPermissions.missingForConnect(this).isNotEmpty()) {
            requestBtPermissions()
            return
        }
        engine.describeBle(device.address)
    }

    fun sendMessage(text: String): Boolean {
        val sent = engine.sendText(text)
        if (!sent) toast("尚未连接手表")
        return sent
    }

    fun pickFiles() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf("text/plain", "application/epub+zip", "application/octet-stream", "application/zip"),
            )
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, REQUEST_PICK)
        } catch (_: ActivityNotFoundException) {
            toast("系统没有文件选择器")
        }
    }

    fun acceptOffer(taskId: String) {
        offerDialogVisible = false
        offerState = null
        engine.acceptOffer(taskId)
    }

    fun dismissOffer() {
        offerDialogVisible = true
        offerState = null
        handler.postDelayed({ offerDialogVisible = false }, 600L)
    }

    fun rejectOffer(taskId: String) {
        offerDialogVisible = false
        offerState = null
        engine.rejectOffer(taskId)
    }

    fun pauseTask(taskId: String) = engine.pauseTask(taskId)

    fun retryTask(taskId: String) = engine.retryTask(taskId)

    fun cancelTask(taskId: String) = engine.cancelTask(taskId)

    fun setLocalName(name: String) {
        engine.setDisplayName(name)
        uiState = engine.snapshot()
    }

    fun setAutoAccept(enabled: Boolean) {
        autoAcceptState = enabled
        engine.setAutoAccept(enabled)
    }

    fun clearHistory() {
        engine.store.clearFinished()
        tasksState = engine.tasks()
        toast("已清理完成记录")
    }

    fun ensureService() = LinkService.start(this)

    fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    // ---- intents / permissions ----

    private fun requestStartupPermissions() {
        if (BtPermissions.missingForScan(this).isNotEmpty()) {
            requestPermissions(BtPermissions.requiredForScan(this), REQUEST_BT)
            return
        }
        val prefs = getSharedPreferences("link_ui", MODE_PRIVATE)
        if (!prefs.getBoolean("notificationAsked", false) &&
            BtPermissions.missingForNotifications(this).isNotEmpty()
        ) {
            prefs.edit().putBoolean("notificationAsked", true).apply()
            requestPermissions(BtPermissions.requiredForNotifications(this), REQUEST_NOTIFICATIONS)
        }
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return
        val uris = collectUris(intent)
        if (uris.isEmpty()) return
        ensureService()
        engine.enqueueUris(uris)
        tasksState = engine.tasks()
        toast("已加入发送队列（${uris.size} 个文件）")
    }

    private fun collectUris(intent: Intent): List<Uri> {
        val uris = mutableListOf<Uri>()
        if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.forEach { uris += it }
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris += it }
        }
        intent.clipData?.let { clip ->
            for (index in 0 until clip.itemCount) {
                clip.getItemAt(index)?.uri?.let { uris += it }
            }
        }
        uris.distinct().forEach { uri ->
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                // Some providers only grant a one-shot read; the immediate copy still works.
            }
        }
        return uris.distinct()
    }

    companion object {
        private const val REQUEST_PICK = 9001
        private const val REQUEST_BT = 9002
        private const val REQUEST_NOTIFICATIONS = 9003
        private const val REQUEST_ENABLE_BT = 9004
    }
}
