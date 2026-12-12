package com.dsh.link

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.dsh.srbt.BtDeviceInfo
import com.dsh.srbt.BtEngine
import com.dsh.srbt.BtPeer
import com.dsh.srbt.BtPermissions
import com.dsh.srbt.BtUtil
import com.dsh.srbt.ConnectionPhase
import com.dsh.srbt.TaskDirection
import com.dsh.srbt.TaskState
import com.dsh.srbt.TextMessage
import com.dsh.srbt.TransferTask
import com.google.android.material.button.MaterialButton

class MainActivity : Activity() {
    private lateinit var engine: BtEngine
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var statusPill: TextView
    private lateinit var tabButtons: List<MaterialButton>
    private lateinit var pages: List<View>
    private lateinit var devicesPage: DevicesPage
    private lateinit var transfersPage: TransfersPage
    private lateinit var settingsPage: SettingsPage
    private lateinit var sendButton: MaterialButton
    private var tab = 0
    private var offerDialog: AlertDialog? = null
    private var lastNotice = ""

    private val taskRender = Runnable {
        transfersPage.refresh(engine.tasks())
        renderState()
    }

    private val listener = object : BtEngine.Listener {
        override fun onStateChanged(state: BtEngine.EngineState) = runOnUiThread { renderState() }

        override fun onDevicesChanged(devices: List<BtDeviceInfo>) = runOnUiThread {
            devicesPage.submit(devices)
            renderState()
        }

        override fun onTasksChanged(tasks: List<TransferTask>) {
            handler.removeCallbacks(taskRender)
            handler.postDelayed(taskRender, 220L)
        }

        override fun onTextMessage(message: TextMessage, from: BtPeer?) = runOnUiThread {
            toast("收到 ${from?.name ?: "手表"} 的消息：${message.text}")
        }

        override fun onOffer(task: TransferTask) = runOnUiThread { showOffer(task) }

        override fun onNotice(message: String) = runOnUiThread {
            if (message != lastNotice) {
                lastNotice = message
                toast(message)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Skin.BG
        window.navigationBarColor = Skin.BG
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        engine = BtEngine.get(this)
        buildUi()
        engine.addListener(listener)

        if (savedInstanceState == null) handleShareIntent(intent)
        requestStartupPermissions()
        if (engine.wantsListening() && BtPermissions.canConnect(this)) {
            ensureService()
            engine.startListening()
        }
        renderState()
        toastOnce()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    override fun onDestroy() {
        engine.removeListener(listener)
        handler.removeCallbacks(taskRender)
        offerDialog?.dismiss()
        offerDialog = null
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        renderState()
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
                setTab(1)
                toast("已加入发送队列（${uris.size} 个文件）")
            } else {
                toast("没有可发送的 TXT / EPUB")
            }
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Skin.BG)
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Skin.dp(this@MainActivity, 20f), Skin.dp(this@MainActivity, 18f), Skin.dp(this@MainActivity, 20f), Skin.dp(this@MainActivity, 4f))
        }
        val topRow = Skin.row(this)
        val titleBox = Skin.column(this)
        titleBox.addView(Skin.text(this, "Summer Link", 23f).apply {
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        titleBox.addView(Skin.text(this, "手表离线传书", 11.5f, Skin.VARIANT).apply {
            setPadding(0, Skin.dp(this@MainActivity, 4f), 0, 0)
        })
        topRow.addView(titleBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        statusPill = Skin.text(this, "未连接", 11.5f, Skin.TEXT).apply {
            gravity = Gravity.CENTER
            setPadding(Skin.dp(this@MainActivity, 12f), Skin.dp(this@MainActivity, 6f), Skin.dp(this@MainActivity, 12f), Skin.dp(this@MainActivity, 6f))
            background = Skin.rounded(Skin.SURFACE_HIGH, 16f, this@MainActivity)
            setOnClickListener {
                toast("本机：${engine.identity.displayName} · 协议 v${com.dsh.srbt.BtConstants.PROTOCOL_VERSION}")
            }
        }
        topRow.addView(statusPill)
        top.addView(topRow)
        root.addView(top)

        val tabRow = Skin.row(this)
        tabRow.setPadding(Skin.dp(this, 20f), Skin.dp(this, 4f), Skin.dp(this, 20f), Skin.dp(this, 8f))
        tabButtons = listOf("设备", "传输", "设置").map { label ->
            Skin.button(this, label, Skin.SURFACE, Skin.VARIANT).apply {
                setOnClickListener { setTab(tabButtons.indexOf(this)) }
            }.also { button ->
                val params = LinearLayout.LayoutParams(0, Skin.dp(this@MainActivity, 40f), 1f)
                params.marginEnd = Skin.dp(this@MainActivity, 6f)
                tabRow.addView(button, params)
            }
        }
        root.addView(tabRow)

        val content = FrameLayout(this)
        content.setPadding(Skin.dp(this, 16f), Skin.dp(this, 2f), Skin.dp(this, 16f), 0)
        devicesPage = DevicesPage()
        transfersPage = TransfersPage()
        settingsPage = SettingsPage()
        pages = listOf(devicesPage.root, transfersPage.root, settingsPage.root)
        pages.forEach { content.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Skin.dp(this@MainActivity, 16f), Skin.dp(this@MainActivity, 8f), Skin.dp(this@MainActivity, 16f), Skin.dp(this@MainActivity, 14f))
        }
        sendButton = Skin.button(this, "发送书籍", Skin.PRIMARY, Skin.ON_PRIMARY).apply {
            textSize = 15f
            minHeight = Skin.dp(this@MainActivity, 52f)
            setOnClickListener { pickFiles() }
        }
        bottom.addView(sendButton, LinearLayout.LayoutParams(-1, Skin.dp(this@MainActivity, 52f)))
        bottom.addView(Skin.text(this, "支持 TXT / EPUB · 多选 · 断点续传", 10.5f, Skin.VARIANT).apply {
            gravity = Gravity.CENTER
            setPadding(0, Skin.dp(this@MainActivity, 6f), 0, 0)
        })
        root.addView(bottom)
        setContentView(root)
        setTab(0)
    }

    private fun setTab(index: Int) {
        tab = index.coerceIn(0, 2)
        pages.forEachIndexed { i, page -> page.visibility = if (i == tab) View.VISIBLE else View.GONE }
        tabButtons.forEachIndexed { i, button ->
            val active = i == tab
            button.backgroundTintList = ColorStateList.valueOf(if (active) Skin.PRIMARY else Skin.SURFACE)
            button.setTextColor(if (active) Skin.ON_PRIMARY else Skin.VARIANT)
        }
        sendButton.visibility = if (tab == 2) View.GONE else View.VISIBLE
        if (tab == 1) transfersPage.refresh(engine.tasks())
        if (tab == 0) devicesPage.submit(engine.devices())
    }

    private fun renderState() {
        val state = engine.snapshot()
        val (label, color) = when {
            !state.adapterAvailable -> "无蓝牙" to Skin.ERROR
            !state.adapterEnabled -> "蓝牙未开启" to Skin.ERROR
            state.phase == ConnectionPhase.CONNECTED -> (state.peer?.name ?: "已连接") to Skin.PRIMARY
            state.phase == ConnectionPhase.CONNECTING || state.phase == ConnectionPhase.HANDSHAKING ->
                "连接中…" to Skin.CONTAINER
            state.listening -> "等待连接" to Skin.CONTAINER
            else -> "未连接" to Skin.SURFACE_HIGH
        }
        statusPill.text = label
        statusPill.background = Skin.rounded(color, 16f, this)
        devicesPage.refresh(state, engine.devices())
        settingsPage.refresh(state)
    }

    private fun showOffer(task: TransferTask) {
        if (isFinishing || isDestroyed || offerDialog?.isShowing == true) return
        offerDialog = AlertDialog.Builder(this)
            .setTitle("接收文件")
            .setMessage("${task.fileName}\n${BtUtil.formatBytes(task.size)} · 来自 ${task.peerName.ifBlank { "手表" }}")
            .setPositiveButton("接收") { _, _ -> engine.acceptOffer(task.id) }
            .setNegativeButton("拒绝") { _, _ -> engine.rejectOffer(task.id) }
            .setOnDismissListener { offerDialog = null }
            .show()
    }

    private fun requestStartupPermissions() {
        val missingBt = BtPermissions.missingForScan(this)
        if (missingBt.isNotEmpty()) {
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

    private fun requestBtPermissions() {
        val permissions = (BtPermissions.requiredForScan(this) + BtPermissions.requiredForNotifications(this))
            .distinct()
        requestPermissions(permissions.toTypedArray(), REQUEST_BT)
    }

    private fun ensureService() = LinkService.start(this)

    private fun pickFiles() {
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

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return
        val uris = collectUris(intent)
        if (uris.isEmpty()) return
        ensureService()
        engine.enqueueUris(uris)
        setTab(1)
        toast("已加入发送队列（${uris.size} 个文件）")
    }

    private fun collectUris(intent: Intent): List<Uri> {
        val uris = mutableListOf<Uri>()
        if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.forEach { uris += it }
        } else {
            @Suppress("DEPRECATION")
            (intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { uris += it }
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
                // Some providers do not offer persistable grants; the immediate read still works.
            }
        }
        return uris.distinct()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun toastOnce() {
        if (engine.snapshot().listening) toast("正在等待手表连接")
    }

    private inner class DevicesPage {
        val root: LinearLayout = Skin.column(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
        }
        private val stateText = Skin.text(this@MainActivity, "未连接", 15f).apply {
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        private val detailText = Skin.text(this@MainActivity, "打开蓝牙后搜索手表", 11.5f, Skin.VARIANT)
        private val scanButton = Skin.button(this@MainActivity, "搜索附近设备", Skin.CONTAINER, Skin.TEXT)
        private val listenButton = Skin.button(this@MainActivity, "允许手表连接", Skin.SURFACE_HIGH, Skin.TEXT)
        private val grantButton = Skin.smallButton(this@MainActivity, "授权", Skin.PRIMARY, Skin.ON_PRIMARY)
        private val permissionHint = Skin.text(this@MainActivity, "", 10.5f, Skin.ERROR)
        private val messageEdit = EditText(this@MainActivity).apply {
            hint = "给手表发一条测试消息"
            setHintTextColor(Skin.VARIANT)
            setTextColor(Skin.TEXT)
            textSize = 12f
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT
            setPadding(Skin.dp(this@MainActivity, 12f), Skin.dp(this@MainActivity, 8f), Skin.dp(this@MainActivity, 12f), Skin.dp(this@MainActivity, 8f))
            background = Skin.rounded(Skin.SURFACE_HIGH, 12f, this@MainActivity)
        }
        private val sendMessageButton = Skin.smallButton(this@MainActivity, "发送", Skin.CONTAINER, Skin.TEXT)
        private val empty = Skin.text(this@MainActivity, "没有设备\n请先在系统蓝牙中配对，或点上方搜索", 12f, Skin.VARIANT).apply {
            gravity = Gravity.CENTER
            setPadding(0, Skin.dp(this@MainActivity, 40f), 0, 0)
        }
        private val list = ListView(this@MainActivity).apply {
            divider = ColorDrawable(Color.TRANSPARENT)
            dividerHeight = Skin.dp(this@MainActivity, 8f)
            clipToPadding = false
            setPadding(0, Skin.dp(this@MainActivity, 8f), 0, 0)
        }
        private var devices: List<BtDeviceInfo> = emptyList()
        private val adapter = DeviceAdapter()

        init {
            val card = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(Skin.dp(this@MainActivity, 16f), Skin.dp(this@MainActivity, 14f), Skin.dp(this@MainActivity, 16f), Skin.dp(this@MainActivity, 14f))
                background = Skin.rounded(Skin.SURFACE, 20f, this@MainActivity)
            }
            card.addView(stateText)
            card.addView(detailText, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = Skin.dp(this@MainActivity, 6f)
            })
            root.addView(card, LinearLayout.LayoutParams(-1, -2))

            val row = Skin.row(this@MainActivity)
            row.setPadding(0, Skin.dp(this@MainActivity, 10f), 0, 0)
            row.addView(scanButton, LinearLayout.LayoutParams(0, Skin.dp(this@MainActivity, 42f), 1f).apply {
                marginEnd = Skin.dp(this@MainActivity, 6f)
            })
            row.addView(listenButton, LinearLayout.LayoutParams(0, Skin.dp(this@MainActivity, 42f), 1f))
            root.addView(row)

            val permissionRow = Skin.row(this@MainActivity)
            permissionRow.setPadding(0, Skin.dp(this@MainActivity, 8f), 0, 0)
            permissionRow.addView(permissionHint, LinearLayout.LayoutParams(0, -2, 1f))
            permissionRow.addView(grantButton, LinearLayout.LayoutParams(-2, Skin.dp(this@MainActivity, 34f)))
            root.addView(permissionRow)

            val messageRow = Skin.row(this@MainActivity)
            messageRow.setPadding(0, Skin.dp(this@MainActivity, 8f), 0, 0)
            messageRow.addView(messageEdit, LinearLayout.LayoutParams(0, Skin.dp(this@MainActivity, 40f), 1f).apply {
                marginEnd = Skin.dp(this@MainActivity, 6f)
            })
            messageRow.addView(sendMessageButton, LinearLayout.LayoutParams(Skin.dp(this@MainActivity, 64f), Skin.dp(this@MainActivity, 40f)))
            root.addView(messageRow)

            list.adapter = adapter
            list.emptyView = empty
            root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
            root.addView(empty, LinearLayout.LayoutParams(-1, 0, 1f))

            scanButton.setOnClickListener { toggleScan() }
            listenButton.setOnClickListener { toggleListening() }
            grantButton.setOnClickListener { requestBtPermissions() }
            sendMessageButton.setOnClickListener {
                val text = messageEdit.text?.toString()?.trim().orEmpty()
                if (text.isEmpty()) return@setOnClickListener
                if (engine.sendText(text)) {
                    messageEdit.setText("")
                    toast("已发送")
                }
            }
            list.setOnItemClickListener { _, _, position, _ ->
                devices.getOrNull(position)?.let(::connectDevice)
            }
        }

        fun submit(devices: List<BtDeviceInfo>) {
            this.devices = devices
            adapter.notifyDataSetChanged()
        }

        fun refresh(state: BtEngine.EngineState, devices: List<BtDeviceInfo>) {
            submit(devices)
            stateText.text = when {
                !state.adapterAvailable -> "此手机没有蓝牙"
                !state.adapterEnabled -> "蓝牙未开启"
                state.phase == ConnectionPhase.CONNECTED -> "已连接 ${state.peer?.name ?: "手表"}"
                state.phase == ConnectionPhase.CONNECTING -> "正在连接…"
                state.phase == ConnectionPhase.HANDSHAKING -> "正在建立连接…"
                state.listening -> "等待手表连接"
                else -> "未连接"
            }
            detailText.text = when {
                !state.adapterEnabled -> "点右侧按钮开启系统蓝牙"
                state.phase == ConnectionPhase.CONNECTED ->
                    "${state.peer?.model ?: ""} · ${state.peer?.app ?: ""}".trim(' ', '·')
                state.listening -> "手表可以搜索并连接这台手机"
                else -> "打开蓝牙后搜索手表，或在手表端连接"
            }
            val missing = BtPermissions.missingForScan(this@MainActivity)
            val notifyMissing = BtPermissions.missingForNotifications(this@MainActivity)
            val hint = when {
                missing.isNotEmpty() -> BtPermissions.humanMessage(missing)
                notifyMissing.isNotEmpty() -> "未授予通知权限，后台进度提醒可能不可见"
                else -> ""
            }
            permissionHint.text = hint
            permissionHint.visibility = if (hint.isEmpty()) View.GONE else View.VISIBLE
            grantButton.visibility = if (hint.isEmpty()) View.GONE else View.VISIBLE
            sendMessageButton.isEnabled = state.phase == ConnectionPhase.CONNECTED
            scanButton.text = when {
                !state.adapterEnabled -> "开启蓝牙"
                state.scanning -> "停止搜索"
                else -> "搜索附近设备"
            }
            listenButton.text = if (state.listening) "停止接收" else "允许手表连接"
        }

        private fun toggleScan() {
            val state = engine.snapshot()
            if (!state.adapterAvailable) return toast("此手机没有蓝牙")
            if (!state.adapterEnabled) {
                try {
                    startActivityForResult(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE), REQUEST_ENABLE_BT)
                } catch (_: Exception) {
                    toast("无法打开蓝牙开关")
                }
                return
            }
            if (BtPermissions.missingForScan(this@MainActivity).isNotEmpty()) {
                requestBtPermissions()
                return
            }
            if (state.scanning) engine.cancelScan() else engine.scan()
            renderState()
        }

        private fun toggleListening() {
            val state = engine.snapshot()
            if (!state.adapterEnabled) {
                toggleScan()
                return
            }
            if (!state.listening && BtPermissions.missingForScan(this@MainActivity).isNotEmpty()) {
                requestBtPermissions()
                return
            }
            if (state.listening) {
                engine.stopListening()
                LinkService.stop(this@MainActivity)
            } else {
                ensureService()
                engine.startListening()
            }
            renderState()
        }

        private fun connectDevice(device: BtDeviceInfo) {
            if (!engine.isAdapterEnabled()) {
                toast("请先开启蓝牙")
                return
            }
            if (BtPermissions.missingForConnect(this@MainActivity).isNotEmpty()) {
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

        private inner class DeviceAdapter : BaseAdapter() {
            override fun getCount(): Int = devices.size
            override fun getItem(position: Int): Any? = devices.getOrNull(position)
            override fun getItemId(position: Int): Long = devices.getOrNull(position)?.address?.hashCode()?.toLong() ?: 0L

            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val device = devices[position]
                val card = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(Skin.dp(this@MainActivity, 14f), Skin.dp(this@MainActivity, 12f), Skin.dp(this@MainActivity, 14f), Skin.dp(this@MainActivity, 12f))
                    background = Skin.rounded(Skin.SURFACE, 18f, this@MainActivity)
                }
                val top = Skin.row(this@MainActivity)
                val name = Skin.text(this@MainActivity, device.displayName, 14f).apply {
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                top.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
                val bonded = Skin.text(
                    this@MainActivity,
                    if (device.bonded) "已配对" else "未配对",
                    10f,
                    if (device.bonded) Skin.PRIMARY else Skin.VARIANT,
                )
                top.addView(bonded)
                card.addView(top)
                card.addView(Skin.text(this@MainActivity, device.address, 10.5f, Skin.VARIANT).apply {
                    setPadding(0, Skin.dp(this@MainActivity, 4f), 0, 0)
                })
                val actionRow = Skin.row(this@MainActivity)
                actionRow.setPadding(0, Skin.dp(this@MainActivity, 8f), 0, 0)
                val connected = engine.snapshot().phase == ConnectionPhase.CONNECTED &&
                    engine.snapshot().peer?.address == device.address
                val action = Skin.smallButton(
                    this@MainActivity,
                    when {
                        connected -> "已连接"
                        device.bonded -> "连接"
                        else -> "配对"
                    },
                    if (connected) Skin.CONTAINER else Skin.PRIMARY,
                    if (connected) Skin.TEXT else Skin.ON_PRIMARY,
                ).apply {
                    isEnabled = !connected
                    setOnClickListener { connectDevice(device) }
                }
                val spacer = View(this@MainActivity)
                actionRow.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))
                actionRow.addView(action, LinearLayout.LayoutParams(Skin.dp(this@MainActivity, 86f), Skin.dp(this@MainActivity, 34f)))
                card.addView(actionRow)
                card.setOnClickListener { connectDevice(device) }
                val wrapper = FrameLayout(this@MainActivity)
                wrapper.addView(card, FrameLayout.LayoutParams(-1, -2))
                wrapper.layoutParams = AbsListView.LayoutParams(-1, -2)
                return wrapper
            }
        }
    }

    private inner class TransfersPage {
        val root: LinearLayout = Skin.column(this@MainActivity)
        private val summary = Skin.text(this@MainActivity, "还没有传输任务", 11.5f, Skin.VARIANT)
        private val empty = Skin.text(this@MainActivity, "还没有任务\n点下方「发送书籍」或等待手表发送", 12f, Skin.VARIANT).apply {
            gravity = Gravity.CENTER
            setPadding(0, Skin.dp(this@MainActivity, 40f), 0, 0)
        }
        private val list = ListView(this@MainActivity).apply {
            divider = ColorDrawable(Color.TRANSPARENT)
            dividerHeight = Skin.dp(this@MainActivity, 8f)
            clipToPadding = false
        }
        private var tasks: List<TransferTask> = emptyList()
        private val adapter = TaskAdapter()

        init {
            summary.setPadding(0, Skin.dp(this@MainActivity, 4f), 0, Skin.dp(this@MainActivity, 8f))
            root.addView(summary)
            list.adapter = adapter
            list.emptyView = empty
            root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
            root.addView(empty, LinearLayout.LayoutParams(-1, 0, 1f))
        }

        fun refresh(tasks: List<TransferTask>) {
            this.tasks = tasks
            adapter.notifyDataSetChanged()
            val active = tasks.count { it.state == TaskState.TRANSFERRING || it.state == TaskState.WAITING_ACCEPT }
            val done = tasks.count { it.state == TaskState.COMPLETED }
            summary.text = if (tasks.isEmpty()) "还没有传输任务" else "进行中 $active · 已完成 $done · 共 ${tasks.size}"
        }

        private inner class TaskAdapter : BaseAdapter() {
            override fun getCount(): Int = tasks.size
            override fun getItem(position: Int): Any? = tasks.getOrNull(position)
            override fun getItemId(position: Int): Long = tasks.getOrNull(position)?.id?.hashCode()?.toLong() ?: 0L

            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val task = tasks[position]
                val card = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(Skin.dp(this@MainActivity, 14f), Skin.dp(this@MainActivity, 12f), Skin.dp(this@MainActivity, 14f), Skin.dp(this@MainActivity, 12f))
                    background = Skin.rounded(Skin.SURFACE, 18f, this@MainActivity)
                }
                val top = Skin.row(this@MainActivity)
                val name = Skin.text(this@MainActivity, task.displayName, 13.5f).apply {
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
                top.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
                val badge = Skin.text(
                    this@MainActivity,
                    if (task.direction == TaskDirection.SEND) "发送" else "接收",
                    10f,
                    Skin.PRIMARY,
                ).apply {
                    setPadding(Skin.dp(this@MainActivity, 8f), Skin.dp(this@MainActivity, 2f), Skin.dp(this@MainActivity, 8f), Skin.dp(this@MainActivity, 2f))
                    background = Skin.rounded(Skin.CONTAINER, 10f, this@MainActivity)
                }
                top.addView(badge)
                card.addView(top)

                val status = Skin.text(this@MainActivity, statusLine(task), 11f, Skin.VARIANT).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, Skin.dp(this@MainActivity, 5f), 0, 0)
                }
                if (task.state == TaskState.FAILED) status.setTextColor(Skin.ERROR)
                card.addView(status)

                val progress = ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 1000
                    this.progress = if (task.state == TaskState.COMPLETED) 1000 else (task.progress * 1000).toInt()
                    progressTintList = ColorStateList.valueOf(
                        when (task.state) {
                            TaskState.FAILED -> Skin.ERROR
                            else -> Skin.PRIMARY
                        },
                    )
                    progressBackgroundTintList = ColorStateList.valueOf(Skin.SURFACE_HIGH)
                    minimumHeight = Skin.dp(this@MainActivity, 5f)
                }
                card.addView(progress, LinearLayout.LayoutParams(-1, Skin.dp(this@MainActivity, 5f)).apply {
                    topMargin = Skin.dp(this@MainActivity, 9f)
                })

                val bottom = Skin.row(this@MainActivity)
                bottom.setPadding(0, Skin.dp(this@MainActivity, 8f), 0, 0)
                var sizeLabel = "${BtUtil.formatBytes(task.confirmedOffset)} / ${BtUtil.formatBytes(task.size)} · ${(task.progress * 100).toInt()}%"
                if (task.state == TaskState.TRANSFERRING && task.startedAt > 0L) {
                    val elapsed = (System.currentTimeMillis() - task.startedAt).coerceAtLeast(1000L)
                    val speed = task.confirmedOffset * 1000L / elapsed
                    if (speed > 0) sizeLabel += " · ${BtUtil.formatBytes(speed)}/s"
                }
                val sizeText = Skin.text(
                    this@MainActivity,
                    sizeLabel,
                    10.5f,
                    Skin.VARIANT,
                )
                bottom.addView(sizeText, LinearLayout.LayoutParams(0, -2, 1f))
                if (task.state == TaskState.WAITING_ACCEPT && task.direction == TaskDirection.RECEIVE) {
                    bottom.addView(Skin.smallButton(this@MainActivity, "接收", Skin.PRIMARY, Skin.ON_PRIMARY).apply {
                        setOnClickListener { engine.acceptOffer(task.id) }
                    }, LinearLayout.LayoutParams(Skin.dp(this@MainActivity, 62f), Skin.dp(this@MainActivity, 34f)).apply {
                        marginEnd = Skin.dp(this@MainActivity, 6f)
                    })
                } else if (task.state == TaskState.TRANSFERRING || task.state == TaskState.WAITING_ACCEPT) {
                    bottom.addView(Skin.smallButton(this@MainActivity, "暂停").apply {
                        setOnClickListener { engine.pauseTask(task.id) }
                    }, LinearLayout.LayoutParams(Skin.dp(this@MainActivity, 62f), Skin.dp(this@MainActivity, 34f)).apply {
                        marginEnd = Skin.dp(this@MainActivity, 6f)
                    })
                } else if (!task.state.terminal) {
                    bottom.addView(Skin.smallButton(this@MainActivity, "继续", Skin.CONTAINER, Skin.TEXT).apply {
                        setOnClickListener { engine.retryTask(task.id) }
                    }, LinearLayout.LayoutParams(Skin.dp(this@MainActivity, 62f), Skin.dp(this@MainActivity, 34f)).apply {
                        marginEnd = Skin.dp(this@MainActivity, 6f)
                    })
                }
                if (!task.state.terminal) {
                    bottom.addView(Skin.smallButton(this@MainActivity, "取消", Skin.SURFACE_HIGH, Skin.ERROR).apply {
                        setOnClickListener { engine.cancelTask(task.id) }
                    }, LinearLayout.LayoutParams(Skin.dp(this@MainActivity, 62f), Skin.dp(this@MainActivity, 34f)))
                }
                card.addView(bottom)

                if (task.state == TaskState.COMPLETED && task.direction == TaskDirection.RECEIVE) {
                    card.addView(Skin.text(this@MainActivity, "已保存到 下载/SummerRead", 10.5f, Skin.PRIMARY).apply {
                        setPadding(0, Skin.dp(this@MainActivity, 6f), 0, 0)
                    })
                }

                val wrapper = FrameLayout(this@MainActivity)
                wrapper.addView(card, FrameLayout.LayoutParams(-1, -2))
                wrapper.layoutParams = AbsListView.LayoutParams(-1, -2)
                return wrapper
            }

            private fun statusLine(task: TransferTask): String {
                val state = when (task.state) {
                    TaskState.PREPARING -> "准备中"
                    TaskState.QUEUED -> "排队中"
                    TaskState.WAITING_ACCEPT -> "等待对方确认"
                    TaskState.TRANSFERRING -> if (task.direction == TaskDirection.SEND) "发送中" else "接收中"
                    TaskState.PAUSED -> "已暂停"
                    TaskState.INTERRUPTED -> "已中断，可继续"
                    TaskState.COMPLETED -> "已完成"
                    TaskState.FAILED -> task.error ?: "失败"
                    TaskState.CANCELLED -> "已取消"
                }
                val peer = task.peerName.ifBlank { "未连接" }
                return "$state · $peer"
            }
        }
    }

    private inner class SettingsPage {
        val root = ScrollView(this@MainActivity).apply {
            isFillViewport = true
        }
        private val content = Skin.column(this@MainActivity).apply {
            setPadding(0, Skin.dp(this@MainActivity, 4f), 0, Skin.dp(this@MainActivity, 24f))
        }
        private val nameEdit = EditText(this@MainActivity).apply {
            setText(engine.identity.displayName)
            setTextColor(Skin.TEXT)
            textSize = 14f
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
            setPadding(Skin.dp(this@MainActivity, 12f), Skin.dp(this@MainActivity, 10f), Skin.dp(this@MainActivity, 12f), Skin.dp(this@MainActivity, 10f))
            background = Skin.rounded(Skin.SURFACE_HIGH, 12f, this@MainActivity)
        }
        private val autoAccept = android.widget.Switch(this@MainActivity).apply {
            isChecked = engine.autoAccept()
            setTextColor(Skin.TEXT)
            setOnCheckedChangeListener { _, checked -> engine.setAutoAccept(checked) }
        }
        private val permissionText = Skin.text(this@MainActivity, "", 11f, Skin.VARIANT)

        init {
            root.addView(content)
            content.addView(card("本机名称") {
                addView(Skin.text(this@MainActivity, "对方在搜索和任务里看到的名字", 10.5f, Skin.VARIANT))
                addView(nameEdit, LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = Skin.dp(this@MainActivity, 8f)
                })
                addView(Skin.smallButton(this@MainActivity, "保存名称", Skin.PRIMARY, Skin.ON_PRIMARY).apply {
                    setOnClickListener {
                        engine.setDisplayName(nameEdit.text.toString())
                        toast("名称已保存")
                        renderState()
                    }
                }, LinearLayout.LayoutParams(-2, Skin.dp(this@MainActivity, 36f)).apply {
                    topMargin = Skin.dp(this@MainActivity, 8f)
                })
            })
            content.addView(card("接收") {
                val row = Skin.row(this@MainActivity)
                row.addView(Skin.text(this@MainActivity, "自动接收文件", 13f), LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(autoAccept)
                addView(row)
                addView(Skin.text(this@MainActivity, "关闭时需要确认；已中断的任务恢复时不再重复确认", 10.5f, Skin.VARIANT).apply {
                    setPadding(0, Skin.dp(this@MainActivity, 6f), 0, 0)
                })
                addView(Skin.text(this@MainActivity, "接收位置：下载/SummerRead", 11f, Skin.PRIMARY).apply {
                    setPadding(0, Skin.dp(this@MainActivity, 10f), 0, 0)
                })
            })
            content.addView(card("维护") {
                addView(Skin.smallButton(this@MainActivity, "清理已完成记录", Skin.SURFACE_HIGH, Skin.TEXT).apply {
                    setOnClickListener {
                        engine.store.clearFinished()
                        transfersPage.refresh(engine.tasks())
                        toast("已清理")
                    }
                }, LinearLayout.LayoutParams(-2, Skin.dp(this@MainActivity, 36f)))
                addView(Skin.text(this@MainActivity, "协议 v1 · 16 KiB 分块 · SHA-256 校验 · 断点续传", 10.5f, Skin.VARIANT).apply {
                    setPadding(0, Skin.dp(this@MainActivity, 10f), 0, 0)
                })
            })
            content.addView(card("权限") {
                addView(permissionText)
                addView(Skin.smallButton(this@MainActivity, "授予蓝牙 / 通知权限", Skin.CONTAINER, Skin.TEXT).apply {
                    setOnClickListener { requestBtPermissions() }
                }, LinearLayout.LayoutParams(-2, Skin.dp(this@MainActivity, 36f)).apply {
                    topMargin = Skin.dp(this@MainActivity, 8f)
                })
            })
        }

        fun refresh(state: BtEngine.EngineState) {
            if (!nameEdit.hasFocus()) nameEdit.setText(state.localName)
            val missing = BtPermissions.missingForScan(this@MainActivity) +
                BtPermissions.missingForNotifications(this@MainActivity)
            permissionText.text = if (missing.isEmpty()) "蓝牙与通知权限已授予" else "缺少权限：${missing.size} 项"
            permissionText.setTextColor(if (missing.isEmpty()) Skin.PRIMARY else Skin.ERROR)
        }

        private fun card(title: String, content: android.widget.LinearLayout.() -> Unit): LinearLayout {
            val card = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(Skin.dp(this@MainActivity, 16f), Skin.dp(this@MainActivity, 14f), Skin.dp(this@MainActivity, 16f), Skin.dp(this@MainActivity, 14f))
                background = Skin.rounded(Skin.SURFACE, 20f, this@MainActivity)
                content()
            }
            val wrapper = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, Skin.dp(this@MainActivity, 4f), 0, Skin.dp(this@MainActivity, 8f))
            }
            wrapper.addView(Skin.text(this@MainActivity, title, 13f).apply {
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            wrapper.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = Skin.dp(this@MainActivity, 6f)
            })
            return wrapper
        }
    }

    companion object {
        private const val REQUEST_PICK = 9001
        private const val REQUEST_BT = 9002
        private const val REQUEST_NOTIFICATIONS = 9003
        private const val REQUEST_ENABLE_BT = 9004
    }
}
