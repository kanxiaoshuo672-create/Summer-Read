package com.dsh.watchreader

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.RelativeSizeSpan
import android.view.View.MeasureSpec
import com.dsh.watchreader.bt.BtTransferView
import com.google.android.material.button.MaterialButton

/** 统一导入入口，两个子页均返回本页。 */
class TransferHubView(activity: MainActivity) : Screen(activity) {
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.TITLE_FACE }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val phoneRect = RectF()
    private val folderRect = RectF()
    private val btRect = RectF()
    private val backRect = RectF()
    private var unit = 0f

    private val phoneButton = routeButton("手机传书", "扫码上传 .txt / .epub", Ui.C_PRIMARY_CONTAINER, Ui.C_ON_PRIMARY_CONTAINER) {
        act.setScreen(UploadView(act, this))
    }
    private val folderButton = routeButton("文件夹导入", "从手表文件夹选择", Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER) {
        act.setScreen(ImportView(act, this))
    }
    private val btButton = routeButton("蓝牙传书", "手机直连，离线发送", Ui.C_TERTIARY_CONTAINER, Ui.C_ON_TERTIARY_CONTAINER) {
        act.setScreen(BtTransferView(act))
    }
    private val backButton = transferButton(act, "返回书架", Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER) {
        act.showLibrary()
    }

    private fun routeButton(label: String, caption: String, background: Int, foreground: Int, click: () -> Unit): MaterialButton {
        return transferButton(act, label, background, foreground, click).apply {
            setSingleLine(false)
            maxLines = 2
            text = SpannableString("$label\n$caption").apply {
                setSpan(RelativeSizeSpan(10.5f / Ui.T_CARD), label.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec).toFloat()
        val h = MeasureSpec.getSize(heightMeasureSpec).toFloat()
        unit = minOf(Ui.unit(act), h / 250f)
        val pad = 24 * unit
        phoneRect.set(pad, 56 * unit, w - pad, 100 * unit)
        folderRect.set(pad, 106 * unit, w - pad, 150 * unit)
        btRect.set(pad, 156 * unit, w - pad, 200 * unit)
        backRect.set(w * .22f, h - 56 * unit, w * .78f, h - 12 * unit)
        phoneButton.placeTransferButton(phoneRect, unit, Ui.T_CARD)
        folderButton.placeTransferButton(folderRect, unit, Ui.T_CARD)
        btButton.placeTransferButton(btRect, unit, Ui.T_CARD)
        backButton.placeTransferButton(backRect, unit, 12f)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onDraw(canvas: Canvas) {
        val palette = Ui.palette(act)
        canvas.drawColor(palette[Ui.C_BG])
        title.textSize = Ui.T_HEADLINE * unit
        title.color = palette[Ui.C_ON_SURFACE]
        small.textSize = 10.5f * unit
        small.color = palette[Ui.C_ON_SURFACE_VARIANT]
        val heading = "导入书籍"
        val caption = "手机传书、文件夹导入或蓝牙直传"
        canvas.drawText(heading, (width - title.measureText(heading)) / 2f, 32 * unit, title)
        canvas.drawText(caption, (width - small.measureText(caption)) / 2f, 50 * unit, small)
        val hint = "三种方式都会把书放进书架"
        canvas.drawText(hint, (width - small.measureText(hint)) / 2f, 218 * unit, small)
    }

    override fun onBack(): Boolean {
        act.showLibrary()
        return true
    }
}
