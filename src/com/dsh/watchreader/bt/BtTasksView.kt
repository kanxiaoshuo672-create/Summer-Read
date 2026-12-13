package com.dsh.watchreader.bt

import com.dsh.srbt.model.BtUtil
import com.dsh.srbt.model.TaskDirection
import com.dsh.srbt.model.TaskState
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

/** Transfer queue and history with per-task pause / retry / cancel. */
internal class BtTasksView(host: ScreenHost) : Screen(host) {
    private val engine = BtEngine.get(context)
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.TITLE_FACE }
    private val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val backRect = RectF()
    private var unit = 0f
    private var listTop = 0f
    private var listBottom = 0f
    private var rowHeight = 0f
    private var scroll = 0f
    private var rows: List<TransferTask> = emptyList()
    private var offerDialog: AlertDialog? = null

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
        if (engine.snapshot().phase == com.dsh.srbt.link.ConnectionPhase.CONNECTED) BtService.start(context)
        refresh()
    }

    override fun onResume() = refresh()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = MeasureSpec.getSize(heightMeasureSpec).toFloat()
        val w = MeasureSpec.getSize(widthMeasureSpec).toFloat()
        unit = minOf(Ui.unit(context), h / 250f)
        listTop = 52 * unit
        listBottom = h - 58 * unit
        rowHeight = 46 * unit
        backRect.set(w * .28f, h - 50 * unit, w * .72f, h - 12 * unit)
        backButton.placeTransferButton(backRect, unit, 12f)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onDraw(canvas: Canvas) {
        val palette = Ui.palette(context)
        canvas.drawColor(palette[Ui.C_BG])
        title.textSize = Ui.T_TITLE * unit
        title.color = palette[Ui.C_ON_SURFACE]
        canvas.drawText("传输任务", (width - title.measureText("传输任务")) / 2f, 26 * unit, title)
        small.textSize = 9f * unit
        small.color = palette[Ui.C_ON_SURFACE_VARIANT]
        val hint = "点按暂停 / 继续，长按取消"
        canvas.drawText(hint, (width - small.measureText(hint)) / 2f, 44 * unit, small)

        clampScroll()
        canvas.save()
        canvas.clipRect(0f, listTop, width.toFloat(), listBottom)
        if (rows.isEmpty()) {
            namePaint.textSize = 11 * unit
            namePaint.color = palette[Ui.C_ON_SURFACE_VARIANT]
            canvas.drawText("还没有传输任务", (width - namePaint.measureText("还没有传输任务")) / 2f, listTop + 50 * unit, namePaint)
        }
        rows.forEachIndexed { index, task ->
            val top = listTop + index * rowHeight - scroll
            if (top > listBottom || top + rowHeight < listTop) return@forEachIndexed
            card.color = palette[Ui.C_SURFACE]
            canvas.drawRoundRect(
                12 * unit, top + 2 * unit, width - 12 * unit, top + rowHeight - 4 * unit,
                12 * unit, 12 * unit, card,
            )
            namePaint.textSize = 9.5f * unit
            namePaint.color = palette[Ui.C_ON_SURFACE]
            canvas.drawText(
                Ui.ellipsis(namePaint, task.displayName, width - 120 * unit),
                20 * unit, top + 13 * unit, namePaint,
            )
            small.textSize = 8f * unit
            small.color = if (task.state == TaskState.FAILED) palette[Ui.C_ERROR] else palette[Ui.C_ON_SURFACE_VARIANT]
            val direction = if (task.direction == TaskDirection.SEND) "发送" else "接收"
            val state = stateLabel(task)
            canvas.drawText(
                Ui.ellipsis(small, "$direction · $state", width - 120 * unit),
                20 * unit, top + 25 * unit, small,
            )
            small.color = palette[Ui.C_ON_SURFACE_VARIANT]
            var size = "${BtUtil.formatBytes(task.confirmedOffset)} / ${BtUtil.formatBytes(task.size)}"
            if (task.state == TaskState.TRANSFERRING && task.startedAt > 0L) {
                val elapsed = (System.currentTimeMillis() - task.startedAt).coerceAtLeast(1000L)
                val speed = task.confirmedOffset * 1000L / elapsed
                if (speed > 0) size += " · ${BtUtil.formatBytes(speed)}/s"
            }
            canvas.drawText(size, 20 * unit, top + 37 * unit, small)

            val barLeft = width - 86 * unit
            val barRight = width - 20 * unit
            val barTop = top + 31 * unit
            bar.color = palette[Ui.C_SURFACE_HIGH]
            canvas.drawRoundRect(barLeft, barTop, barRight, barTop + 4 * unit, 2 * unit, 2 * unit, bar)
            bar.color = when (task.state) {
                TaskState.COMPLETED -> palette[Ui.C_PRIMARY]
                TaskState.FAILED -> palette[Ui.C_ERROR]
                else -> palette[Ui.C_PRIMARY]
            }
            val fraction = if (task.state == TaskState.COMPLETED) 1f else task.progress.coerceIn(0f, 1f)
            if (fraction > 0f) {
                canvas.drawRoundRect(
                    barLeft, barTop, barLeft + (barRight - barLeft) * fraction, barTop + 4 * unit,
                    2 * unit, 2 * unit, bar,
                )
            }
            small.color = palette[Ui.C_ON_SURFACE_VARIANT]
            val percent = "${(fraction * 100).toInt()}%"
            canvas.drawText(percent, barLeft, barTop - 3 * unit, small)
            val action = actionLabel(task)
            if (action.isNotEmpty()) {
                small.color = palette[Ui.C_PRIMARY]
                canvas.drawText(action, barRight - small.measureText(action), top + 43 * unit, small)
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
                    val task = rows.getOrNull(index)
                    if (task != null) {
                        if (System.currentTimeMillis() - downTime > 650L) cancel(task) else actOn(task)
                    }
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
        AlertDialog.Builder(M3eControls.context(host))
            .setTitle("取消传输")
            .setMessage(task.fileName)
            .setPositiveButton("取消任务") { _, _ -> engine.cancelTask(task.id) }
            .setNegativeButton("继续", null)
            .show()
    }

    private fun showOffer(task: TransferTask) {
        if (host.currentScreen !== this || offerDialog?.isShowing == true) return
        offerDialog = AlertDialog.Builder(M3eControls.context(host))
            .setTitle("接收文件")
            .setMessage("${task.fileName}\n${BtUtil.formatBytes(task.size)} · 来自 ${task.peerName.ifBlank { "手机" }}")
            .setPositiveButton("接收") { _, _ -> engine.acceptOffer(task.id) }
            .setNegativeButton("拒绝") { _, _ -> engine.rejectOffer(task.id) }
            .setOnDismissListener { offerDialog = null }
            .show()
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
            rows = engine.tasks().take(30)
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
