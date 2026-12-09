package com.dsh.watchreader

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.view.View
import android.view.View.MeasureSpec
import com.dsh.watchreader.viewmodel.BackupViewModel

/**
 * 阅读数据备份页：立即备份、导出预览、从文件恢复、恢复确认、结果与错误。
 * 保持原生 Canvas + Material 按钮，按 466×466 圆屏压缩为四行。
 */
class BackupView(activity: MainActivity, private val returnToSettings: Runnable) : Screen(activity) {
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.TITLE_FACE }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val exportRect = RectF()
    private val previewRect = RectF()
    private val restoreRect = RectF()
    private val confirmRect = RectF()
    private val cancelRect = RectF()
    private val statusRect = RectF()
    private val backRect = RectF()
    private val barRect = RectF()
    private var unit = 0f
    private var lastConfirm = false

    private val model = activity.backupModel
    private val state get() = model.state.value
    private val busy get() = state.busy
    private val confirming get() = state.phase == BackupViewModel.Phase.CONFIRM

    private val exportButton = transferButton(act, "立即备份", Ui.C_PRIMARY, Ui.C_ON_PRIMARY) {
        if (!busy) model.export()
    }
    private val previewButton = transferButton(act, "备份预览", Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER) {
        if (!busy) model.preview()
    }
    private val restoreButton = transferButton(act, "从文件恢复", Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER) {
        pickBackup()
    }
    private val confirmButton = transferButton(act, "确认覆盖恢复", Ui.C_ERROR, Ui.C_ON_ERROR) {
        if (!busy) model.confirmRestore()
    }
    private val cancelButton = transferButton(act, "取消恢复", Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER) {
        if (!busy) model.cancel()
    }
    private val backButton = transferButton(act, "返回设置", Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER) {
        onBack()
    }
    private val progress = transferProgress(act)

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
        val confirm = confirming
        if (confirm != lastConfirm) {
            lastConfirm = confirm
            requestLayout()
        }
        val idleVisible = if (confirm) View.GONE else View.VISIBLE
        exportButton.visibility = idleVisible
        previewButton.visibility = idleVisible
        restoreButton.visibility = idleVisible
        confirmButton.visibility = if (confirm) View.VISIBLE else View.GONE
        cancelButton.visibility = if (confirm) View.VISIBLE else View.GONE
        exportButton.isEnabled = !busy
        previewButton.isEnabled = !busy
        restoreButton.isEnabled = !busy
        confirmButton.isEnabled = !busy
        cancelButton.isEnabled = !busy
        backButton.isEnabled = !busy
        progress.isIndeterminate = busy
        progress.visibility = if (busy) View.VISIBLE else View.INVISIBLE
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec).toFloat()
        val h = MeasureSpec.getSize(heightMeasureSpec).toFloat()
        unit = minOf(Ui.unit(act), h / 256f)
        val pad = 24 * unit
        exportRect.set(pad, 52 * unit, w - pad, 84 * unit)
        previewRect.set(pad, 88 * unit, w - pad, 120 * unit)
        restoreRect.set(pad, 124 * unit, w - pad, 156 * unit)
        confirmRect.set(pad, 52 * unit, w - pad, 94 * unit)
        cancelRect.set(pad, 98 * unit, w - pad, 140 * unit)
        statusRect.set(pad, 162 * unit, w - pad, 212 * unit)
        barRect.set(pad + 12 * unit, 158 * unit, w - pad - 12 * unit, 162 * unit)
        backRect.set(w * .23f, h - 42 * unit, w * .77f, h - 6 * unit)
        exportButton.placeTransferButton(exportRect, unit, 11f)
        previewButton.placeTransferButton(previewRect, unit, 11f)
        restoreButton.placeTransferButton(restoreRect, unit, 11f)
        confirmButton.placeTransferButton(confirmRect, unit, 12f)
        cancelButton.placeTransferButton(cancelRect, unit, 12f)
        backButton.placeTransferButton(backRect, unit, 11f)
        progress.placeTransferProgress(barRect)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onDraw(canvas: Canvas) {
        val palette = Ui.palette(act)
        canvas.drawColor(palette[Ui.C_BG])
        title.textSize = Ui.T_HEADLINE * unit
        title.color = palette[Ui.C_ON_SURFACE]
        small.textSize = 10.5f * unit
        small.color = palette[Ui.C_ON_SURFACE_VARIANT]
        val heading = "阅读数据备份"
        val caption = Ui.ellipsis(small, "进度 · 时长 · 每日统计", width - 48 * unit)
        canvas.drawText(heading, (width - title.measureText(heading)) / 2f, 28 * unit, title)
        canvas.drawText(caption, (width - small.measureText(caption)) / 2f, 44 * unit, small)

        card.color = Ui.cardHighColor(act, palette)
        val radius = Ui.cardRadius(act)
        canvas.drawRoundRect(statusRect, radius, radius, card)
        canvas.save()
        canvas.clipRect(statusRect)
        val left = statusRect.left + 10 * unit
        val maxWidth = statusRect.width() - 20 * unit
        var y = statusRect.top + 13 * unit
        small.color = if (state.error) palette[Ui.C_ERROR] else palette[Ui.C_ON_SURFACE]
        small.textSize = 10.5f * unit
        val message = Ui.ellipsis(small, state.message, maxWidth)
        canvas.drawText(message, left, y, small)
        y += 12 * unit
        small.color = palette[Ui.C_ON_SURFACE_VARIANT]
        small.textSize = 9.5f * unit
        for (line in state.details.take(3)) {
            if (y > statusRect.bottom - 4 * unit) break
            canvas.drawText(Ui.ellipsis(small, line, maxWidth), left, y, small)
            y += 10.5f * unit
        }
        canvas.restore()
    }

    private fun pickBackup() {
        if (busy) return
        model.status("请选择 JSON 备份文件…")
        act.pickStatsFile()
    }

    override fun onBack(): Boolean {
        if (busy) return true
        if (confirming) {
            model.cancel()
            return true
        }
        returnToSettings.run()
        return true
    }
}
