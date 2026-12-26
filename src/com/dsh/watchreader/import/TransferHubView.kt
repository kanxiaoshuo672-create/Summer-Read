package com.dsh.watchreader.imports

import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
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
internal class TransferHubView(host: ScreenHost) : Screen(host) {
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.TITLE_FACE }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val phoneRect = RectF()
    private val folderRect = RectF()
    private val btRect = RectF()
    private val backRect = RectF()
    private var unit = 0f

    private val phoneButton = routeButton("手机传书", "扫码上传 .txt / .epub", Ui.C_PRIMARY_CONTAINER, Ui.C_ON_PRIMARY_CONTAINER) {
        host.setScreen(UploadView(host, this))
    }
    private val folderButton = routeButton("文件夹导入", "从手表文件夹选择", Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER) {
        host.setScreen(ImportView(host, this))
    }
    private val btButton = routeButton("蓝牙传书", "手机直连，离线发送", Ui.C_TERTIARY_CONTAINER, Ui.C_ON_TERTIARY_CONTAINER) {
        host.setScreen(BtTransferView(host))
    }
    private val backButton = transferButton(host, "返回书架", Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER) {
        host.showLibrary()
    }

    private fun routeButton(label: String, caption: String, background: Int, foreground: Int, click: () -> Unit): MaterialButton {
        return transferButton(host, label, background, foreground, click).apply {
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
        unit = minOf(Ui.unit(context), h / 250f)
        val pad = 24 * unit
        phoneRect.set(pad, 58 * unit, w - pad, 96 * unit)
        folderRect.set(pad, 102 * unit, w - pad, 140 * unit)
        btRect.set(pad, 146 * unit, w - pad, 184 * unit)
        backRect.set(w * .22f, h - 56 * unit, w * .78f, h - 12 * unit)
        phoneButton.placeTransferButton(phoneRect, unit, Ui.T_CARD)
        folderButton.placeTransferButton(folderRect, unit, Ui.T_CARD)
        btButton.placeTransferButton(btRect, unit, Ui.T_CARD)
        backButton.placeTransferButton(backRect, unit, 12f)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onDraw(canvas: Canvas) {
        val palette = Ui.palette(context)
        canvas.drawColor(palette[Ui.C_BG])
        title.textSize = Ui.sp(context, Ui.T_TITLE)
        title.color = palette[Ui.C_ON_SURFACE]
        small.textSize = 10.5f * unit
        small.color = palette[Ui.C_ON_SURFACE_VARIANT]
        val heading = "导入书籍"
        val caption = "手机传书、文件夹导入或蓝牙直传"
        canvas.drawText(
            heading, (width - title.measureText(heading)) / 2f,
            Ui.baseline(title.ascent(), title.descent(), 25 * unit), title,
        )
        canvas.drawText(
            caption, (width - small.measureText(caption)) / 2f,
            Ui.baseline(small.ascent(), small.descent(), 44 * unit), small,
        )

    }

    override fun onBack(): Boolean {
        host.showLibrary()
        return true
    }
}
