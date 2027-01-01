package com.dsh.watchreader.bt

import com.dsh.srbt.model.BtDeviceInfo
import com.dsh.srbt.model.BtPermissions
import com.dsh.srbt.link.ConnectionPhase
import com.dsh.srbt.model.TransferTask
import com.dsh.watchreader.imports.placeTransferButton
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
import com.dsh.watchreader.ui.CrownScrollAccelerator
import com.dsh.watchreader.ui.UiCard
import com.dsh.watchreader.ui.library.LibraryGeometry
import com.dsh.watchreader.imports.transferButton
import kotlin.math.abs

/** Paired and discovered devices; tap a paired device to connect, an unpaired one to pair. */
internal class BtDevicesView(host: ScreenHost) : Screen(host) {
    private val engine = BtEngine.get(context)
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.TITLE_FACE }
    private val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pressPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardRect = RectF()
    private val scanRect = RectF()
    private val backRect = RectF()
    private var unit = 0f
    private var listTop = 0f
    private var listBottom = 0f
    private var rowHeight = 0f
    private var scroll = 0f
    private var pressedIndex = -1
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
        rowHeight = (UiCard.Style.REGULAR.minHeight + 6f) * unit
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
        canvas.drawText(
            "选择设备", (width - title.measureText("选择设备")) / 2f,
            Ui.baseline(title.ascent(), title.descent(), 25 * unit), title,
        )
        small.textSize = 10f * unit
        small.color = palette[Ui.C_ON_SURFACE_VARIANT]
        val subtitle = when {
            !engine.snapshot().adapterEnabled -> "蓝牙未开启"
            engine.snapshot().scanning -> "正在搜索附近设备…"
            else -> "点已配对设备连接，未配对设备先配对"
        }
        val subtitleY = Ui.baseline(small.ascent(), small.descent(), 44 * unit)
        val subtitleInset = maxOf(
            20 * unit,
            LibraryGeometry.roundInset(width, height, subtitleY, 2 * unit),
        )
        val shownSubtitle = Ui.ellipsis(small, subtitle, width - 2 * subtitleInset)
        canvas.drawText(shownSubtitle, (width - small.measureText(shownSubtitle)) / 2f, subtitleY, small)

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
            val inset = UiCard.screenSideInset(unit)
            rows.forEachIndexed { index, device ->
                val top = listTop + index * rowHeight - scroll
                if (top > listBottom || top + rowHeight < listTop) return@forEachIndexed
                val cardTop = top + 2 * unit
                val cardBottom = top + rowHeight - 4 * unit
                cardRect.set(inset, cardTop, width - inset, cardBottom)
                card.color = Ui.cardLowColor(context, palette)
                UiCard.draw(context, canvas, cardRect, card, palette[Ui.C_OUTLINE], unit)
                if (index == pressedIndex) {
                    pressPaint.color = Ui.withAlpha(palette[Ui.C_PRIMARY], 28)
                    UiCard.fill(canvas, cardRect, pressPaint, unit)
                }
                canvas.save()
                Ui.clipSurface(context, canvas, cardRect, first = true, last = true)
                val textLeft = inset + 10 * unit
                val textRight = width - inset - 10 * unit
                namePaint.textSize = 11.5f * unit
                namePaint.color = palette[Ui.C_ON_SURFACE]
                val nameY = Ui.baseline(
                    namePaint.ascent(), namePaint.descent(), cardTop + 19 * unit,
                )
                canvas.drawText(
                    Ui.ellipsis(namePaint, device.displayName, textRight - textLeft),
                    textLeft, nameY, namePaint,
                )
                small.textSize = 10f * unit
                small.color = palette[Ui.C_ON_SURFACE_VARIANT]
                val state = if (device.bonded) "已配对" else "未配对 · 点按配对"
                val hint = device.channelHint
                val detail = if (hint.isBlank()) "${device.address} · $state"
                else "${device.address} · $state · $hint"
                canvas.drawText(
                    Ui.ellipsis(small, detail, textRight - textLeft),
                    textLeft,
                    Ui.baseline(small.ascent(), small.descent(), cardTop + 33 * unit),
                    small,
                )
                val phase = engine.snapshot().phase
                if (phase == ConnectionPhase.CONNECTING || phase == ConnectionPhase.HANDSHAKING) {
                    small.color = palette[Ui.C_PRIMARY]
                    canvas.drawText(
                        "连接中…", textRight - small.measureText("连接中…"),
                        Ui.baseline(small.ascent(), small.descent(), cardTop + 33 * unit), small,
                    )
                }
                canvas.restore()
            }
        }
        canvas.restore()
        Ui.drawScrollBlur(
            canvas, 0f, listTop, width.toFloat(), listBottom, palette[Ui.C_BG],
            scroll, maxScroll(), Ui.scrollBlurEdge(context),
        )
    }

    private fun maxScroll(): Float =
        (rows.size * rowHeight - (listBottom - listTop)).coerceAtLeast(0f)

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
                pressedIndex = rowAt(event.y)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(event.y - downY) > touchSlop) {
                    dragging = true
                    pressedIndex = -1
                }
                if (dragging) {
                    scroll = scrollStart - (event.y - downY)
                    clampScroll()
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging && event.y in listTop..listBottom) {
                    val index = rowAt(event.y)
                    rows.getOrNull(index)?.let(::connect)
                }
                dragging = false
                pressedIndex = -1
                invalidate()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                pressedIndex = -1
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun tracksListFling() = true
    override fun listFlingScroll() = scroll
    override fun listFlingMaxScroll() = maxScroll().toInt()
    override fun setListFlingScroll(value: Int) {
        scroll = value.toFloat().coerceIn(0f, maxScroll())
    }

    private val crownScroll = CrownScrollAccelerator()

    override fun handleRotary(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_SCROLL) return false
        var delta = event.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (delta == 0f) delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (delta == 0f || !delta.isFinite()) return false
        scroll -= Ui.dp(context, crownScroll.stepDp(host.settings.current.crownScrollDp(delta), event.eventTime))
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
        BtDialogs.connect(host, device) { doConnect(device) }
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

    private fun rowAt(y: Float): Int {
        if (y < listTop || y > listBottom) return -1
        val index = ((y - listTop + scroll) / rowHeight).toInt()
        return index.takeIf { it in rows.indices } ?: -1
    }

    private fun clampScroll() {
        val max = (rows.size * rowHeight - (listBottom - listTop)).coerceAtLeast(0f)
        scroll = scroll.coerceIn(0f, max)
    }

    private object MeasureSpec {
        fun getSize(spec: Int): Int = android.view.View.MeasureSpec.getSize(spec)
    }
}
