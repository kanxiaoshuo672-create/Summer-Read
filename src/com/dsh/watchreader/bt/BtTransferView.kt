package com.dsh.watchreader.bt

import com.dsh.srbt.model.TaskState

import com.dsh.srbt.model.BtPeer

import com.dsh.srbt.model.TextMessage

import com.dsh.srbt.model.BtPermissions
import com.dsh.srbt.model.BtUtil
import com.dsh.srbt.link.ConnectionPhase
import com.dsh.srbt.model.TransferTask
import com.dsh.watchreader.viewmodel.model
import com.dsh.watchreader.imports.placeTransferButton
import android.app.Dialog
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.widget.Toast
import com.dsh.srbt.BtEngine
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.imports.TransferHubView
import com.dsh.watchreader.Ui
import com.dsh.watchreader.ui.library.LibraryGeometry
import com.dsh.watchreader.imports.transferButton
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Bluetooth home: connection state, listen toggle, send, tasks and a text smoke test. */
internal class BtTransferView(host: ScreenHost) : Screen(host) {
    private val engine = BtEngine.get(context)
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
    private var offerDialog: Dialog? = null
    private var autoListenAsked = false
    private val appVersion: String = try {
        host.appVersion()
    } catch (_: Exception) {
        "?"
    }

    private val connectButton = transferButton(host, "连接手机", Ui.C_PRIMARY, Ui.C_ON_PRIMARY) {
        host.setScreen(BtDevicesView(host))
    }
    private val listenButton = transferButton(host, "允许连接", Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER) {
        toggleListening()
    }
    private val sendButton = transferButton(host, "选择书籍发送", Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER) {
        host.setScreen(BtFilePickerView(host))
    }
    private val tasksButton = transferButton(host, "传输任务", Ui.C_TERTIARY_CONTAINER, Ui.C_ON_TERTIARY_CONTAINER) {
        host.setScreen(BtTasksView(host))
    }
    private val textButton = transferButton(host, "发送测试消息", Ui.C_TERTIARY_CONTAINER, Ui.C_ON_TERTIARY_CONTAINER) {
        sendTestText()
    }
    private val backButton = transferButton(host, "返回传书", Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER) {
        host.setScreen(TransferHubView(host))
    }

    private val listener = object : BtEngine.Listener {
        override fun onStateChanged(state: BtEngine.EngineState) {
            if (state.phase == ConnectionPhase.CONNECTED) BtService.start(context)
            refresh()
        }

        override fun onTasksChanged(tasks: List<TransferTask>) = refresh()

        override fun onTextMessage(message: TextMessage, from: BtPeer?) = refresh()

        override fun onOffer(task: TransferTask) {
            post { showOffer(task) }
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
        if (!state.adapterEnabled || !BtPermissions.canConnect(context)) return
        autoListenAsked = true
        if (!state.listening) {
            BtService.start(context)
            engine.startListening()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec).toFloat()
        val h = MeasureSpec.getSize(heightMeasureSpec).toFloat()
        unit = minOf(Ui.unit(context), h / 250f)
        val pad = maxOf(
            24 * unit,
            LibraryGeometry.bandInset(
                w.toInt(), h.toInt(), 30 * unit, 66 * unit, 30 * unit, 66 * unit, unit,
            ),
        )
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
        val palette = Ui.palette(context)
        val state = engine.snapshot()
        canvas.drawColor(palette[Ui.C_BG])
        title.textSize = Ui.sp(context, Ui.T_TITLE)
        title.color = palette[Ui.C_ON_SURFACE]
        val heading = "蓝牙传书"
        canvas.drawText(
            heading, (width - title.measureText(heading)) / 2f,
            Ui.baseline(title.ascent(), title.descent(), 25 * unit), title,
        )

        card.color = Ui.cardLowColor(context, palette)
        Ui.drawSurface(context, canvas, cardRect, card, first = true, last = true)
        Ui.drawSurfaceStroke(
            context, canvas, cardRect, palette[Ui.C_OUTLINE], first = true, last = true,
        )
        canvas.save()
        Ui.clipSurface(context, canvas, cardRect, first = true, last = true)
        body.textSize = 12.5f * unit
        body.color = palette[Ui.C_ON_SURFACE]
        val status = statusLine(state)
        val textLeft = cardRect.left + 12 * unit
        val textWidth = cardRect.width() - 24 * unit
        canvas.drawText(
            Ui.ellipsis(body, status, textWidth), textLeft,
            Ui.baseline(body.ascent(), body.descent(), cardRect.top + 18 * unit), body,
        )
        small.textSize = 10f * unit
        small.color = palette[Ui.C_ON_SURFACE_VARIANT]
        val message = engine.recentMessages().firstOrNull()
        val detail = if (message != null) "收到：${message.text}" else detailLine(state)
        canvas.drawText(
            Ui.ellipsis(small, detail, textWidth), textLeft,
            Ui.baseline(small.ascent(), small.descent(), cardRect.top + 32 * unit), small,
        )
        canvas.restore()
    }

    override fun onBack(): Boolean {
        host.setScreen(TransferHubView(host))
        return true
    }

    override fun onDetachedFromWindow() {
        engine.removeListener(listener)
        offerDialog?.dismiss()
        offerDialog = null
        super.onDetachedFromWindow()
    }

    private fun refresh() {
        post {
            if (host.currentScreen !== this) return@post
            val state = engine.snapshot()
            listenButton.isEnabled = state.adapterAvailable
            listenButton.text = when {
                !state.adapterEnabled -> "开启蓝牙"
                state.listening -> "停止接收"
                else -> "允许连接"
            }
            textButton.isEnabled = state.phase == ConnectionPhase.CONNECTED
            val active = engine.tasks().count {
                it.state == TaskState.TRANSFERRING ||
                    it.state == TaskState.WAITING_ACCEPT ||
                    it.state == TaskState.QUEUED ||
                    it.state == TaskState.INTERRUPTED
            }
            tasksButton.text = if (active > 0) "传输任务（$active）" else "传输任务"
            invalidate()
        }
    }

    private fun toggleListening() {
        val state = engine.snapshot()
        if (!state.adapterAvailable) {
            Toast.makeText(context, "此设备没有蓝牙", Toast.LENGTH_SHORT).show()
            return
        }
        if (!state.adapterEnabled) {
            host.requestEnableBluetooth()
            return
        }
        if (BtPermissions.missingForScan(context).isNotEmpty()) {
            Toast.makeText(context, BtPermissions.humanMessage(BtPermissions.missingForScan(context)), Toast.LENGTH_LONG).show()
            host.requestBtPermissions()
            return
        }
        if (engine.snapshot().listening) {
            engine.stopListening()
            BtService.stop(context)
            refresh()
        } else {
            BtService.start(context)
            if (!engine.startListening()) {
                BtService.stop(context)
            }
            refresh()
        }
    }

    private fun sendTestText() {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        if (engine.sendText("来自 ${engine.identity.displayName} 的测试消息 · $time")) {
            Toast.makeText(context, "已发送", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showOffer(task: TransferTask) {
        if (host.currentScreen !== this || offerDialog?.isShowing == true) return
        val dialog = BtDialogs.offer(host, engine, task)
        dialog.setOnDismissListener { offerDialog = null }
        offerDialog = dialog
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
