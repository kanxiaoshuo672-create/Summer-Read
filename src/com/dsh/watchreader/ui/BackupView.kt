package com.dsh.watchreader.ui

import kotlin.math.roundToInt
import com.dsh.watchreader.viewmodel.model
import com.dsh.watchreader.imports.placeTransferButton
import com.dsh.watchreader.imports.placeTransferProgress
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.imports.transferButton
import com.dsh.watchreader.imports.transferProgress
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewConfiguration
import kotlin.math.abs
import com.dsh.watchreader.backup.BackupCategory
import com.dsh.watchreader.bt.BtTransferView
import com.dsh.watchreader.viewmodel.BackupViewModel

/**
 * 阅读数据备份首页、分类勾选、导出预览、恢复预览、真实进度和结果页。
 *
 * 页面只读取 ViewModel 状态并转发点击；快照、ZIP、校验、事务和回滚都在
 * ReadingBackupManager / FullBackup* 模块里，Canvas 不接触存储。
 */
internal class BackupView(host: ScreenHost, private val returnToSettings: Runnable) : Screen(host) {
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.TITLE_FACE }
    private val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.LABEL_FACE }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val check = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val primaryRect = RectF()
    private val secondaryRect = RectF()
    private val progressRect = RectF()
    private val statusRect = RectF()
    private var unit = 0f
    private var lastPhase: BackupViewModel.Phase? = null
    private var cacheInvalidated = false
    private var homeScroll = 0f
    private var homeDownY = 0f
    private var homeStartScroll = 0f
    private var homeDragging = false
    private val homeTouchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val homeEntries = listOf(
        "备份到 Summer Link" to "选择类别，经蓝牙发送到手机",
        "全量备份" to "五类数据 + 真实书籍文件",
        "自定义备份" to "自由勾选任意类别",
        "从文件恢复" to "选择 ZIP 或旧版 JSON",
        "备份预览" to "先看内容，不写文件",
    )

    private val model = host.backupModel
    private val state get() = model.state.value
    private val busy get() = state.busy

    private val primary = transferButton(host, "下一步", Ui.C_PRIMARY, Ui.C_ON_PRIMARY) {
        primaryAction()
    }
    private val secondary = transferButton(host, "全选", Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER) {
        secondaryAction()
    }
    private val progress = transferProgress(host)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        renderState(model.state) {
            updateControls()
            invalidate()
        }
        updateControls()
    }

    fun onMessage(message: String) = model.message(message)

    private fun updateControls() {
        val phase = state.phase
        if (phase != lastPhase) {
            lastPhase = phase
            if (phase == BackupViewModel.Phase.IDLE) homeScroll = 0f
            if (phase != BackupViewModel.Phase.DONE) cacheInvalidated = false
            requestLayout()
        }
        if (state.restored && !cacheInvalidated) {
            host.libraryCache.invalidate()
            cacheInvalidated = true
        }
        primary.visibility = if (busy || phase == BackupViewModel.Phase.IDLE) View.GONE else View.VISIBLE
        secondary.visibility = if (busy || !hasSecondary(phase)) View.GONE else View.VISIBLE
        primary.isEnabled = !busy
        secondary.isEnabled = !busy
        primary.text = primaryLabel(phase)
        secondary.text = secondaryLabel(phase)
        val progressVisible = busy
        progress.visibility = if (progressVisible) View.VISIBLE else View.INVISIBLE
        val value = state.progress
        val fraction = value?.fraction
        if (progressVisible && fraction != null) {
            if (progress.isIndeterminate) {
                progress.visibility = View.INVISIBLE
                progress.isIndeterminate = false
                progress.setProgressCompat(0, false)
                progress.visibility = View.VISIBLE
            }
            progress.setProgressCompat((fraction * 100).roundToInt().coerceIn(0, 100), true)
        } else if (progressVisible) {
            progress.isIndeterminate = true
        }
        invalidate()
    }

    private fun hasSecondary(phase: BackupViewModel.Phase): Boolean = when (phase) {
        BackupViewModel.Phase.SELECT,
        BackupViewModel.Phase.REVIEW_BACKUP,
        BackupViewModel.Phase.CONFIRM,
        -> true
        else -> false
    }

    private fun primaryLabel(phase: BackupViewModel.Phase): String = when (phase) {
        BackupViewModel.Phase.SELECT -> "下一步：预览"
        BackupViewModel.Phase.REVIEW_BACKUP -> if (state.linkTarget) "发送到手机" else "开始备份"
        BackupViewModel.Phase.CONFIRM -> if (state.legacy) "确认恢复旧版" else "开始恢复"
        BackupViewModel.Phase.DONE ->
            if (state.linkQueued) "前往蓝牙传输" else "完成"
        BackupViewModel.Phase.ERROR -> "完成"
        else -> "确定"
    }

    private fun secondaryLabel(phase: BackupViewModel.Phase): String = when (phase) {
        BackupViewModel.Phase.SELECT, BackupViewModel.Phase.CONFIRM -> {
            val selectable = if (phase == BackupViewModel.Phase.CONFIRM) state.available else BackupCategory.entries.toSet()
            if (state.selection.containsAll(selectable)) "全不选" else "全选"
        }
        BackupViewModel.Phase.REVIEW_BACKUP -> "返回"
        else -> "返回"
    }

    private fun primaryAction() {
        if (busy) return
        when (state.phase) {
            BackupViewModel.Phase.SELECT -> model.reviewSelection()
            BackupViewModel.Phase.REVIEW_BACKUP -> {
                if (state.linkTarget) model.exportSelectedForLink() else host.pickBackupDestination()
            }
            BackupViewModel.Phase.CONFIRM -> {
                if (state.legacy) model.confirmRestore() else model.confirmFullRestore()
            }
            BackupViewModel.Phase.DONE ->
                if (state.linkQueued) host.setScreen(BtTransferView(host)) else model.cancel()
            BackupViewModel.Phase.ERROR -> model.cancel()
            else -> Unit
        }
    }

    private fun secondaryAction() {
        if (busy) return
        when (state.phase) {
            BackupViewModel.Phase.SELECT -> {
                if (state.selection.containsAll(BackupCategory.entries)) model.clearSelection() else model.selectAll()
            }
            BackupViewModel.Phase.CONFIRM -> {
                if (state.selection.containsAll(state.available)) model.clearSelection() else model.selectAll()
            }
            BackupViewModel.Phase.REVIEW_BACKUP -> model.cancel()
            else -> model.cancel()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec).toFloat()
        val h = MeasureSpec.getSize(heightMeasureSpec).toFloat()
        unit = minOf(Ui.unit(context), h / 280f)
        val pad = 40 * unit
        val bottom = h - 8 * unit
        val top = h - 42 * unit
        if (hasSecondary(state.phase)) {
            secondaryRect.set(pad, top, w * 0.47f, bottom)
            primaryRect.set(w * 0.51f, top, w - pad, bottom)
        } else {
            primaryRect.set(w * 0.30f, top, w * 0.70f, bottom)
        }
        statusRect.set(pad, 74 * unit, w - pad, h - 58 * unit)
        progressRect.set(pad + 14 * unit, h - 58 * unit, w - pad - 14 * unit, h - 54 * unit)
        primary.placeTransferButton(primaryRect, unit, 11.5f)
        secondary.placeTransferButton(secondaryRect, unit, 11f)
        progress.placeTransferProgress(progressRect)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onDraw(canvas: Canvas) {
        val colors = Ui.palette(context)
        canvas.drawColor(colors[Ui.C_BG])
        title.textSize = Ui.T_HEADLINE * unit
        title.color = colors[Ui.C_ON_SURFACE]
        body.textSize = 10.5f * unit
        body.color = colors[Ui.C_ON_SURFACE_VARIANT]
        label.textSize = 12.5f * unit
        label.color = colors[Ui.C_ON_SURFACE]

        drawBack(canvas, colors)
        val heading = when (state.phase) {
            BackupViewModel.Phase.IDLE -> "数据备份"
            BackupViewModel.Phase.SELECT -> "选择备份类别"
            BackupViewModel.Phase.REVIEW_BACKUP -> "备份预览"
            BackupViewModel.Phase.CONFIRM -> if (state.legacy) "旧版备份恢复" else "恢复预览"
            BackupViewModel.Phase.DONE -> "操作完成"
            BackupViewModel.Phase.ERROR -> "操作失败"
            BackupViewModel.Phase.PREVIEW -> "备份预览"
        }
        canvas.drawText(heading, (width - title.measureText(heading)) / 2f, 28 * unit, title)
        val caption = captionText()
        body.color = if (state.error) colors[Ui.C_ERROR] else colors[Ui.C_ON_SURFACE_VARIANT]
        val captionText = Ui.ellipsis(body, caption, width - 80 * unit)
        canvas.drawText(captionText, (width - body.measureText(captionText)) / 2f, 45 * unit, body)

        if (busy) {
            drawStatus(canvas, colors)
        } else {
            when (state.phase) {
                BackupViewModel.Phase.IDLE -> drawHome(canvas, colors)
                BackupViewModel.Phase.SELECT -> drawCategories(canvas, colors, selectable = BackupCategory.entries)
                BackupViewModel.Phase.REVIEW_BACKUP -> {
                    drawCategories(
                        canvas, colors, selectable = state.selection.toList(), counts = state.preview?.counts,
                    )
                    drawExportDetails(canvas, colors)
                }
                BackupViewModel.Phase.CONFIRM -> {
                    if (state.legacy) {
                        drawStatus(canvas, colors)
                    } else {
                        drawCategories(
                            canvas, colors,
                            selectable = state.available.toList(),
                            counts = state.restorePreview?.counts,
                        )
                        drawRestoreDetails(canvas, colors)
                    }
                }
                BackupViewModel.Phase.DONE, BackupViewModel.Phase.ERROR, BackupViewModel.Phase.PREVIEW ->
                    drawStatus(canvas, colors)
            }
        }
    }

    private fun captionText(): String {
        val phase = state.phase
        if (state.error) return state.message
        return when (phase) {
            BackupViewModel.Phase.IDLE -> state.message
            BackupViewModel.Phase.SELECT -> if (state.linkTarget) "至少选一个；发送到 Summer Link"
            else "至少选一个；可任意组合"
            BackupViewModel.Phase.REVIEW_BACKUP -> {
                val p = state.preview
                if (p == null) state.message
                else "书籍 ${p.bookCount} 本 · ${bytes(p.bookBytes)} · 预计数据 ${bytes(p.dataBytesEstimate)}"
            }
            BackupViewModel.Phase.CONFIRM -> "仅恢复勾选类别，其他类别保持不变"
            BackupViewModel.Phase.DONE -> if (state.linkQueued) "已交给蓝牙 · 可在传输任务查看" else "已写入并校验"
            BackupViewModel.Phase.ERROR -> state.message
            BackupViewModel.Phase.PREVIEW -> state.message
        }
    }

    private fun drawBack(canvas: Canvas, colors: IntArray) {
        val size = 7 * unit
        val cx = 78 * unit
        val cy = 24 * unit
        check.color = if (busy) Ui.withAlpha(colors[Ui.C_ON_SURFACE], 70) else colors[Ui.C_ON_SURFACE]
        canvas.drawLine(cx + size * .4f, cy - size, cx - size * .5f, cy, check)
        canvas.drawLine(cx - size * .5f, cy, cx + size * .4f, cy + size, check)
    }

    private fun drawHome(canvas: Canvas, colors: IntArray) {
        val left = 40 * unit
        val right = width - 40 * unit
        val top = homeTop()
        val height = homeHeight()
        val gap = homeGap()
        homeScroll = homeScroll.coerceIn(0f, maxHomeScroll())
        val radius = Ui.cardRadius(context)
        canvas.save()
        canvas.clipRect(0f, top, width.toFloat(), homeVisibleBottom())
        for ((index, entry) in homeEntries.withIndex()) {
            val y = top + index * (height + gap) - homeScroll
            card.color = if (index == 0) colors[Ui.C_PRIMARY_CONTAINER] else Ui.cardHighColor(context, colors)
            canvas.drawRoundRect(left, y, right, y + height, radius, radius, card)
            label.color = if (index == 0) colors[Ui.C_ON_PRIMARY_CONTAINER] else colors[Ui.C_ON_SURFACE]
            label.textSize = 13f * unit
            canvas.drawText(entry.first, left + 16 * unit, y + 23 * unit, label)
            body.textSize = 9.5f * unit
            body.color = if (index == 0) Ui.withAlpha(colors[Ui.C_ON_PRIMARY_CONTAINER], 200)
            else colors[Ui.C_ON_SURFACE_VARIANT]
            canvas.drawText(
                Ui.ellipsis(body, entry.second, right - left - 40 * unit),
                left + 16 * unit,
                y + 34 * unit,
                body,
            )
        }
        canvas.restore()
    }

    private fun homeTop(): Float = 52 * unit

    private fun homeHeight(): Float = 38 * unit

    private fun homeGap(): Float = 4 * unit

    private fun homeVisibleBottom(): Float = height - 46 * unit

    private fun maxHomeScroll(): Float {
        val last = homeEntries.lastIndex
        val contentBottom = homeTop() + last * (homeHeight() + homeGap()) + homeHeight()
        return (contentBottom - homeVisibleBottom()).coerceAtLeast(0f)
    }

    private fun drawCategories(
        canvas: Canvas,
        colors: IntArray,
        selectable: List<BackupCategory>,
        counts: Map<BackupCategory, Int>? = null,
    ) {
        val ordered = BackupCategory.ordered(selectable)
        val left = 40 * unit
        val right = width - 40 * unit
        val top = 52 * unit
        val height = 28 * unit
        val gap = 3 * unit
        val radius = Ui.cardRadius(context)
        for ((index, category) in ordered.withIndex()) {
            val y = top + index * (height + gap)
            val selected = category in state.selection
            card.color = if (selected) colors[Ui.C_PRIMARY_CONTAINER] else Ui.cardHighColor(context, colors)
            canvas.drawRoundRect(left, y, right, y + height, radius, radius, card)
            val fg = if (selected) colors[Ui.C_ON_PRIMARY_CONTAINER] else colors[Ui.C_ON_SURFACE]
            val box = 13 * unit
            val bx = left + 12 * unit
            val by = y + height / 2f
            outline.strokeWidth = maxOf(1f, 1.2f * unit)
            outline.color = if (selected) fg else colors[Ui.C_OUTLINE]
            canvas.drawRoundRect(bx, by - box / 2, bx + box, by + box / 2, 3 * unit, 3 * unit, outline)
            if (selected) {
                check.strokeWidth = 1.8f * unit
                check.color = fg
                canvas.drawLine(bx + 2.5f * unit, by, bx + 5.5f * unit, by + 3 * unit, check)
                canvas.drawLine(bx + 5.5f * unit, by + 3 * unit, bx + 11 * unit, by - 3.5f * unit, check)
            }
            label.textSize = 12.5f * unit
            label.color = fg
            val count = counts?.get(category)
            val detail = if (count != null) "$count" else ""
            val detailWidth = if (detail.isEmpty()) 0f else body.measureText(detail) + 10 * unit
            if (detail.isNotEmpty()) {
                body.textSize = 10f * unit
                body.color = Ui.withAlpha(fg, 190)
                canvas.drawText(detail, right - 14 * unit - body.measureText(detail), y + 22 * unit, body)
            }
            canvas.drawText(
                Ui.ellipsis(label, category.title, right - left - 48 * unit - detailWidth),
                bx + box + 10 * unit, y + 22 * unit, label,
            )
        }
    }

    private fun drawExportDetails(canvas: Canvas, colors: IntArray) {
        val preview = state.preview ?: return
        body.textSize = 9f * unit
        body.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val left = 54 * unit
        val max = width - 108 * unit
        val line1 = "书籍 ${preview.bookCount} 本 · ${bytes(preview.bookBytes)}"
        val line2 = "数据 ${bytes(preview.dataBytesEstimate)} · 预计 ZIP 会再压缩"
        canvas.drawText(Ui.ellipsis(body, line1, max), left, 212 * unit, body)
        canvas.drawText(Ui.ellipsis(body, line2, max), left, 223 * unit, body)
    }

    private fun drawRestoreDetails(canvas: Canvas, colors: IntArray) {
        val preview = state.restorePreview ?: return
        body.textSize = 9f * unit
        body.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val left = 54 * unit
        val max = width - 108 * unit
        val line1 = "${preview.fileName} · v${preview.formatVersion} · ${shortTime(preview.createdAt)}"
        val line2 = "书籍 ${preview.bookCount} · 匹配 ${preview.matchedBooks} · 缺失 ${preview.missingBooks} · 冲突 ${preview.conflictBooks}"
        val line3 = preview.warnings.firstOrNull() ?: "未选中的类别不会被修改"
        canvas.drawText(Ui.ellipsis(body, line1, max), left, 211 * unit, body)
        canvas.drawText(Ui.ellipsis(body, line2, max), left, 222 * unit, body)
        body.color = if (preview.warnings.isNotEmpty()) colors[Ui.C_ERROR] else colors[Ui.C_ON_SURFACE_VARIANT]
        canvas.drawText(Ui.ellipsis(body, line3, max), left, 233 * unit, body)
    }

    private fun shortTime(epochMs: Long): String {
        if (epochMs <= 0) return "时间未知"
        return try {
            java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(epochMs))
        } catch (_: Exception) {
            "时间未知"
        }
    }

    private fun drawStatus(canvas: Canvas, colors: IntArray) {
        card.color = Ui.cardHighColor(context, colors)
        val radius = Ui.cardRadius(context)
        canvas.drawRoundRect(statusRect, radius, radius, card)
        canvas.save()
        canvas.clipRect(statusRect)
        val left = statusRect.left + 14 * unit
        val maxWidth = statusRect.width() - 28 * unit
        var y = statusRect.top + 20 * unit
        body.textSize = 11.5f * unit
        body.color = if (state.error) colors[Ui.C_ERROR] else colors[Ui.C_ON_SURFACE]
        for (line in wrap(state.message, maxWidth).take(3)) {
            canvas.drawText(line, left, y, body)
            y += 14 * unit
        }
        body.textSize = 10f * unit
        body.color = colors[Ui.C_ON_SURFACE_VARIANT]
        y += 3 * unit
        for (line in state.details) {
            if (y > statusRect.bottom - 8 * unit) break
            canvas.drawText(Ui.ellipsis(body, line, maxWidth), left, y, body)
            y += 13 * unit
        }
        canvas.restore()
    }

    private fun drawProgress(canvas: Canvas, colors: IntArray) {
        body.textSize = 10f * unit
        body.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val line = state.message
        canvas.drawText(
            Ui.ellipsis(body, line, width - 56 * unit),
            (width - body.measureText(Ui.ellipsis(body, line, width - 56 * unit))) / 2f,
            68 * unit, body,
        )
    }

    private fun wrap(text: String, maxWidth: Float): List<String> {
        if (text.isEmpty()) return listOf("")
        val result = ArrayList<String>()
        var rest = text
        while (rest.isNotEmpty() && result.size < 4) {
            var end = rest.length
            while (end > 1 && body.measureText(rest.substring(0, end)) > maxWidth) end--
            if (end <= 1) end = minOf(rest.length, 12)
            result.add(rest.substring(0, end))
            rest = rest.substring(end)
        }
        return result
    }

    private fun bytes(size: Long): String = when {
        size >= 1024L * 1024L * 1024L -> String.format(java.util.Locale.US, "%.2f GB", size / 1073741824.0)
        size >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", size / 1048576.0)
        size >= 1024L -> String.format(java.util.Locale.US, "%.1f KB", size / 1024.0)
        else -> "$size B"
    }

    private var lastTouchX = 0f

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (busy) return true
        if (state.phase == BackupViewModel.Phase.IDLE) return handleHomeTouch(event)
        if (event.actionMasked != MotionEvent.ACTION_UP) return true
        val x = event.x
        val y = event.y
        lastTouchX = x
        if (y < 52 * unit && x in 55 * unit..108 * unit) {
            onBack()
            return true
        }
        when (state.phase) {
            BackupViewModel.Phase.SELECT -> toggleAt(y, BackupCategory.entries)
            BackupViewModel.Phase.CONFIRM -> if (!state.legacy) toggleAt(y, state.available.toList())
            else -> Unit
        }
        return true
    }

    private fun handleHomeTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                homeDownY = event.y
                homeStartScroll = homeScroll
                homeDragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(event.y - homeDownY) > homeTouchSlop) homeDragging = true
                if (homeDragging) {
                    homeScroll = (homeStartScroll - (event.y - homeDownY))
                        .coerceIn(0f, maxHomeScroll())
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (homeDragging) {
                    homeDragging = false
                    return true
                }
                val x = event.x
                val y = event.y
                if (y < 52 * unit && x in 55 * unit..108 * unit) {
                    onBack()
                    return true
                }
                if (x !in 40 * unit..width - 40 * unit) return true
                val top = homeTop()
                if (y < top || y > homeVisibleBottom()) return true
                val contentY = y + homeScroll
                val index = ((contentY - top) / (homeHeight() + homeGap())).toInt()
                if (index !in homeEntries.indices) return true
                val offset = (contentY - top) % (homeHeight() + homeGap())
                if (offset > homeHeight()) return true
                when (index) {
                    0 -> model.openLinkSelection()
                    1 -> model.openFullBackup()
                    2 -> model.openSelection()
                    3 -> host.pickBackupFile()
                    4 -> model.previewAll()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                homeDragging = false
                return true
            }
        }
        return true
    }

    private fun toggleAt(y: Float, selectable: List<BackupCategory>) {
        if (lastTouchX !in 40 * unit..width - 40 * unit) return
        val ordered = BackupCategory.ordered(selectable)
        val top = 52 * unit
        val height = 28 * unit
        val gap = 3 * unit
        if (y < top) return
        val index = ((y - top) / (height + gap)).toInt()
        val category = ordered.getOrNull(index) ?: return
        when (state.phase) {
            BackupViewModel.Phase.SELECT -> if (category in state.selection || category in state.available) {
                model.toggleCategory(category)
            }
            BackupViewModel.Phase.CONFIRM -> if (category in state.available) model.toggleCategory(category)
            else -> Unit
        }
    }

    override fun onBack(): Boolean {
        if (busy) return true
        return when (state.phase) {
            BackupViewModel.Phase.IDLE -> {
                returnToSettings.run()
                true
            }
            else -> {
                model.cancel()
                true
            }
        }
    }
}
