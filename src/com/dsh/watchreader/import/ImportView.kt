package com.dsh.watchreader.imports

import kotlin.math.roundToInt
import com.dsh.watchreader.viewmodel.model
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.ui.Haptics
import com.dsh.watchreader.ui.library.LibraryGeometry
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec

/** 从系统文件夹或文件选择器导入 TXT / EPUB。 */
internal class ImportView(host: ScreenHost, private val back: Screen?) : Screen(host) {
    constructor(host: ScreenHost) : this(host, null)

    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.TITLE_FACE }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardRect = RectF()
    private val folderRect = RectF()
    private val fileRect = RectF()
    private val otherRect = RectF()
    private val statusRect = RectF()
    private val backRect = RectF()
    private val barRect = RectF()
    private var unit = 0f

    private val model = host.importModel
    private val state get() = model.state.value
    private val busy get() = state.busy
    private val duplicateChoice get() = state.duplicateId
    private var touchedChoice: Long? = null
    private val done get() = state.done
    private val total get() = state.total
    private val current get() = state.current
    private val status get() = state.message

    private val folderLabel get() = if (duplicateChoice == null) "从文件夹导入" else "跳过这本"
    private val fileLabel get() = if (duplicateChoice == null) "选择文件（可多选）" else "保留两本（另存副本）"
    private val backLabel get() = when {
        busy -> "取消导入"
        back == null -> "返回书架"
        else -> "返回导入"
    }

    private val folderButton = transferButton(host, folderLabel, Ui.C_PRIMARY, Ui.C_ON_PRIMARY) {
        chooseFile(keep = false)
    }
    private val fileButton = transferButton(host, fileLabel, Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER) {
        chooseFile(keep = true)
    }
    private val otherButton = transferButton(host, "其他文件管理器导入", Ui.C_TERTIARY_CONTAINER, Ui.C_ON_TERTIARY_CONTAINER) {
        if (!busy) host.pickOtherFiles()
    }
    private val backButton = transferButton(host, backLabel, Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER) {
        if (busy) cancelImport() else goBack()
    }
    private val progress = transferProgress(host)

    init {
        // A result can change the action while the user is holding a finger on it.
        val guardChoice = View.OnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> touchedChoice = duplicateChoice
                MotionEvent.ACTION_UP -> if (touchedChoice != duplicateChoice) {
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    view.onTouchEvent(cancel)
                    cancel.recycle()
                    return@OnTouchListener true
                }
            }
            false
        }
        folderButton.setOnTouchListener(guardChoice)
        fileButton.setOnTouchListener(guardChoice)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        var previous = state
        renderState(model.state) { next ->
            if (next.duplicateId != null && previous.duplicateId != next.duplicateId) Haptics.warning(context)
            if (next.result != null && next !== previous) {
                if (next.result > 0) Haptics.success(context) else Haptics.warning(context)
            }
            previous = next
            updateControls()
        }
    }

    fun startImport(tree: Uri?, uris: List<Uri>) = model.start(tree, uris)
    fun cancelImport() = model.cancel()
    fun onMessage(message: String) = model.message(message)

    private fun updateControls() {
        if (folderButton.text != folderLabel) {
            folderButton.cancelPendingInputEvents()
            folderButton.text = folderLabel
        }
        folderButton.isEnabled = !busy || duplicateChoice != null
        if (fileButton.text != fileLabel) {
            fileButton.cancelPendingInputEvents()
            fileButton.text = fileLabel
        }
        fileButton.isEnabled = !busy || duplicateChoice != null
        otherButton.isEnabled = !busy
        if (backButton.text != backLabel) backButton.text = backLabel

        val scanning = busy && total <= 0
        if (progress.isIndeterminate != scanning) {
            // Material requires hiding a visible indicator before switching to indeterminate.
            if (scanning) progress.visibility = View.INVISIBLE
            progress.isIndeterminate = scanning
            progress.visibility = View.VISIBLE
        }
        if (!scanning) progress.setProgressCompat(if (total > 0) (100f * done / total).roundToInt() else 0, false)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec).toFloat()
        val h = MeasureSpec.getSize(heightMeasureSpec).toFloat()
        unit = minOf(Ui.unit(context), h / 256f)
        val pad = 24 * unit
        folderRect.set(pad, 58 * unit, w - pad, 92 * unit)
        fileRect.set(pad, 98 * unit, w - pad, 132 * unit)
        otherRect.set(pad, 138 * unit, w - pad, 172 * unit)
        val statusInset = maxOf(
            pad,
            LibraryGeometry.bandInset(
                w.toInt(), h.toInt(), 178 * unit, 210 * unit,
                178 * unit, 210 * unit, unit,
            ),
        )
        statusRect.set(statusInset, 178 * unit, w - statusInset, 210 * unit)
        barRect.set(pad + 12 * unit, 202 * unit, w - pad - 12 * unit, 206 * unit)
        backRect.set(w * .23f, h - 40 * unit, w * .77f, h - 8 * unit)
        folderButton.placeTransferButton(folderRect, unit, 13f)
        fileButton.placeTransferButton(fileRect, unit, 13f)
        otherButton.placeTransferButton(otherRect, unit, 13f)
        backButton.placeTransferButton(backRect, unit, 12f)
        progress.placeTransferProgress(barRect)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onDraw(canvas: Canvas) {
        val palette = Ui.palette(context)
        canvas.drawColor(palette[Ui.C_BG])
        title.textSize = Ui.sp(context, Ui.T_TITLE)
        title.color = palette[Ui.C_ON_SURFACE]
        small.textSize = 10.5f * unit
        small.color = palette[Ui.C_ON_SURFACE_VARIANT]
        val duplicate = duplicateChoice != null
        val heading = if (duplicate) "书架已有同名书籍" else "导入书籍"
        val caption = Ui.ellipsis(small, if (duplicate) current else "文件夹 / 选择文件 / 其他文件管理器", width - 48 * unit)
        canvas.drawText(
            heading, (width - title.measureText(heading)) / 2f,
            Ui.baseline(title.ascent(), title.descent(), 25 * unit), title,
        )
        canvas.drawText(
            caption, (width - small.measureText(caption)) / 2f,
            Ui.baseline(small.ascent(), small.descent(), 44 * unit), small,
        )

        card.color = Ui.cardHighColor(context, palette)
        cardRect.set(statusRect)
        Ui.drawSurface(context, canvas, cardRect, card, first = true, last = true)
        Ui.drawSurfaceStroke(
            context, canvas, cardRect, palette[Ui.C_OUTLINE], first = true, last = true,
        )
        canvas.save()
        Ui.clipSurface(context, canvas, cardRect, first = true, last = true)
        val shown = when {
            !busy || total <= 0 -> status
            duplicate -> "等待选择 ${done + 1}/$total"
            else -> "$status ${done + 1}/$total · $current"
        }
        canvas.drawText(
            Ui.ellipsis(small, shown, statusRect.width() - 20 * unit),
            statusRect.left + 10 * unit,
            Ui.baseline(small.ascent(), small.descent(), statusRect.centerY()), small,
        )
        canvas.restore()
    }

    private fun chooseFile(keep: Boolean) {
        val choice = duplicateChoice
        if (choice != null) {
            model.choose(choice, keep)
        } else if (!busy) {
            if (keep) host.pickFiles() else host.pickFolder()
        }
    }

    private fun goBack() {
        if (back != null) host.setScreen(back) else host.showLibrary()
    }

    override fun onBack(): Boolean {
        goBack()
        return true
    }
}
