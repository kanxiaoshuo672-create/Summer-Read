package com.dsh.watchreader.imports

import android.view.MotionEvent
import com.dsh.watchreader.viewmodel.model
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.ui.Haptics
import com.dsh.watchreader.ui.library.LibraryGeometry
import com.dsh.watchreader.ui.reader.ReaderView
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextPaint
import android.view.View
import android.view.View.MeasureSpec
import android.widget.Toast
import com.dsh.watchreader.viewmodel.UploadViewModel
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.util.EnumMap

/** 无线传书、连接信息和接收进度。 */
@Suppress("UNUSED_PARAMETER") // Callback signatures are shared with the Java host.
internal class UploadView(host: ScreenHost, private val back: Screen?) : Screen(host) {
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.TITLE_FACE }
    private val big = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.TITLE_FACE }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val tiny = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.QR_FOREGROUND }
    private val accent = Paint(Paint.ANTI_ALIAS_FLAG)
    private val warningText = Paint(Paint.ANTI_ALIAS_FLAG)

    private val handler = Handler(Looper.getMainLooper())

    private companion object {
        /** 传书页的连接状态轮询间隔。 */
        const val CONNECTION_POLL_MS = 5_000L
    }
    private val cardRect = RectF()
    private val backRect = RectF()
    private val retryRect = RectF()
    private val barRect = RectF()
    private var unit = 0f

    private var server: TransferServer? = host.ensureServer()
    private val model = screenModel { UploadViewModel() }
    private val state get() = model.state.value
    private var qr: BitMatrix? = null
    private val transferring get() = state.transferring
    private val saved get() = state.saved
    private val serverRunning get() = state.running
    private val percent get() = if (saved) 100 else Math.round(state.progress * 100).coerceIn(5, 99)

    private val backLabel = when (back) {
        is ReaderView -> "返回阅读"
        is TransferHubView -> "返回导入"
        else -> "返回书架"
    }
    private val retryButton = transferButton(host, "重启服务", Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER, ::retry)
    private val backButton = transferButton(host, backLabel, Ui.C_PRIMARY, Ui.C_ON_PRIMARY) { onBack() }
    private val progressBar = transferProgress(host)

    private val resetRunnable = Runnable { model.reset() }
    private val pendingRunnable = Runnable { model.pendingExit(false) }
    private val checkConnection = object : Runnable {
        override fun run() {
            refreshAddress()
            // 这里只是为了刷新地址和连接状态；2 秒一次对“有没有连上”没有任何体感收益。
            if (isAttachedToWindow) handler.postDelayed(this, CONNECTION_POLL_MS)
        }
    }

    init {
        syncServer(resetCount = true)
        updateControls()
    }

    private fun syncServer(resetCount: Boolean) {
        val current = server
        val running = current?.isRunning() == true
        val address = if (running) current?.host() else null
        model.connection(address, current?.token(), running, current?.uploadedCount()?.takeIf { resetCount })
    }

    private fun updateQr(address: String, accessToken: String?) {
        qr = try {
            val hints = EnumMap<EncodeHintType, Any>(EncodeHintType::class.java).apply {
                put(EncodeHintType.CHARACTER_SET, "UTF-8")
                put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M)
                put(EncodeHintType.MARGIN, 4)
            }
            QRCodeWriter().encode("$address/?token=$accessToken", BarcodeFormat.QR_CODE, 0, 0, hints)
        } catch (_: Exception) {
            null
        }
    }

    // ScreenHost dispatches the transfer callbacks on the UI thread.
    fun onTransferStarted(name: String?, total: Long) {
        if (host.currentScreen !== this) return
        handler.removeCallbacks(resetRunnable)
        handler.removeCallbacks(pendingRunnable)
        model.started(name)
    }

    fun onTransferProgress(name: String?, p: Float, read: Long, total: Long) {
        if (host.currentScreen !== this) return
        model.progress(name, p, SystemClock.uptimeMillis())
    }

    fun onTransferSaved(name: String?) {
        if (host.currentScreen !== this) return
        model.saved(name, server?.uploadedCount())
        Haptics.success(context)
        handler.removeCallbacks(pendingRunnable)
        handler.removeCallbacks(resetRunnable)
        handler.postDelayed(resetRunnable, 1200)
    }

    fun onTransferAborted() {
        if (host.currentScreen !== this) return
        handler.removeCallbacks(pendingRunnable)
        handler.removeCallbacks(resetRunnable)
        model.reset()
    }

    private fun updateControls() {
        retryButton.visibility = if (serverRunning) View.INVISIBLE else View.VISIBLE
        val showingProgress = transferring || saved
        progressBar.visibility = if (showingProgress) View.VISIBLE else View.INVISIBLE
        if (showingProgress) progressBar.setProgressCompat(percent, false)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec).toFloat()
        val h = MeasureSpec.getSize(heightMeasureSpec).toFloat()
        unit = minOf(Ui.unit(context), h / 248f)
        val side = maxOf(70 * unit, minOf(w - 48 * unit, h - 150 * unit))
        val top = 42 * unit
        cardRect.set((w - side) / 2f, top, (w + side) / 2f, top + side)
        val base = h - 56 * unit
        backRect.set(w / 2f - 50 * unit, base, w / 2f + 50 * unit, base + 44 * unit)
        retryRect.set(w / 2f - 54 * unit, base - 48 * unit, w / 2f + 54 * unit, base - 8 * unit)
        barRect.set(w / 2f - 75 * unit, base - 58 * unit, w / 2f + 75 * unit, base - 52 * unit)
        retryButton.placeTransferButton(retryRect, unit, 12f)
        backButton.placeTransferButton(backRect, unit, 13f)
        progressBar.placeTransferProgress(barRect)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onDraw(canvas: Canvas) {
        val palette = Ui.palette(context)
        canvas.drawColor(palette[Ui.C_BG])
        title.textSize = Ui.sp(context, Ui.T_TITLE)
        title.color = palette[Ui.C_ON_SURFACE]
        val heading = "无线传书"
        canvas.drawText(
            heading, (width - title.measureText(heading)) / 2f,
            Ui.baseline(title.ascent(), title.descent(), 25 * unit), title,
        )

        val address = state.host
        val running = serverRunning
        when {
            transferring || saved -> drawProgress(canvas, palette)
            !running -> drawConnectionStatus(canvas, palette, false)
            address == null -> drawConnectionStatus(canvas, palette, true)
            else -> drawReady(canvas, palette, address)
        }

        if (state.pendingExit) {
            warningText.color = palette[Ui.C_ERROR]
            warningText.textSize = 9 * unit
            drawCentered(canvas, "再按一次返回将中断传输", backRect.top - 10 * unit, warningText)
        }
    }

    private fun drawReady(canvas: Canvas, palette: IntArray, address: String) {
        card.color = Ui.QR_BACKGROUND
        Ui.drawSurface(context, canvas, cardRect, card, first = true, last = true)
        Ui.drawSurfaceStroke(
            context, canvas, cardRect, palette[Ui.C_OUTLINE], first = true, last = true,
        )
        canvas.save()
        Ui.clipSurface(context, canvas, cardRect, first = true, last = true)
        qr?.let { matrix ->
            val cell = cardRect.width() / matrix.width
            for (y in 0 until matrix.height) {
                for (x in 0 until matrix.width) {
                    if (matrix[x, y]) {
                        canvas.drawRect(cardRect.left + x * cell, cardRect.top + y * cell,
                            cardRect.left + (x + 1) * cell + .35f, cardRect.top + (y + 1) * cell + .35f, ink)
                    }
                }
            }
        }
        canvas.restore()

        val infoTop = cardRect.bottom + 8 * unit
        val infoBottom = infoTop + 26 * unit
        val band = maxOf(
            cardRect.left + 10 * unit,
            LibraryGeometry.bandInset(
                width, height, infoTop, infoBottom, infoTop, infoBottom, unit,
            ),
        )
        val infoLeft = band
        val infoRight = width - band
        val infoWidth = infoRight - infoLeft - 12 * unit
        card.color = Ui.cardHighColor(context, palette)
        val infoRect = RectF(infoLeft, infoTop, infoRight, infoBottom)
        Ui.drawSurface(context, canvas, infoRect, card, first = true, last = true)
        Ui.drawSurfaceStroke(
            context, canvas, infoRect, palette[Ui.C_OUTLINE], first = true, last = true,
        )
        canvas.save()
        Ui.clipSurface(context, canvas, infoRect, first = true, last = true)
        small.color = palette[Ui.C_PRIMARY]
        small.textSize = 12.5f * unit
        val hostText = address.substringAfter("://")
        while (small.textSize > 8 * unit && small.measureText(hostText) > infoWidth) {
            small.textSize -= .5f * unit
        }
        drawCentered(canvas, Ui.ellipsis(small, hostText, infoWidth), infoTop + 11 * unit, small)
        tiny.color = palette[Ui.C_ON_SURFACE_VARIANT]
        tiny.textSize = 10f * unit
        drawCentered(canvas, Ui.ellipsis(tiny, "令牌 ${state.token}", infoWidth), infoTop + 21.5f * unit, tiny)
        canvas.restore()

        val status = if (state.received > 0) {
            "已接收 ${state.received} 本 · 扫码需信任证书"
        } else {
            "已加密 · 扫码需信任设备证书"
        }
        val shown = Ui.ellipsis(tiny, status, width - 30 * unit)
        val x = (width - tiny.measureText(shown)) / 2f
        val y = infoBottom + 11 * unit
        accent.color = palette[Ui.C_PRIMARY]
        canvas.drawCircle(x - 5 * unit, y - 3 * unit, 2.2f * unit, accent)
        canvas.drawText(shown, x, y, tiny)
    }

    private fun drawProgress(canvas: Canvas, palette: IntArray) {
        val base = backRect.top
        val pct = percent
        big.color = palette[Ui.C_PRIMARY]
        big.textSize = 34 * unit
        drawCentered(canvas, "$pct%", base - 95 * unit, big)
        small.color = palette[Ui.C_ON_SURFACE]
        small.textSize = 10.5f * unit
        val name = state.fileName.ifEmpty { "正在接收…" }
        drawCentered(canvas, Ui.ellipsis(small, name, width - 56 * unit), base - 73 * unit, small)

        tiny.color = palette[Ui.C_ON_SURFACE_VARIANT]
        tiny.textSize = 10.5f * unit
        drawCentered(canvas, if (saved) "已存入书架" else "传输中…", base - 36 * unit, tiny)
        tiny.textSize = 10f * unit
        drawCentered(canvas, if (saved) "已接收 ${state.received} 本" else "请保持手表屏幕常亮", base - 20 * unit, tiny)
    }

    private fun drawConnectionStatus(canvas: Canvas, palette: IntArray, offline: Boolean) {
        val base = backRect.top
        val maxWidth = width - 30 * unit
        small.color = palette[Ui.C_ON_SURFACE]
        small.textSize = 14 * unit
        val title = if (offline) "没连上 Wi-Fi" else "传书服务没有启动"
        drawCentered(canvas, Ui.ellipsis(small, title, maxWidth), base - (if (offline) 85 else 88) * unit, small)
        tiny.color = palette[Ui.C_ON_SURFACE_VARIANT]
        tiny.textSize = 10 * unit
        val message = if (offline) "手表和手机要连同一个网络" else "端口被占用，或手表未连 Wi-Fi"
        val hint = if (offline) "点屏幕刷新地址" else "点「重启服务」再试一次"
        drawCentered(canvas, Ui.ellipsis(tiny, message, maxWidth), base - (if (offline) 66 else 69) * unit, tiny)
        drawCentered(canvas, Ui.ellipsis(tiny, hint, maxWidth), base - (if (offline) 49 else 53) * unit, tiny)
    }

    private fun drawCentered(canvas: Canvas, text: String, y: Float, paint: Paint) {
        canvas.drawText(text, (width - paint.measureText(text)) / 2f, y, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP && !transferring) {
            refreshAddress()
        }
        return true
    }

    private fun retry() {
        val current = host.ensureServer()
        if (current == null) {
            Toast.makeText(context, "端口被占用，传书没开起来", Toast.LENGTH_LONG).show()
            return
        }
        server = current
        syncServer(resetCount = true)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        var renderedHost: String? = null
        var renderedToken: String? = null
        renderState(model.state) { next ->
            val address = next.host
            if (address == null) qr = null
            else if (address != renderedHost || next.token != renderedToken || qr == null) updateQr(address, next.token)
            renderedHost = address
            renderedToken = next.token
            updateControls()
        }
        handler.removeCallbacks(checkConnection)
        handler.post(checkConnection)
    }

    private fun refreshAddress() {
        val current = host.currentServer()
        val changed = current !== server
        server = current
        syncServer(resetCount = changed)
    }

    override fun onBack(): Boolean {
        if (transferring && !state.pendingExit) {
            model.pendingExit(true)
            handler.removeCallbacks(pendingRunnable)
            handler.postDelayed(pendingRunnable, Ui.CONFIRM_TIMEOUT_MS)
            invalidate()
            return true
        }
        handler.removeCallbacksAndMessages(null)
        host.stopServer()
        if (back != null) host.setScreen(back) else host.showLibrary()
        return true
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }
}
