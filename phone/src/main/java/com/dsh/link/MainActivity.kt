package com.dsh.link

import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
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
import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.BtDeviceInfo
import com.dsh.srbt.BtEngine
import com.dsh.srbt.model.BtPeer
import com.dsh.srbt.model.BtPermissions
import com.dsh.srbt.model.BtUtil
import com.dsh.srbt.link.ConnectionPhase
import com.dsh.srbt.model.TaskDirection
import com.dsh.srbt.model.TaskState
import com.dsh.srbt.model.TextMessage
import com.dsh.srbt.model.TransferTask
import java.io.File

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
    internal var importDialogVisible by mutableStateOf(false)
    internal var readingRefreshTick by mutableIntStateOf(0)
    private var lastBackupTaskAt = 0L

    private val taskRender = Runnable {
        val tasks = engine.tasks()
        tasksState = tasks
        refreshReadingIfBackupArrived(tasks)
    }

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

    override fun onResume() {
        super.onResume()
        // 从系统流体云 / 通知设置返回后刷新授权状态。
        permissionsTick++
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
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQUEST_PICK, REQUEST_PICK_OTHER -> {
                if (data == null) return
                val uris = collectUris(data)
                if (uris.isNotEmpty()) {
                    enqueueUris(uris)
                } else {
                    toast("没有可发送的 TXT / EPUB")
                }
            }
            REQUEST_PICK_TREE -> data?.data?.let(::importTree)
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

    fun deleteTask(taskId: String) {
        if (!engine.deleteTask(taskId)) toast("进行中的任务请先取消")
    }

    fun sendMessage(text: String): Boolean {
        val sent = engine.sendText(text)
        if (!sent) toast("尚未连接手表")
        return sent
    }

    fun showImportDialog() {
        importDialogVisible = true
    }

    fun dismissImportDialog() {
        importDialogVisible = false
    }

    fun pickFiles() {
        importDialogVisible = false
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
            toast("系统没有文件选择器，改用其他文件管理器")
            pickOtherFiles()
        }
    }

    /** 文件夹批量导入；[downloads] 为 true 时让选择器直接落在 Download。 */
    fun pickFolder(downloads: Boolean) {
        importDialogVisible = false
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            if (downloads) {
                runCatching {
                    putExtra(
                        DocumentsContract.EXTRA_INITIAL_URI,
                        DocumentsContract.buildDocumentUri(DOCUMENTS_AUTHORITY, "primary:Download"),
                    )
                }
            }
        }
        try {
            startActivityForResult(intent, REQUEST_PICK_TREE)
        } catch (_: ActivityNotFoundException) {
            toast("系统没有文件夹选择器，改用其他文件管理器")
            pickOtherFiles()
        }
    }

    /** 兼容 MIME 标成 zip / octet-stream、或没有 DocumentsUI 的文件管理器。 */
    fun pickOtherFiles() {
        importDialogVisible = false
        val picker = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivityForResult(Intent.createChooser(picker, "选择文件管理器（可多选）"), REQUEST_PICK_OTHER)
        } catch (_: ActivityNotFoundException) {
            toast("没有可用的文件管理器，请在其他应用里分享给 Summer Link")
        }
    }

    /** 剪贴板：文件 URI 直接入队；纯文字存成 TXT 再发送。 */
    fun importClipboard() {
        importDialogVisible = false
        val manager = getSystemService(ClipboardManager::class.java)
        val clip = manager?.primaryClip
        if (clip == null || clip.itemCount == 0) {
            toast("剪贴板是空的")
            return
        }
        val item = clip.getItemAt(0)
        item.uri?.let { uri ->
            enqueueUris(listOf(uri))
            return
        }
        val text = runCatching { item.coerceToText(this)?.toString() }.getOrNull()?.trim().orEmpty()
        // A file manager may put the URI itself on the clipboard as text.
        if (text.startsWith("content://") || text.startsWith("file://")) {
            val uri = runCatching { Uri.parse(text) }.getOrNull()
            val readable = uri != null && runCatching {
                contentResolver.openInputStream(uri)?.use { }
            }.getOrNull() != null
            if (readable && uri != null) {
                enqueueUris(listOf(uri))
            } else {
                toast("剪贴板里的文件没有读取权限，请用「选择文件」导入")
            }
            return
        }
        importTextAsBook(text, "剪贴板")
    }

    private fun importTextAsBook(rawText: String, source: String) {
        val text = rawText.trim()
        if (text.isEmpty()) {
            toast("没有可导入的文字")
            return
        }
        val singleLine = !text.contains('\n') && !text.contains(' ')
        if (singleLine && (text.startsWith("http://") || text.startsWith("https://"))) {
            toast("链接请先用浏览器下载成 TXT / EPUB，再分享给 Summer Link")
            return
        }
        if (text.toByteArray(Charsets.UTF_8).size > MAX_TEXT_BYTES) {
            toast("文字太长（超过 4 MB），请保存成文件后导入")
            return
        }
        val title = text.lineSequence()
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            ?.take(24)
            ?: source
        val fileName = BtUtil.sanitizeFileName("$title.txt") ?: "$source-${System.currentTimeMillis()}.txt"
        // One directory per import: the display name stays clean while two clipboard
        // imports with the same first line cannot overwrite each other's source file.
        val dir = File(cacheDir, "import/${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val file = File(dir, fileName)
        try {
            file.writeText(text, Charsets.UTF_8)
        } catch (_: Exception) {
            toast("无法写入临时文件")
            return
        }
        ensureService()
        engine.enqueueFiles(listOf(file))
        tasksState = engine.tasks()
        toast("已从${source}导入（${text.length} 字）")
    }

    private fun enqueueUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        ensureService()
        engine.enqueueUris(uris)
        tasksState = engine.tasks()
        val count = minOf(uris.size, BtConstants.MAX_FILES_PER_QUEUE)
        toast("已加入发送队列（$count 个文件）")
        if (uris.size > count) {
            toast("一次最多发送 $count 本，其余请再次导入")
        }
    }

    /** 递归扫描 SAF 文件夹，只收集 TXT / EPUB。 */
    private fun importTree(tree: Uri) {
        runCatching {
            contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        toast("正在扫描文件夹…")
        Thread({
            val found = runCatching { collectTreeDocuments(tree) }.getOrDefault(emptyList())
            runOnUiThread {
                if (found.isEmpty()) {
                    toast("这个文件夹里没有找到 TXT / EPUB")
                } else {
                    enqueueUris(found.map { it.uri })
                }
            }
        }, "link-tree-scan").start()
    }

    private data class TreeDocument(val name: String, val uri: Uri)

    private fun collectTreeDocuments(tree: Uri): List<TreeDocument> {
        val found = mutableListOf<TreeDocument>()
        walkTree(tree, tree, found, 0)
        return found.sortedBy { it.name.lowercase() }
    }

    private fun walkTree(tree: Uri, parent: Uri, found: MutableList<TreeDocument>, depth: Int) {
        if (depth > 8 || found.size >= MAX_TREE_SCAN) return
        val parentId = runCatching { DocumentsContract.getDocumentId(parent) }.getOrNull() ?: return
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        runCatching {
            contentResolver.query(children, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext() && found.size < MAX_TREE_SCAN) {
                    val id = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2)
                    val child = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        walkTree(tree, child, found, depth + 1)
                    } else if (name.endsWith(".txt", ignoreCase = true) ||
                        name.endsWith(".epub", ignoreCase = true)
                    ) {
                        found += TreeDocument(name, child)
                    }
                }
            }
        }
    }

    /** 备份发布完成后再刷新阅读标签，避免解析到尚未写完的备份。 */
    private fun refreshReadingIfBackupArrived(tasks: List<TransferTask>) {
        val latest = tasks.filter {
            it.direction == TaskDirection.RECEIVE &&
                it.state == TaskState.COMPLETED &&
                BtUtil.isBackupArchive(it.fileName)
        }.maxOfOrNull { it.updatedAt } ?: 0L
        if (latest > lastBackupTaskAt) {
            lastBackupTaskAt = latest
            readingRefreshTick++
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
        val action = intent.action
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE && action != Intent.ACTION_VIEW) return
        val uris = collectUris(intent)
        if (uris.isNotEmpty()) {
            enqueueUris(uris)
            return
        }
        // Some apps share plain text instead of a file; turn it into a TXT.
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        if (!text.isNullOrBlank()) importTextAsBook(text, "分享")
        else toast("没有可发送的 TXT / EPUB")
    }

    private fun collectUris(intent: Intent): List<Uri> {
        val uris = mutableListOf<Uri>()
        intent.data?.let { uri ->
            if (uri.scheme == "content" || uri.scheme == "file") uris += uri
        }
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
        private const val REQUEST_PICK_TREE = 9005
        private const val REQUEST_PICK_OTHER = 9006

        private const val DOCUMENTS_AUTHORITY = "com.android.externalstorage.documents"
        private const val MAX_TREE_SCAN = 400
        private const val MAX_TEXT_BYTES = 4 * 1024 * 1024
    }
}
