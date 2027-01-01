package com.dsh.watchreader.bt

import com.dsh.srbt.model.BtUtil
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
import java.io.File
import kotlin.math.abs

/** Multi-select list of books on the watch for Bluetooth sending. */
internal class BtFilePickerView(host: ScreenHost) : Screen(host) {
    private val engine = BtEngine.get(context)
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.TITLE_FACE }
    private val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.BODY_FACE }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pressPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardRect = RectF()
    private val check = Paint(Paint.ANTI_ALIAS_FLAG)
    private val checkInk = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sendRect = RectF()
    private val backRect = RectF()
    private var unit = 0f
    private var listTop = 0f
    private var listBottom = 0f
    private var rowHeight = 0f
    private var scroll = 0f
    private var pressedIndex = -1
    private var rows: List<File> = emptyList()
    private val selected = LinkedHashSet<String>()

    private var downY = 0f
    private var scrollStart = 0f
    private var dragging = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val sendButton = transferButton(host, "发送", Ui.C_PRIMARY, Ui.C_ON_PRIMARY) { send() }
    private val backButton = transferButton(host, "返回", Ui.C_SECONDARY_CONTAINER, Ui.C_ON_SECONDARY_CONTAINER) {
        host.setScreen(BtTransferView(host))
    }

    private val listener = object : BtEngine.Listener {
        override fun onStateChanged(state: BtEngine.EngineState) { refresh() }
        override fun onTasksChanged(tasks: List<TransferTask>) = Unit
    }

    override fun onShown() {
        engine.addListener(listener)
        loadBooks()
    }

    override fun onResume() = loadBooks()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = MeasureSpec.getSize(heightMeasureSpec).toFloat()
        val w = MeasureSpec.getSize(widthMeasureSpec).toFloat()
        unit = minOf(Ui.unit(context), h / 250f)
        listTop = 70 * unit
        listBottom = h - 64 * unit
        rowHeight = (UiCard.Style.REGULAR.minHeight + 6f) * unit
        sendRect.set(24 * unit, h - 56 * unit, w / 2f - 5 * unit, h - 14 * unit)
        backRect.set(w / 2f + 5 * unit, h - 56 * unit, w - 24 * unit, h - 14 * unit)
        sendButton.placeTransferButton(sendRect, unit, 12f)
        backButton.placeTransferButton(backRect, unit, 12f)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onDraw(canvas: Canvas) {
        val palette = Ui.palette(context)
        canvas.drawColor(palette[Ui.C_BG])
        title.textSize = Ui.T_TITLE * unit
        title.color = palette[Ui.C_ON_SURFACE]
        canvas.drawText(
            "选择书籍", (width - title.measureText("选择书籍")) / 2f,
            Ui.baseline(title.ascent(), title.descent(), 25 * unit), title,
        )
        small.textSize = 10f * unit
        small.color = palette[Ui.C_ON_SURFACE_VARIANT]
        val subtitle = "已选 ${selected.size} 本 · ${engine.snapshot().peer?.name ?: "未连接"}"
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
            canvas.drawText("书架里没有 TXT / EPUB", (width - namePaint.measureText("书架里没有 TXT / EPUB")) / 2f, listTop + 44 * unit, namePaint)
        }
        val inset = UiCard.screenSideInset(unit)
        rows.forEachIndexed { index, file ->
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
            namePaint.textSize = 10.5f * unit
            namePaint.color = palette[Ui.C_ON_SURFACE]
            canvas.drawText(
                Ui.ellipsis(namePaint, file.name, textRight - textLeft - 28 * unit),
                textLeft,
                Ui.baseline(namePaint.ascent(), namePaint.descent(), cardTop + 13 * unit),
                namePaint,
            )
            small.textSize = 10f * unit
            small.color = palette[Ui.C_ON_SURFACE_VARIANT]
            canvas.drawText(
                BtUtil.formatBytes(file.length()), textLeft,
                Ui.baseline(small.ascent(), small.descent(), cardTop + 26 * unit), small,
            )

            val selectedNow = selected.contains(file.name)
            val cx = textRight - 8 * unit
            val cy = (cardTop + cardBottom) / 2f
            check.color = if (selectedNow) palette[Ui.C_PRIMARY] else palette[Ui.C_OUTLINE]
            canvas.drawCircle(cx, cy, 9 * unit, check)
            if (selectedNow) {
                checkInk.color = palette[Ui.C_ON_PRIMARY]
                checkInk.strokeWidth = 2f * unit
                checkInk.style = Paint.Style.STROKE
                canvas.drawLine(cx - 3.5f * unit, cy, cx - 1 * unit, cy + 2.5f * unit, checkInk)
                canvas.drawLine(cx - 1 * unit, cy + 2.5f * unit, cx + 4.5f * unit, cy - 3.5f * unit, checkInk)
            }
            canvas.restore()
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
                    rows.getOrNull(index)?.let { file ->
                        if (!selected.add(file.name)) selected.remove(file.name)
                        updateSendButton()
                        invalidate()
                    }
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

    private fun loadBooks() {
        val directory = host.books.booksDirectory()
        rows = directory.listFiles()
            .orEmpty()
            .filter { it.isFile && BtUtil.supportedBook(it.name) }
            .sortedBy { it.name.lowercase() }
        selected.retainAll(rows.map { it.name }.toSet())
        updateSendButton()
        clampScroll()
        invalidate()
    }

    private fun updateSendButton() {
        sendButton.text = if (selected.isEmpty()) "发送" else "发送 ${selected.size} 本"
    }

    private fun send() {
        val files = rows.filter { selected.contains(it.name) }
        if (files.isEmpty()) {
            Toast.makeText(context, "先选择要发送的书籍", Toast.LENGTH_SHORT).show()
            return
        }
        if (engine.snapshot().peer == null) {
            Toast.makeText(context, "未连接手机，已加入队列", Toast.LENGTH_SHORT).show()
        }
        BtService.start(context)
        engine.enqueueFiles(files)
        host.setScreen(BtTasksView(host))
    }

    private fun refresh() = post { if (host.currentScreen === this) invalidate() }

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
