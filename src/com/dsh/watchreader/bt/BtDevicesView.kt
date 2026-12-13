package com.dsh.watchreader.bt

import com.dsh.srbt.model.BtDeviceInfo
import com.dsh.srbt.model.BtPermissions
import com.dsh.srbt.link.ConnectionPhase
import com.dsh.srbt.model.TransferTask
import com.dsh.watchreader.imports.placeTransferButton
import android.app.AlertDialog
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.Toast
import com.dsh.srbt.BtEngine
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.ui.M3eControls
import com.dsh.watchreader.imports.transferButton
import kotlin.math.abs

/** Paired and discovered devices; tap a paired device to connect, an unpaired one to pair. */
internal class BtDevicesView(host: ScreenHost) : Screen(host) {
    private val engine = BtEngine.get(context)
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.TITLE_FACE }
    private val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scanRect = RectF()
    private val backRect = RectF()
    private var unit = 0f
    private var listTop = 0f
    private var listBottom = 0f
    private var rowHeight = 0f
    private var scroll = 0f
    private var rows: List<BtDeviceInfo> = emptyList()

    private var downY = 0f
    private var scrollStart = 0f
    private var dragging = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val scanButton = transferButton(host, "搜索附近设备", Ui.C_PRIMARY, Ui.C_ON_PRIMARY) {
        handleScanButton()
    }
    private val backButton = transferButton(host, "返回", Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER) {
        host.setScreen(BtTransferView(host))
    }

    private val listener = object : BtEngine.Listener {
        override fun onStateChanged(state: BtEngine.EngineState) { refresh() }

        override fun onDevicesChanged(devices: List<BtDeviceInfo>) = refresh()

        override fun onTasksChanged(tasks: List<TransferTask>) = Unit
    }

    override fun onShown() {
        engine.addListener(listener)
        refresh()
    }

    override fun onResume() = refresh()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = MeasureSpec.getSize(heightMeasureSpec).toFloat()
        val w = MeasureSpec.getSize(widthMeasureSpec).toFloat()
        unit = minOf(Ui.unit(context), h / 250f)
        scanRect.set(40 * unit, 50 * unit, w - 40 * unit, 84 * unit)
        listTop = 90 * unit
        listBottom = h - 58 * unit
        rowHeight = 34 * unit
        backRect.set(w * .28f, h - 50 * unit, w * .72f, h - 12 * unit)
        scanButton.placeTransferButton(scanRect, unit, 12f)
        backButton.placeTransferButton(backRect, unit, 12f)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onDraw(canvas: Canvas) {
        val palette = Ui.palette(context)
        canvas.drawColor(palette[Ui.C_BG])
        title.textSize = Ui.T_TITLE * unit
        title.color = palette[Ui.C_ON_SURFACE]
        canvas.drawText("选择设备", (width - title.measureText("选择设备")) / 2f, 26 * unit, title)
        small.textSize = 9.5f * unit
        small.color = palette[Ui.C_ON_SURFACE_VARIANT]
        val subtitle = when {
            !engine.snapshot().adapterEnabled -> "蓝牙未开启"
            engine.snapshot().scanning -> "正在搜索附近设备…"
            else -> "点已配对设备连接，未配对设备先配对"
        }
        canvas.drawText(Ui.ellipsis(small, subtitle, width - 40 * unit), 20 * unit, 43 * unit, small)

        clampScroll()
        canvas.save()
        canvas.clipRect(0f, listTop, width.toFloat(), listBottom)
        if (rows.isEmpty()) {
            namePaint.textSize = 11 * unit
            namePaint.color = palette[Ui.C_ON_SURFACE_VARIANT]
            canvas.drawText("没有找到设备", (width - namePaint.measureText("没有找到设备")) / 2f, listTop + 42 * unit, namePaint)
            canvas.drawText(
                "请确认手机已打开蓝牙传书",
                (width - namePaint.measureText("请确认手机已打开蓝牙传书")) / 2f,
                listTop + 62 * unit,
                namePaint,
            )
        } else {
            rows.forEachIndexed { index, device ->
                val top = listTop + index * rowHeight - scroll
                if (top > listBottom || top + rowHeight < listTop) return@forEachIndexed
                card.color = palette[Ui.C_SURFACE]
                canvas.drawRoundRect(
                    14 * unit, top + 2 * unit, width - 14 * unit, top + rowHeight - 4 * unit,
                    12 * unit, 12 * unit, card,
                )
                namePaint.textSize = 11.5f * unit
                namePaint.color = palette[Ui.C_ON_SURFACE]
                canvas.drawText(
                    Ui.ellipsis(namePaint, device.displayName, width - 96 * unit),
                    24 * unit, top + 16 * unit, namePaint,
                )
                small.textSize = 8.5f * unit
                small.color = palette[Ui.C_ON_SURFACE_VARIANT]
                val state = if (device.bonded) "已配对" else "未配对 · 点按配对"
                val hint = device.channelHint
                val detail = if (hint.isBlank()) "${device.address} · $state"
                else "${device.address} · $state · $hint"
                canvas.drawText(
                    Ui.ellipsis(small, detail, width - 96 * unit),
                    24 * unit, top + 30 * unit, small,
                )
                val phase = engine.snapshot().phase
                if (phase == ConnectionPhase.CONNECTING || phase == ConnectionPhase.HANDSHAKING) {
                    small.color = palette[Ui.C_PRIMARY]
                    canvas.drawText("连接中…", width - 68 * unit, top + 23 * unit, small)
                }
            }
        }
        canvas.restore()
    }

    override fun onBack(): Boolean {
        host.setScreen(BtTransferView(host))
        return true
    }

    override fun onDetachedFromWindow() {
        engine.removeListener(listener)
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = event.y
                scrollStart = scroll
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(event.y - downY) > touchSlop) dragging = true
                if (dragging) {
                    scroll = scrollStart - (event.y - downY)
                    clampScroll()
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging && event.y in listTop..listBottom) {
                    val index = ((event.y - listTop + scroll) / rowHeight).toInt()
                    rows.getOrNull(index)?.let(::connect)
                }
                dragging = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun handleRotary(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_SCROLL) return false
        var delta = event.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (delta == 0f) delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (delta == 0f || !delta.isFinite()) return false
        scroll -= Ui.dp(context, host.settings.current.crownScrollDp(delta))
        clampScroll()
        invalidate()
        return true
    }

    private fun connect(device: BtDeviceInfo) {
        if (!engine.isAdapterEnabled()) {
            host.requestEnableBluetooth()
            return
        }
        if (BtPermissions.missingForConnect(context).isNotEmpty()) {
            host.requestBtPermissions()
            return
        }
        AlertDialog.Builder(M3eControls.context(host))
            .setTitle(if (device.bonded) "连接设备" else "配对设备")
            .setMessage("${device.displayName}\n${device.address}")
            .setPositiveButton(if (device.bonded) "连接" else "配对") { _, _ -> doConnect(device) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun doConnect(device: BtDeviceInfo) {
        if (device.bonded) {
            engine.connect(device.address)
            Toast.makeText(context, "正在连接 ${device.displayName}", Toast.LENGTH_SHORT).show()
        } else if (engine.createBond(device.address)) {
            Toast.makeText(context, "正在配对，完成后再次点按连接", Toast.LENGTH_LONG).show()
        }
    }

    private fun handleScanButton() {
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
        if (state.scanning) engine.cancelScan() else engine.scan()
        refresh()
    }

    private fun refresh() {
        post {
            if (host.currentScreen !== this) return@post
            rows = engine.devices()
            val state = engine.snapshot()
            scanButton.text = when {
                !state.adapterEnabled -> "开启蓝牙"
                BtPermissions.missingForScan(context).isNotEmpty() -> "授权蓝牙"
                state.scanning -> "停止搜索"
                else -> "搜索附近设备"
            }
            clampScroll()
            invalidate()
        }
    }

    private fun clampScroll() {
        val max = (rows.size * rowHeight - (listBottom - listTop)).coerceAtLeast(0f)
        scroll = scroll.coerceIn(0f, max)
    }

    private object MeasureSpec {
        fun getSize(spec: Int): Int = android.view.View.MeasureSpec.getSize(spec)
    }
}
