package com.dsh.watchreader.bt

import com.dsh.srbt.link.ConnectionPhase

import com.dsh.srbt.model.BtUtil
import com.dsh.srbt.model.TaskDirection
import com.dsh.srbt.model.TaskState
import com.dsh.srbt.model.TransferTask
import com.dsh.watchreader.imports.placeTransferButton
import android.app.Dialog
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
import com.dsh.watchreader.imports.transferButton
import kotlin.math.abs

/**
 * 传输任务页：更大的 M3E 卡片（文件名、方向/状态、进度与操作），支持滚动、点按暂停/继续、
 * 长按取消。卡片高度从 46 提升到 62，进度条改为整宽，状态和操作不再挤在右侧一个小区域。
 */
internal class BtTasksView(host: ScreenHost) : Screen(host) {
    private val engine = BtEngine.get(context)
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.TITLE_FACE }
    private val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.TITLE_FACE }
    private val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val backRect = RectF()
    private var unit = 0f
    private var listTop = 0f
    private var listBottom = 0f
    private var rowHeight = 0f
    private var cardLeft = 0f
    private var cardRight = 0f
    private var scroll = 0f
    private var rows: List<TransferTask> = emptyList()
    private var pressedRow = -1
    private var offerDialog: Dialog? = null

    private var downY = 0f
    private var scrollStart = 0f
    private var downTime = 0L
    private var dragging = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val backButton = transferButton(host, "返回", Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER) {
        host.setScreen(BtTransferView(host))
    }

    private val listener = object : BtEngine.Listener {
        override fun onStateChanged(state: BtEngine.EngineState) { refresh() }

        override fun onTasksChanged(tasks: List<TransferTask>) = refresh()

        override fun onOffer(task: TransferTask) {
            post { showOffer(task) }
        }
    }

    override fun onShown() {
        engine.addListener(listener)
        if (engine.snapshot().phase == ConnectionPhase.CONNECTED) BtService.start(context)
        refresh()
    }

    override fun onResume() = refresh()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = MeasureSpec.getSize(heightMeasureSpec).toFloat()
        val w = MeasureSpec.getSize(widthMeasureSpec).toFloat()
        unit = minOf(Ui.unit(context), h / 250f)
        // 与设置页一致的圆屏安全宽度：卡片不再被圆边切掉左右角。
        val pad = maxOf(w * .10f, 22 * unit)
        cardLeft = pad
        cardRight = w - pad
        listTop = 46 * unit
        listBottom = h - 44 * unit
        rowHeight = 62 * unit
        backRect.set(w * .35f, h - 38 * unit, w * .65f, h - 8 * unit)
        backButton.placeTransferButton(backRect, unit, 11.5f)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onDraw(canvas: Canvas) {
        val palette = Ui.palette(context)
        canvas.drawColor(palette[Ui.C_BG])
        title.textSize = Ui.T_TITLE * unit
        title.color = palette[Ui.C_ON_SURFACE]
        val heading = "传输任务"
        canvas.drawText(heading, (width - title.measureText(heading)) / 2f, 24 * unit, title)
        small.textSize = 9 * unit
        small.color = palette[Ui.C_ON_SURFACE_VARIANT]
        val hint = "点按暂停 / 继续，长按取消"
        canvas.drawText(hint, (width - small.measureText(hint)) / 2f, 39 * unit, small)

        clampScroll()
        canvas.save()
        canvas.clipRect(0f, listTop, width.toFloat(), listBottom)
        if (rows.isEmpty()) drawEmpty(canvas, palette)
        rows.forEachIndexed { index, task ->
            val top = listTop + index * rowHeight - scroll
            if (top + rowHeight < listTop || top > listBottom) return@forEachIndexed
            drawRow(canvas, palette, task, index, top)
        }
        canvas.restore()
        Ui.drawScrollBlur(
            canvas, 0f, listTop, width.toFloat(), listBottom, palette[Ui.C_BG],
            scroll, maxScroll(), 14 * unit,
        )
    }

    private fun drawEmpty(canvas: Canvas, palette: IntArray) {
        body.textSize = 11.5f * unit
        body.color = palette[Ui.C_ON_SURFACE_VARIANT]
        val empty = "还没有传输任务"
        canvas.drawText(empty, (width - body.measureText(empty)) / 2f, listTop + 44 * unit, body)
        small.textSize = 9 * unit
        small.color = palette[Ui.C_ON_SURFACE_VARIANT]
        val tip = "手机发送书籍后会出现在这里"
        canvas.drawText(tip, (width - small.measureText(tip)) / 2f, listTop + 62 * unit, small)
    }

    private fun drawRow(canvas: Canvas, palette: IntArray, task: TransferTask, index: Int, top: Float) {
        val d = unit
        val cardTop = top + 2 * d
        val cardBottom = top + rowHeight - 2 * d
        card.color = if (pressedRow == index) palette[Ui.C_SURFACE_HIGH] else palette[Ui.C_SURFACE]
        canvas.drawRoundRect(cardLeft, cardTop, cardRight, cardBottom, 18 * d, 18 * d, card)

        val left = cardLeft + 14 * d
        val right = cardRight - 14 * d
        val action = actionLabel(task)
        body.textSize = 9.5f * d
        val actionWidth = if (action.isEmpty()) 0f else body.measureText(action)
        val stateWidth = (right - left - if (actionWidth > 0f) actionWidth + 8 * d else 0f).coerceAtLeast(1f)

        namePaint.textSize = 12 * d
        namePaint.color = palette[Ui.C_ON_SURFACE]
        canvas.drawText(
            Ui.ellipsis(namePaint, task.displayName, right - left),
            left, cardTop + 20 * d, namePaint,
        )

        body.textSize = 10 * d
        body.color = if (task.state == TaskState.FAILED) palette[Ui.C_ERROR] else palette[Ui.C_ON_SURFACE_VARIANT]
        val direction = if (task.direction == TaskDirection.SEND) "发送" else "接收"
        canvas.drawText(
            Ui.ellipsis(body, "$direction · ${stateLabel(task)}", stateWidth),
            left, cardTop + 34 * d, body,
        )
        if (action.isNotEmpty()) {
            body.color = palette[Ui.C_PRIMARY]
            canvas.drawText(action, right - actionWidth, cardTop + 34 * d, body)
        }

        small.textSize = 9 * d
        small.color = palette[Ui.C_ON_SURFACE_VARIANT]
        var detail = "${BtUtil.formatBytes(task.confirmedOffset)} / ${BtUtil.formatBytes(task.size)}"
        if (task.state == TaskState.TRANSFERRING && task.startedAt > 0L) {
            val elapsed = (System.currentTimeMillis() - task.startedAt).coerceAtLeast(1000L)
            val speed = task.confirmedOffset * 1000L / elapsed
            if (speed > 0) detail += " · ${BtUtil.formatBytes(speed)}/s"
        }
        canvas.drawText(Ui.ellipsis(small, detail, right - left - 46 * d), left, cardTop + 46 * d, small)

        val fraction = if (task.state == TaskState.COMPLETED) 1f else task.progress.coerceIn(0f, 1f)
        val percent = "${(fraction * 100).toInt()}%"
        if (task.state == TaskState.FAILED) small.color = palette[Ui.C_ERROR]
        canvas.drawText(percent, right - small.measureText(percent), cardTop + 46 * d, small)

        val barTop = cardTop + 50 * d
        val barColor = if (task.state == TaskState.FAILED) palette[Ui.C_ERROR] else palette[Ui.C_PRIMARY]
        Ui.drawProgressBar(
            context, canvas, left, barTop, right, barTop + 4 * d,
            fraction, palette[Ui.C_SURFACE_HIGH], barColor,
        )
    }

    override fun onBack(): Boolean {
        host.setScreen(BtTransferView(host))
        return true
    }

    override fun onDetachedFromWindow() {
        engine.removeListener(listener)
        offerDialog?.dismiss()
        offerDialog = null
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = event.y
                scrollStart = scroll
                downTime = System.currentTimeMillis()
                dragging = false
                pressedRow = rowAt(event.y)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(event.y - downY) > touchSlop) {
                    dragging = true
                    pressedRow = -1
                }
                if (dragging) {
                    scroll = scrollStart - (event.y - downY)
                    clampScroll()
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val index = rowAt(event.y)
                if (!dragging && index >= 0) {
                    val task = rows.getOrNull(index)
                    if (task != null) {
                        if (System.currentTimeMillis() - downTime > 650L) cancel(task) else actOn(task)
                    }
                }
                dragging = false
                pressedRow = -1
                invalidate()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                pressedRow = -1
                invalidate()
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

    private fun rowAt(y: Float): Int {
        if (y < listTop || y > listBottom) return -1
        val index = ((y - listTop + scroll) / rowHeight).toInt()
        return if (index in rows.indices) index else -1
    }

    private fun actOn(task: TransferTask) {
        when (task.state) {
            TaskState.WAITING_ACCEPT -> {
                if (task.direction == TaskDirection.RECEIVE) {
                    engine.acceptOffer(task.id)
                    Toast.makeText(context, "已接受，开始接收", Toast.LENGTH_SHORT).show()
                } else {
                    engine.pauseTask(task.id)
                }
            }
            TaskState.TRANSFERRING -> {
                engine.pauseTask(task.id)
                Toast.makeText(context, "已暂停", Toast.LENGTH_SHORT).show()
            }
            TaskState.PAUSED, TaskState.INTERRUPTED, TaskState.FAILED, TaskState.QUEUED -> {
                engine.retryTask(task.id)
                val message = if (task.direction == TaskDirection.RECEIVE) "等待手机重新发送" else "已加入重试"
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
            TaskState.COMPLETED -> {
                val name = task.savedName
                if (task.direction == TaskDirection.RECEIVE && name != null) {
                    host.openBook(name)
                }
            }
            TaskState.CANCELLED -> Toast.makeText(context, "任务已取消", Toast.LENGTH_SHORT).show()
            TaskState.PREPARING -> Toast.makeText(context, "正在准备文件", Toast.LENGTH_SHORT).show()
        }
        refresh()
    }

    private fun cancel(task: TransferTask) {
        if (task.state.terminal) return
        BtDialogs.cancel(host, engine, task)
    }

    private fun showOffer(task: TransferTask) {
        if (host.currentScreen !== this || offerDialog?.isShowing == true) return
        val dialog = BtDialogs.offer(host, engine, task)
        dialog.setOnDismissListener { offerDialog = null }
        offerDialog = dialog
    }

    private fun stateLabel(task: TransferTask): String = when (task.state) {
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

    private fun actionLabel(task: TransferTask): String = when (task.state) {
        TaskState.WAITING_ACCEPT -> if (task.direction == TaskDirection.RECEIVE) "接收" else "暂停"
        TaskState.TRANSFERRING -> "暂停"
        TaskState.PAUSED, TaskState.INTERRUPTED, TaskState.FAILED, TaskState.QUEUED -> "继续"
        TaskState.COMPLETED -> if (task.direction == TaskDirection.RECEIVE) "打开" else ""
        else -> ""
    }

    private fun refresh() {
        post {
            if (host.currentScreen !== this) return@post
            val next = engine.tasks().take(30)
            if (next.size != rows.size) pressedRow = -1
            rows = next
            clampScroll()
            invalidate()
        }
    }

    private fun maxScroll(): Float =
        (rows.size * rowHeight - (listBottom - listTop)).coerceAtLeast(0f)

    private fun clampScroll() {
        scroll = scroll.coerceIn(0f, maxScroll())
    }

    private object MeasureSpec {
        fun getSize(spec: Int): Int = android.view.View.MeasureSpec.getSize(spec)
    }
}
