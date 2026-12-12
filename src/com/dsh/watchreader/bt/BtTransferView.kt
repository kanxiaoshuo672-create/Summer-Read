package com.dsh.watchreader.bt

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.widget.Toast
import com.dsh.srbt.BtEngine
import com.dsh.srbt.BtPermissions
import com.dsh.srbt.BtUtil
import com.dsh.srbt.ConnectionPhase
import com.dsh.srbt.TransferTask
import com.dsh.watchreader.Screen
import com.dsh.watchreader.MainActivity
import com.dsh.watchreader.TransferHubView
import com.dsh.watchreader.Ui
import com.dsh.watchreader.placeTransferButton
import com.dsh.watchreader.transferButton
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Bluetooth home: connection state, listen toggle, send, tasks and a text smoke test. */
class BtTransferView(activity: MainActivity) : Screen(activity) {
    private val engine = BtEngine.get(activity)
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.TITLE_FACE }
    private val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardRect = RectF()
    private val connectRect = RectF()
    private val listenRect = RectF()
    private val sendRect = RectF()
    private val tasksRect = RectF()
    private val textRect = RectF()
    private val backRect = RectF()
    private var unit = 0f
    private var offerDialog: AlertDialog? = null
    private var autoListenAsked = false
    private val appVersion: String = try {
        act.packageManager.getPackageInfo(act.packageName, 0).versionName ?: "?"
    } catch (_: Exception) {
        "?"
    }

    private val connectButton = transferButton(act, "连接手机", Ui.C_PRIMARY, Ui.C_ON_PRIMARY) {
        act.setScreen(BtDevicesView(act))
    }
    private val listenButton = transferButton(act, "允许连接", Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER) {
        toggleListening()
    }
    private val sendButton = transferButton(act, "选择书籍发送", Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER) {
        act.setScreen(BtFilePickerView(act))
    }
    private val tasksButton = transferButton(act, "传输任务", Ui.C_TERTIARY_CONTAINER, Ui.C_ON_TERTIARY_CONTAINER) {
        act.setScreen(BtTasksView(act))
    }
    private val textButton = transferButton(act, "发送测试消息", Ui.C_TERTIARY_CONTAINER, Ui.C_ON_TERTIARY_CONTAINER) {
        sendTestText()
    }
    private val backButton = transferButton(act, "返回传书", Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER) {
        act.setScreen(TransferHubView(act))
    }

    private val listener = object : BtEngine.Listener {
        override fun onStateChanged(state: BtEngine.EngineState) {
            if (state.phase == ConnectionPhase.CONNECTED) BtService.start(act)
            refresh()
        }

        override fun onTasksChanged(tasks: List<TransferTask>) = refresh()

        override fun onTextMessage(message: com.dsh.srbt.TextMessage, from: com.dsh.srbt.BtPeer?) = refresh()

        override fun onOffer(task: TransferTask) {
            act.runOnUiThread { showOffer(task) }
        }
    }

    override fun onShown() {
        engine.addListener(listener)
        ensureAutoListen()
        refresh()
    }

    override fun onResume() {
        ensureAutoListen()
        refresh()
    }

    /** Opening this page means the user wants to pair; keep the BLE L2CAP server up by default. */
    private fun ensureAutoListen() {
        if (autoListenAsked) return
        val state = engine.snapshot()
        if (!state.adapterEnabled || !BtPermissions.canConnect(act)) return
        autoListenAsked = true
        if (!state.listening) {
            BtService.start(act)
            engine.startListening()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec).toFloat()
        val h = MeasureSpec.getSize(heightMeasureSpec).toFloat()
        unit = minOf(Ui.unit(act), h / 250f)
        val pad = 24 * unit
        cardRect.set(pad, 30 * unit, w - pad, 66 * unit)
        connectRect.set(pad, 70 * unit, w / 2f - 3 * unit, 98 * unit)
        listenRect.set(w / 2f + 3 * unit, 70 * unit, w - pad, 98 * unit)
        sendRect.set(pad, 102 * unit, w - pad, 130 * unit)
        tasksRect.set(pad, 134 * unit, w - pad, 162 * unit)
        textRect.set(pad, 166 * unit, w - pad, 190 * unit)
        backRect.set(w * .24f, h - 52 * unit, w * .76f, h - 12 * unit)
        connectButton.placeTransferButton(connectRect, unit, 12f)
        listenButton.placeTransferButton(listenRect, unit, 12f)
        sendButton.placeTransferButton(sendRect, unit, 12.5f)
        tasksButton.placeTransferButton(tasksRect, unit, 12.5f)
        textButton.placeTransferButton(textRect, unit, 11f)
        backButton.placeTransferButton(backRect, unit, 12f)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onDraw(canvas: Canvas) {
        val palette = Ui.palette(act)
        val state = engine.snapshot()
        canvas.drawColor(palette[Ui.C_BG])
        title.textSize = Ui.T_HEADLINE * unit
        title.color = palette[Ui.C_ON_SURFACE]
        val heading = "蓝牙传书"
        canvas.drawText(heading, (width - title.measureText(heading)) / 2f, 25 * unit, title)

        card.color = palette[Ui.C_SURFACE]
        canvas.drawRoundRect(cardRect, 18 * unit, 18 * unit, card)
        body.textSize = 12.5f * unit
        body.color = palette[Ui.C_ON_SURFACE]
        val status = statusLine(state)
        canvas.drawText(Ui.ellipsis(body, status, cardRect.width() - 24 * unit), cardRect.left + 12 * unit, cardRect.top + 18 * unit, body)
        small.textSize = 9.5f * unit
        small.color = palette[Ui.C_ON_SURFACE_VARIANT]
        val message = engine.recentMessages().firstOrNull()
        val detail = if (message != null) "收到：${message.text}" else detailLine(state)
        canvas.drawText(Ui.ellipsis(small, detail, cardRect.width() - 24 * unit), cardRect.left + 12 * unit, cardRect.top + 32 * unit, small)
    }

    override fun onBack(): Boolean {
        act.setScreen(TransferHubView(act))
        return true
    }

    override fun onDetachedFromWindow() {
        engine.removeListener(listener)
        offerDialog?.dismiss()
        offerDialog = null
        super.onDetachedFromWindow()
    }

    private fun refresh() {
        act.runOnUiThread {
            if (act.screen !== this) return@runOnUiThread
            val state = engine.snapshot()
            listenButton.isEnabled = state.adapterAvailable
            listenButton.text = when {
                !state.adapterEnabled -> "开启蓝牙"
                state.listening -> "停止接收"
                else -> "允许连接"
            }
            textButton.isEnabled = state.phase == ConnectionPhase.CONNECTED
            val active = engine.tasks().count {
                it.state == com.dsh.srbt.TaskState.TRANSFERRING ||
                    it.state == com.dsh.srbt.TaskState.WAITING_ACCEPT ||
                    it.state == com.dsh.srbt.TaskState.QUEUED ||
                    it.state == com.dsh.srbt.TaskState.INTERRUPTED
            }
            tasksButton.text = if (active > 0) "传输任务（$active）" else "传输任务"
            invalidate()
        }
    }

    private fun toggleListening() {
        val state = engine.snapshot()
        if (!state.adapterAvailable) {
            Toast.makeText(act, "此设备没有蓝牙", Toast.LENGTH_SHORT).show()
            return
        }
        if (!state.adapterEnabled) {
            act.requestEnableBluetooth()
            return
        }
        if (BtPermissions.missingForScan(act).isNotEmpty()) {
            Toast.makeText(act, BtPermissions.humanMessage(BtPermissions.missingForScan(act)), Toast.LENGTH_LONG).show()
            act.requestBtPermissions()
            return
        }
        if (engine.snapshot().listening) {
            engine.stopListening()
            BtService.stop(act)
            refresh()
        } else {
            BtService.start(act)
            if (!engine.startListening()) {
                BtService.stop(act)
            }
            refresh()
        }
    }

    private fun sendTestText() {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        if (engine.sendText("来自 ${engine.identity.displayName} 的测试消息 · $time")) {
            Toast.makeText(act, "已发送", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showOffer(task: TransferTask) {
        if (act.screen !== this || offerDialog?.isShowing == true) return
        offerDialog = AlertDialog.Builder(act)
            .setTitle("接收文件")
            .setMessage("${task.fileName}\n${BtUtil.formatBytes(task.size)} · 来自 ${task.peerName.ifBlank { "手机" }}")
            .setPositiveButton("接收") { _, _ -> engine.acceptOffer(task.id) }
            .setNegativeButton("拒绝") { _, _ -> engine.rejectOffer(task.id) }
            .setOnDismissListener { offerDialog = null }
            .show()
    }

    private fun statusLine(state: BtEngine.EngineState): String = when {
        !state.adapterAvailable -> "此设备不支持蓝牙"
        !state.adapterEnabled -> "蓝牙未开启"
        state.phase == ConnectionPhase.CONNECTED -> {
            val channel = state.channel
            if (channel.isNullOrBlank()) "已连接 ${state.peer?.name ?: "设备"}"
            else "已连接 ${state.peer?.name ?: "设备"}（$channel）"
        }
        state.phase == ConnectionPhase.CONNECTING -> "正在连接…"
        state.phase == ConnectionPhase.HANDSHAKING -> "正在建立连接…"
        state.listening -> "等待手机连接"
        else -> "未连接"
    }

    private fun detailLine(state: BtEngine.EngineState): String {
        val peer = state.peer
        if (peer != null && state.phase == ConnectionPhase.CONNECTED) {
            val channel = state.channel
            val security = state.security?.let { " · $it" }.orEmpty()
            return if (channel.isNullOrBlank()) "${peer.model} · ${peer.app}$security"
            else "$channel · ${peer.model} · ${peer.app}$security"
        }
        state.lastError?.let { return it }
        return if (state.listening) {
            val channels = state.channels.ifBlank { "BLE L2CAP" }
            "$channels 已启动 · ${state.localName} · v$appVersion"
        } else {
            "监听未启动 · ${state.localName} · v$appVersion"
        }
    }
}

private object MeasureSpec {
    fun getSize(spec: Int): Int = android.view.View.MeasureSpec.getSize(spec)
}
