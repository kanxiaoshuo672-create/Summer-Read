package com.dsh.watchreader.ui

import com.dsh.watchreader.viewmodel.model
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.data.ReadingDays
import com.dsh.watchreader.data.ReadingDuration
import com.dsh.watchreader.data.SeriesTitle
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextPaint
import android.view.MotionEvent
import com.dsh.watchreader.repository.ShelfBook
import com.dsh.watchreader.viewmodel.ReadingStatsViewModel
import com.dsh.watchreader.viewmodel.StatsRow
import kotlin.math.abs

/**
 * 阅读统计：今日、本周和累计时长，每日柱状图以及按书籍的阅读记录。
 *
 * 「按书籍」会把手动合集与同名系列（`01`、`第2卷` 等卷号）折成一行，点合集展开
 * 分卷、点单本直接打开；这样一本轻小说的时长不会被拆成五六条。
 */
internal open class ReadingStatsView(host: ScreenHost) : Screen(host) {
    private val model = screenModel {
        ReadingStatsViewModel(host.catalog, host.stats, host.collections)
    }

    private val head = textPaint(Ui.T_TITLE, Ui.TITLE_FACE)
    private val metricLabel = textPaint(10f, Ui.LABEL_FACE)
    private val metricValue = textPaint(15f, Ui.TITLE_FACE)
    private val dayLabel = textPaint(9f, Ui.BODY_FACE)
    private val section = textPaint(Ui.T_LABEL, Ui.LABEL_FACE)
    private val item = textPaint(Ui.T_BODY, Ui.LABEL_FACE)
    private val small = textPaint(10.5f, Ui.BODY_FACE)
    private val tiny = textPaint(9f, Ui.BODY_FACE)
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = Ui.unit(context) }
    private val chevron = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * Ui.unit(context)
        strokeCap = Paint.Cap.ROUND
    }
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arrow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arrowPath = Path()
    private val barPath = Path()
    private val rect = RectF()

    private data class Entry(
        val row: StatsRow,
        val child: ShelfBook?,
        val top: Float,
        val height: Float,
    )

    private val rows get() = model.state.value.rows
    private val expandedKeys get() = model.state.value.expanded
    private val weekSeconds get() = model.state.value.week
    private val todayIndex get() = model.state.value.todayIndex
    private val todaySeconds get() = model.state.value.today
    private val weekTotal get() = model.state.value.weekTotal
    private val totalSeconds get() = model.state.value.total
    private val cardPad = 36 * Ui.unit(context)
    private val rowPad = 34 * Ui.unit(context)
    private var entries: List<Entry> = emptyList()
    private var contentHeight = 0f
    private var viewportTop = 0f
    private var viewportBottom = 0f
    private var scroll = 0
    private var downY = 0f
    private var dragged = false
    private val tapHandler = Handler(Looper.getMainLooper())
    private var pendingTap: Runnable? = null
    private var lastTapKey: String? = null
    private var lastTapAt = 0L

    private fun textPaint(size: Float, face: Typeface) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(context, size)
        typeface = face
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        model.refresh()
        renderState(model.state) {
            rebuild()
            invalidate()
        }
    }

    override fun onResume() = model.refresh()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val d = Ui.unit(context)
        viewportTop = 30 * d
        viewportBottom = h - 7 * d
        rebuild()
    }

    /** 展开状态或行集合变化后重算每行的位置与总高度。 */
    private fun rebuild() {
        if (width <= 0) return
        val d = Ui.unit(context)
        val list = ArrayList<Entry>(rows.size)
        var y = ROWS_TOP * d
        for (row in rows) {
            list.add(Entry(row, null, y, ROW_HEIGHT * d))
            y += ROW_HEIGHT * d
            if (row.isGroup && row.key in expandedKeys) {
                for (book in row.books) {
                    list.add(Entry(row, book, y, CHILD_HEIGHT * d))
                    y += CHILD_HEIGHT * d
                }
            }
        }
        entries = list
        contentHeight = y + BOTTOM_PAD * d
        scroll = scroll.coerceIn(0, maxScroll())
    }

    private fun maxScroll(): Int {
        val visible = viewportBottom - viewportTop
        if (visible <= 0) return 0
        return (contentHeight - visible).toInt().coerceAtLeast(0)
    }

    override fun onDraw(canvas: Canvas) {
        val colors = Ui.palette(context)
        val background = colors[Ui.C_BG]
        canvas.drawColor(background)
        val d = Ui.unit(context)
        val w = width.toFloat()

        head.color = colors[Ui.C_ON_SURFACE]
        val title = "阅读统计"
        val titleX = (w - head.measureText(title)) / 2
        canvas.drawText(title, titleX, 22 * d, head)

        canvas.save()
        canvas.clipRect(0f, viewportTop, w, viewportBottom)
        val base = viewportTop - scroll
        drawDashboard(canvas, colors, d, w, base)
        drawSection(canvas, colors, d, w, base)
        if (rows.isEmpty()) drawEmpty(canvas, colors, d, w, base)
        else drawRows(canvas, colors, d, w, base)
        canvas.restore()

        val max = maxScroll()
        // 与书架/设置共用同一套缓存渐变，避免滚动时每帧新建 LinearGradient。
        Ui.drawScrollBlur(
            canvas, 0f, viewportTop, w, viewportBottom, background,
            scroll.toFloat(), max.toFloat(), Ui.scrollBlurEdge(context),
        )
        if (max > 10 * d && scroll < max - 1) {
            val cx = w / 2
            val cy = viewportBottom - 8 * d
            chevron.color = colors[Ui.C_ON_SURFACE_VARIANT]
            chevron.alpha = 150
            canvas.drawLine(cx - 4 * d, cy - 2 * d, cx, cy + 2 * d, chevron)
            canvas.drawLine(cx, cy + 2 * d, cx + 4 * d, cy - 2 * d, chevron)
        }
    }

    private fun drawDashboard(canvas: Canvas, colors: IntArray, d: Float, w: Float, base: Float) {
        val top = base + CARD_TOP * d
        val left = cardPad
        val right = w - cardPad
        val bottom = top + CARD_HEIGHT * d
        val radius = Ui.cardRadius(context)
        card.color = colors[Ui.C_SURFACE_HIGH]
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, card)
        canvas.save()
        canvas.clipRect(left, top, right, bottom)

        val innerLeft = left + 8 * d
        val innerRight = right - 8 * d
        val columnWidth = (innerRight - innerLeft) / 3
        for (index in METRIC_LABELS.indices) {
            val cx = innerLeft + columnWidth * (index + 0.5f)
            val label = METRIC_LABELS[index]
            metricLabel.color = colors[Ui.C_ON_SURFACE_VARIANT]
            canvas.drawText(label, cx - metricLabel.measureText(label) / 2, top + 14 * d, metricLabel)

            val value = when (index) {
                0 -> ReadingDuration.short(todaySeconds)
                1 -> ReadingDuration.short(weekTotal)
                else -> ReadingDuration.short(totalSeconds)
            }
            var size = if (index == 0) 20f else 14.5f
            metricValue.textSize = Ui.sp(context, size)
            while (size > 10 && metricValue.measureText(value) > columnWidth - 6 * d) {
                size -= 0.5f
                metricValue.textSize = Ui.sp(context, size)
            }
            metricValue.color = colors[if (index == 0) Ui.C_PRIMARY else Ui.C_ON_SURFACE]
            canvas.drawText(value, cx - metricValue.measureText(value) / 2, top + 38 * d, metricValue)

            if (index < METRIC_LABELS.lastIndex) {
                line.color = Ui.withAlpha(colors[Ui.C_OUTLINE], 56)
                val x = innerLeft + columnWidth * (index + 1)
                canvas.drawLine(x, top + 10 * d, x, top + 40 * d, line)
            }
        }
        line.color = Ui.withAlpha(colors[Ui.C_OUTLINE], 44)
        canvas.drawLine(innerLeft + 12 * d, top + 44 * d, innerRight - 12 * d, top + 44 * d, line)

        val week = weekSeconds
        if (week.isEmpty()) {
            canvas.restore()
            return
        }
        val chartLeft = innerLeft + 14 * d
        val chartRight = innerRight - 14 * d
        val barBase = top + 80 * d
        var max = 0
        var maxIndex = 0
        for (index in week.indices) {
            val seconds = week[index]
            if (seconds > max) {
                max = seconds
                maxIndex = index
            }
        }
        val maxValue = max.coerceAtLeast(1)
        val slot = (chartRight - chartLeft) / week.size
        val barWidth = minOf(11 * d, slot * 0.55f)
        // 只保留一条低对比基线；柱体本身承担数据层级，不再画满格参考线。
        line.color = Ui.withAlpha(colors[Ui.C_OUTLINE], 48)
        canvas.drawLine(chartLeft, barBase, chartRight, barBase, line)
        for (index in week.indices) {
            val seconds = week[index]
            val cx = chartLeft + slot * (index + 0.5f)
            val today = index == todayIndex
            val highest = max > 0 && index == maxIndex
            if (seconds > 0) {
                val height = maxOf(3 * d, 20 * d * seconds / maxValue)
                val barTop = barBase - height
                bar.color = when {
                    today -> colors[Ui.C_PRIMARY]
                    highest -> Ui.withAlpha(colors[Ui.C_PRIMARY], 190)
                    else -> Ui.withAlpha(colors[Ui.C_SECONDARY], 150)
                }
                drawTopBar(canvas, cx - barWidth / 2, barTop, cx + barWidth / 2, barBase, barWidth / 2)
                if (today || highest) {
                    val minutes = (seconds / 60).coerceAtLeast(1)
                    val value = "${minutes}分"
                    tiny.textSize = Ui.sp(context, 7.5f)
                    tiny.color = if (today) colors[Ui.C_PRIMARY] else Ui.withAlpha(colors[Ui.C_PRIMARY], 200)
                    canvas.drawText(value, cx - tiny.measureText(value) / 2f, barTop - 3 * d, tiny)
                }
            }
            dayLabel.color = when {
                today -> colors[Ui.C_PRIMARY]
                highest -> Ui.withAlpha(colors[Ui.C_PRIMARY], 190)
                else -> colors[Ui.C_ON_SURFACE_VARIANT]
            }
            dayLabel.typeface = if (today || highest) Ui.LABEL_FACE else Ui.BODY_FACE
            val label = ReadingDays.weekLabel(index)
            canvas.drawText(label, cx - dayLabel.measureText(label) / 2, top + 91 * d, dayLabel)
        }
        canvas.restore()
    }

    /** 仅顶部圆角的柱形，底部贴住基线，视觉上比整根圆角更像数据柱。 */
    private fun drawTopBar(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, radius: Float) {
        val height = bottom - top
        val r = minOf(radius, height)
        barPath.reset()
        barPath.moveTo(left, bottom)
        barPath.lineTo(left, top + r)
        barPath.quadTo(left, top, left + r, top)
        barPath.lineTo(right - r, top)
        barPath.quadTo(right, top, right, top + r)
        barPath.lineTo(right, bottom)
        barPath.close()
        canvas.drawPath(barPath, bar)
    }

    private fun drawSection(canvas: Canvas, colors: IntArray, d: Float, w: Float, base: Float) {
        val y = base + SECTION_BASELINE * d
        val heading = "按书籍"
        section.color = Ui.sectionColor(context, colors)
        canvas.drawText(heading, rowPad + 8 * d, y, section)
        val info = "共 ${model.state.value.bookCount} 本 · 已读 ${model.state.value.readCount} 本 · 双击看记录"
        tiny.textSize = Ui.sp(context, 9f)
        tiny.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val infoRight = w - rowPad - 8 * d
        val infoMax = infoRight - (rowPad + 16 * d + section.measureText(heading))
        val shown = Ui.ellipsis(tiny, info, infoMax.coerceAtLeast(0f))
        canvas.drawText(shown, infoRight - tiny.measureText(shown), y, tiny)
    }

    private fun drawEmpty(canvas: Canvas, colors: IntArray, d: Float, w: Float, base: Float) {
        small.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val empty = "还没有阅读记录"
        canvas.drawText(empty, (w - small.measureText(empty)) / 2, base + 150 * d, small)
        tiny.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val tip = "打开一本书开始计时"
        canvas.drawText(tip, (w - tiny.measureText(tip)) / 2, base + 168 * d, tiny)
    }

    private fun drawRows(canvas: Canvas, colors: IntArray, d: Float, w: Float, base: Float) {
        for (entry in entries) {
            val y = base + entry.top
            if (y + entry.height < viewportTop || y > viewportBottom) continue
            if (entry.child == null) drawGroupOrBook(canvas, colors, d, w, entry, y)
            else drawChild(canvas, colors, d, w, entry, y)
        }
    }

    private fun drawGroupOrBook(
        canvas: Canvas,
        colors: IntArray,
        d: Float,
        w: Float,
        entry: Entry,
        y: Float,
    ) {
        val row = entry.row
        val height = entry.height
        val radius = Ui.cardRadius(context)
        card.color = Ui.cardHighColor(context, colors)
        canvas.drawRoundRect(rowPad, y + d, w - rowPad, y + height - 2 * d, radius, radius, card)
        canvas.save()
        canvas.clipRect(rowPad, y + d, w - rowPad, y + height - 2 * d)

        val progress = if (row.percent > 0) "${row.percent}%" else "未读"
        small.textSize = Ui.sp(context, 10f)
        small.color = colors[Ui.C_ON_PRIMARY_CONTAINER]
        val pillWidth = small.measureText(progress) + 12 * d
        val pillHeight = 18 * d
        val pillRight = w - rowPad - 10 * d
        val pillTop = y + 7 * d
        chip.color = colors[Ui.C_PRIMARY_CONTAINER]
        canvas.drawRoundRect(pillRight - pillWidth, pillTop, pillRight, pillTop + pillHeight, pillHeight / 2, pillHeight / 2, chip)
        canvas.drawText(progress, pillRight - pillWidth + 5 * d, pillTop + pillHeight * 0.7f, small)

        var contentLeft = rowPad + 14 * d
        if (row.isGroup) {
            drawArrow(canvas, contentLeft + 4 * d, y + 16 * d, row.key in expandedKeys, colors[Ui.C_ON_SURFACE_VARIANT], d)
            contentLeft += 12 * d
        }
        val nameWidth = pillRight - pillWidth - contentLeft - 8 * d
        item.textSize = Ui.sp(context, 15f)
        item.color = colors[Ui.C_ON_SURFACE]
        canvas.drawText(Ui.ellipsis(item, row.title, nameWidth), contentLeft, y + 17 * d, item)

        small.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val meta = if (row.isGroup) {
            val suffix = when {
                row.manual && row.auto -> "合集 · 自动"
                row.manual -> "合集"
                else -> "自动合并"
            }
            "${ReadingDuration.duration(row.seconds)} · ${row.books.size} 卷 · 已读 ${row.readCount} 本 · $suffix"
        } else {
            ReadingDuration.duration(row.seconds)
        }
        small.textSize = Ui.sp(context, 10.5f)
        canvas.drawText(Ui.ellipsis(small, meta, w - contentLeft - rowPad - 8 * d), contentLeft, y + 32 * d, small)

        val track = Ui.withAlpha(colors[Ui.C_OUTLINE], 70)
        Ui.drawProgressBar(context, canvas, contentLeft, y + 36 * d, w - contentLeft, y + 41 * d, row.percent / 100f, track, colors[Ui.C_PRIMARY])
        canvas.restore()
    }

    private fun drawChild(canvas: Canvas, colors: IntArray, d: Float, w: Float, entry: Entry, y: Float) {
        val child = entry.child ?: return
        val left = rowPad + 14 * d + 12 * d
        val right = w - rowPad - 12 * d
        val height = entry.height
        small.textSize = Ui.sp(context, 10.5f)
        tiny.textSize = Ui.sp(context, 9.5f)
        val info = "${child.progress.percent.coerceIn(0, 100)}% · ${ReadingDuration.duration(child.seconds)}"
        val infoWidth = tiny.measureText(info)
        tiny.color = colors[Ui.C_ON_SURFACE_VARIANT]
        canvas.drawText(info, right - infoWidth, y + height * 0.62f, tiny)
        small.color = colors[Ui.C_ON_SURFACE]
        val nameWidth = right - infoWidth - left - 8 * d
        canvas.drawText(Ui.ellipsis(small, SeriesTitle.baseTitle(child.name), nameWidth), left, y + height * 0.62f, small)
    }

    private fun drawArrow(canvas: Canvas, cx: Float, cy: Float, expanded: Boolean, color: Int, d: Float) {
        val s = 3.4f * d
        arrowPath.reset()
        if (expanded) {
            arrowPath.moveTo(cx - s, cy - s * 0.45f)
            arrowPath.lineTo(cx + s, cy - s * 0.45f)
            arrowPath.lineTo(cx, cy + s * 0.75f)
        } else {
            arrowPath.moveTo(cx - s * 0.45f, cy - s)
            arrowPath.lineTo(cx + s * 0.75f, cy)
            arrowPath.lineTo(cx - s * 0.45f, cy + s)
        }
        arrowPath.close()
        arrow.color = color
        canvas.drawPath(arrowPath, arrow)
    }

    private fun entryAt(screenY: Float): Entry? {
        if (screenY < viewportTop || screenY > viewportBottom) return null
        val contentY = screenY - viewportTop + scroll
        return entries.firstOrNull { contentY >= it.top && contentY < it.top + it.height }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = event.y
                dragged = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = event.y - downY
                if (!dragged && abs(dy) > 6 * Ui.unit(context)) {
                    dragged = true
                    cancelPendingTap()
                }
                if (dragged) {
                    scrollByAmount(dy * host.settings.current.touchGain)
                    downY = event.y
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!dragged) handleTap(event.y)
                dragged = false
            }
            MotionEvent.ACTION_CANCEL -> {
                dragged = false
                cancelPendingTap()
            }
        }
        return true
    }

    /**
     * 双击书籍进入详细记录；单击仍保留原动作（合集展开、分卷/单本打开阅读）。
     * 单击延后到双击窗口结束再执行，第二次点按会取消它，不会先开书再进详情。
     */
    private fun handleTap(screenY: Float) {
        val entry = entryAt(screenY) ?: return
        val key = entryKey(entry)
        val now = SystemClock.uptimeMillis()
        if (key == lastTapKey && now - lastTapAt <= DOUBLE_TAP_MS) {
            cancelPendingTap()
            lastTapKey = null
            lastTapAt = 0L
            Haptics.click(context)
            openRecord(entry)
            return
        }
        lastTapKey = key
        lastTapAt = now
        cancelPendingTap()
        val action = Runnable {
            pendingTap = null
            performSingleTap(entry)
        }
        pendingTap = action
        tapHandler.postDelayed(action, DOUBLE_TAP_MS)
    }

    private fun performSingleTap(entry: Entry) {
        val child = entry.child
        Haptics.tick(context)
        if (child != null) {
            host.openBook(child.name)
            return
        }
        if (entry.row.isGroup) {
            model.toggle(entry.row.key)
            return
        }
        entry.row.books.firstOrNull()?.let { host.openBook(it.name) }
    }

    private fun openRecord(entry: Entry) {
        val child = entry.child
        if (child != null) {
            host.setScreen(ReadingRecordView(host, SeriesTitle.baseTitle(child.name), listOf(child.name)))
            return
        }
        val row = entry.row
        host.setScreen(ReadingRecordView(host, row.title, row.books.map { it.name }))
    }

    private fun entryKey(entry: Entry): String =
        entry.child?.let { "c:${it.name}" } ?: "r:${entry.row.key}"

    private fun cancelPendingTap() {
        pendingTap?.let { tapHandler.removeCallbacks(it) }
        pendingTap = null
    }

    override fun onDetachedFromWindow() {
        cancelPendingTap()
        tapHandler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }

    private fun scrollByAmount(amount: Float) {
        scroll = (scroll - amount).toInt().coerceIn(0, maxScroll())
        invalidate()
    }

    override fun handleRotary(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_SCROLL) return false
        var value = event.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (value == 0f) value = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (value == 0f || !value.isFinite()) return false
        scrollByAmount(Ui.dp(context, host.settings.current.crownScrollDp(value)))
        return true
    }

    override fun onBack(): Boolean {
        host.showLibrary()
        return true
    }

    private companion object {
        const val CARD_TOP = 2f
        const val CARD_HEIGHT = 96f
        const val SECTION_BASELINE = 110f
        const val ROWS_TOP = 120f
        const val ROW_HEIGHT = 44f
        const val CHILD_HEIGHT = 32f
        const val BOTTOM_PAD = 26f
        const val DOUBLE_TAP_MS = 300L
        val METRIC_LABELS = listOf("今日", "本周", "累计")
    }
}
