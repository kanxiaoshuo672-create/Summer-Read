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
import android.view.ViewConfiguration
import com.dsh.watchreader.repository.ShelfBook
import com.dsh.watchreader.viewmodel.ReadingStatsViewModel
import com.dsh.watchreader.viewmodel.StatsFilter
import com.dsh.watchreader.viewmodel.StatsGroups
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
    private val dayLabel = textPaint(10f, Ui.BODY_FACE)
    private val section = textPaint(Ui.T_LABEL, Ui.LABEL_FACE)
    private val item = textPaint(Ui.T_BODY, Ui.LABEL_FACE)
    private val small = textPaint(10.5f, Ui.BODY_FACE)
    private val tiny = textPaint(10f, Ui.BODY_FACE)
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = Ui.unit(context) }
    private val chevron = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * Ui.unit(context)
        strokeCap = Paint.Cap.ROUND
    }
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val filterBg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val filterRect = RectF()
    private val barPath = Path()
    private val rect = RectF()

    private data class Entry(
        val row: StatsRow,
        val child: ShelfBook?,
        val top: Float,
        val height: Float,
    )

    private val rows get() = model.state.value.rows
    private val visibleRows get() = model.state.value.visibleRows
    private val filter get() = model.state.value.filter
    private val expandedKeys get() = model.state.value.expanded
    private val weekSeconds get() = model.state.value.week
    private val todayIndex get() = model.state.value.todayIndex
    private val todaySeconds get() = model.state.value.todaySeconds
    private val weekTotal get() = model.state.value.weekTotal
    private val totalSeconds get() = model.state.value.total
    private val weekOffset get() = model.state.value.weekOffset
    private val weekRangeLabel get() = model.state.value.weekRangeLabel
    private val selectedDayIndex get() = model.state.value.selectedDayIndex
    private val cardPad = 36 * Ui.unit(context)
    private val rowPad = 34 * Ui.unit(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var entries: List<Entry> = emptyList()
    private var contentHeight = 0f
    private var viewportTop = 0f
    private var viewportBottom = 0f
    private var scroll = 0
    private var downX = 0f
    private var downY = 0f
    private var dragged = false
    private var touchInCard = false
    private var horizontalSwipe = false
    private val tapHandler = Handler(Looper.getMainLooper())
    private var pendingTap: Runnable? = null
    private var lastTapKey: String? = null
    private var lastTapAt = 0L

    private fun textPaint(size: Float, face: Typeface) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(context, size)
        typeface = face
    }

    init {
        // 数值与副信息统一等宽数字，切周/刷新时不会左右抖动。
        metricValue.tabularNumbers()
        tiny.tabularNumbers()
        small.tabularNumbers()
    }

    private fun TextPaint.tabularNumbers() {
        try {
            fontFeatureSettings = "tnum"
        } catch (_: Exception) {
            // 旧设备不支持字体特性时保持默认字形。
        }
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
        viewportTop = 36 * d
        viewportBottom = h - 7 * d
        rebuild()
    }

    /** 展开状态或行集合变化后重算每行的位置与总高度。 */
    private fun rebuild() {
        if (width <= 0) return
        val d = Ui.unit(context)
        val list = ArrayList<Entry>(visibleRows.size)
        var y = ROWS_TOP * d
        for (row in visibleRows) {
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
        // 与书架、设置页统一：Ui.T_TITLE 字号、同一视觉中心，消除切页跳动。
        canvas.drawText(title, titleX, Ui.baseline(head.ascent(), head.descent(), TITLE_CENTER * d), head)

        canvas.save()
        canvas.clipRect(0f, viewportTop, w, viewportBottom)
        val base = viewportTop - scroll
        drawDashboard(canvas, colors, d, w, base)
        drawSection(canvas, colors, d, w, base)
        if (visibleRows.isEmpty()) drawEmpty(canvas, colors, d, w, base)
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
        rect.set(left, top, right, bottom)
        Ui.drawSurfaceStroke(context, canvas, rect, colors[Ui.C_OUTLINE], first = true, last = true)
        canvas.save()
        canvas.clipRect(left, top, right, bottom)

        val innerLeft = left + 8 * d
        val innerRight = right - 8 * d
        val totalWidth = innerRight - innerLeft
        val weightSum = METRIC_WEIGHTS.sum()
        var columnLeft = innerLeft
        for (index in METRIC_LABELS.indices) {
            // 中间列更宽：日期范围（12/07–12/13）在小圆屏上也不被省略。
            // 按权重和归一化，保证三列严格填满 totalWidth，右侧两列不会被裁掉。
            val columnWidth = totalWidth * (METRIC_WEIGHTS[index] / weightSum)
            val cx = columnLeft + columnWidth / 2f
            val label = when (index) {
                1 -> if (weekOffset == 0) "本周" else weekRangeLabel
                else -> METRIC_LABELS[index]
            }
            metricLabel.color = colors[Ui.C_ON_SURFACE_VARIANT]
            val shownLabel = Ui.ellipsis(metricLabel, label, columnWidth - 4 * d)
            canvas.drawText(
                shownLabel, cx - metricLabel.measureText(shownLabel) / 2, top + 14 * d, metricLabel,
            )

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
            columnLeft += columnWidth
        }
        // 三列只靠字号/色彩拉开层级，不再用竖线切割仪表盘。
        line.color = Ui.withAlpha(colors[Ui.C_OUTLINE], 44)
        canvas.drawLine(innerLeft + 12 * d, top + 45 * d, innerRight - 12 * d, top + 45 * d, line)

        val week = weekSeconds
        if (week.isEmpty()) {
            canvas.restore()
            return
        }
        val chartLeft = chartLeft(d)
        val chartRight = chartRight(w, d)
        val chartBase = top + CHART_BASE * d
        val summaryCenter = top + SUMMARY_Y * d
        var max = 0
        var maxIndex = 0
        for (index in week.indices) {
            val seconds = week[index]
            if (seconds > max) {
                max = seconds
                maxIndex = index
            }
        }
        drawSummary(canvas, colors, d, chartLeft, chartRight, summaryCenter, max, maxIndex)
        // 箭头相对柱图边缘外移，避免视觉上贴压首尾柱子。
        val leftArrowX = chartLeft - ARROW_OUTSET * d
        val rightArrowX = chartRight + ARROW_OUTSET * d
        drawWeekChevron(canvas, leftArrowX, summaryCenter, left = true,
            colors[Ui.C_ON_SURFACE_VARIANT].let { Ui.withAlpha(it, 160) }, d)
        val rightColor = if (weekOffset < 0) {
            Ui.withAlpha(colors[Ui.C_PRIMARY], 220)
        } else {
            Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], 64)
        }
        drawWeekChevron(canvas, rightArrowX, summaryCenter, left = false, rightColor, d)

        val maxValue = max.coerceAtLeast(1)
        val slot = (chartRight - chartLeft) / week.size
        val barWidth = minOf(11 * d, slot * 0.55f)
        // 满高淡底轨：时长 0 的日子也保留 7 日节律，同时不与真实柱体争抢层级。
        bar.color = Ui.withAlpha(colors[Ui.C_OUTLINE], 24)
        for (index in week.indices) {
            val cx = chartLeft + slot * (index + 0.5f)
            drawTopBar(
                canvas, cx - barWidth / 2, chartBase - CHART_HEIGHT * d,
                cx + barWidth / 2, chartBase, barWidth / 2,
            )
        }
        line.color = Ui.withAlpha(colors[Ui.C_OUTLINE], 48)
        canvas.drawLine(chartLeft, chartBase, chartRight, chartBase, line)
        for (index in week.indices) {
            val seconds = week[index]
            val cx = chartLeft + slot * (index + 0.5f)
            val selectedHere = selectedDayIndex == index
            val showToday = selectedDayIndex == null && weekOffset == 0 && index == todayIndex
            val showHighest = selectedDayIndex == null && max > 0 && index == maxIndex
            if (seconds > 0) {
                val height = maxOf(3 * d, CHART_HEIGHT * d * seconds / maxValue)
                val barTop = chartBase - height
                bar.color = when {
                    selectedHere -> colors[Ui.C_PRIMARY]
                    showToday -> colors[Ui.C_PRIMARY]
                    showHighest -> Ui.withAlpha(colors[Ui.C_PRIMARY], 190)
                    else -> Ui.withAlpha(colors[Ui.C_SECONDARY], 150)
                }
                drawTopBar(canvas, cx - barWidth / 2, barTop, cx + barWidth / 2, chartBase, barWidth / 2)
            }
            dayLabel.color = when {
                selectedHere || showToday -> colors[Ui.C_PRIMARY]
                showHighest -> Ui.withAlpha(colors[Ui.C_PRIMARY], 190)
                else -> colors[Ui.C_ON_SURFACE_VARIANT]
            }
            dayLabel.typeface = if (selectedHere || showToday || showHighest) Ui.LABEL_FACE else Ui.BODY_FACE
            val label = ReadingDays.weekLabel(index)
            canvas.drawText(label, cx - dayLabel.measureText(label) / 2, top + DAY_LABEL_Y * d, dayLabel)
        }
        canvas.restore()
    }

    /** 分割线与柱图之间的一行固定摘要；柱子本身不再挂浮动文字，避免换位/裁切。 */
    private fun drawSummary(
        canvas: Canvas,
        colors: IntArray,
        d: Float,
        chartLeft: Float,
        chartRight: Float,
        centerY: Float,
        max: Int,
        maxIndex: Int,
    ) {
        val selected = selectedDayIndex
        val week = weekSeconds
        val summary = when {
            selected != null -> {
                val seconds = week.getOrElse(selected) { 0 }
                val day = "周" + ReadingDays.weekLabel(selected)
                if (seconds <= 0) "$day · 未阅读" else "$day · ${ReadingDuration.short(seconds)}"
            }
            max <= 0 -> if (weekOffset == 0) "本周暂无阅读" else "当周暂无阅读"
            else -> "最高 周${ReadingDays.weekLabel(maxIndex)} ${ReadingDuration.short(max)}"
        }
        small.textSize = Ui.sp(context, 10.5f)
        small.color = if (selected != null) colors[Ui.C_PRIMARY] else colors[Ui.C_ON_SURFACE_VARIANT]
        val maxWidth = (chartRight - chartLeft - 28 * d).coerceAtLeast(0f)
        val shown = Ui.ellipsis(small, summary, maxWidth)
        canvas.drawText(
            shown, (chartLeft + chartRight) / 2f - small.measureText(shown) / 2f,
            Ui.baseline(small.ascent(), small.descent(), centerY), small,
        )
    }

    /** 复用 Ui.drawChevron；左箭头通过 180° 旋转得到，不新建 Path/Paint。 */
    private fun drawWeekChevron(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        left: Boolean,
        color: Int,
        d: Float,
    ) {
        canvas.save()
        if (left) canvas.rotate(180f, cx, cy)
        Ui.drawChevron(canvas, cx, cy, Ui.CHEVRON_RIGHT, color, 3.2f * d, 1.4f * d)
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
        val headingX = rowPad + 8 * d
        canvas.drawText(heading, headingX, y, section)

        // 筛选胶囊和「按书籍」同一行，不额外占用高度；放不下数字时只显示状态名。
        val current = filter
        val label = when (current) {
            StatsFilter.ALL -> "全部"
            StatsFilter.READING -> "在读"
            StatsFilter.FINISHED -> "读完"
        }
        val count = StatsGroups.countBooks(rows, current)
        val height = 19 * d
        val padH = 10 * d
        val right = w - rowPad - 8 * d
        val available = (right - headingX - section.measureText(heading) - 8 * d).coerceAtLeast(0f)
        small.textSize = Ui.sp(context, 10f)
        var text = "$label $count"
        var textWidth = small.measureText(text) + padH * 2
        if (textWidth > available) {
            text = label
            textWidth = small.measureText(text) + padH * 2
        }
        val left = right - textWidth
        val centerY = y - 4 * d
        val top = centerY - height / 2
        val bottom = centerY + height / 2
        if (bottom < viewportTop || top > viewportBottom) filterRect.setEmpty()
        else filterRect.set(left, top, right, bottom)

        filterBg.color = if (current == StatsFilter.ALL) {
            Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], 28)
        } else {
            colors[Ui.C_PRIMARY_CONTAINER]
        }
        canvas.drawRoundRect(left, top, right, bottom, height / 2, height / 2, filterBg)
        small.color = if (current == StatsFilter.ALL) {
            colors[Ui.C_ON_SURFACE_VARIANT]
        } else {
            colors[Ui.C_ON_PRIMARY_CONTAINER]
        }
        canvas.drawText(
            text, left + padH,
            Ui.baseline(small.ascent(), small.descent(), centerY), small,
        )
    }

    private fun drawEmpty(canvas: Canvas, colors: IntArray, d: Float, w: Float, base: Float) {
        small.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val empty = when (filter) {
            StatsFilter.READING -> "暂时没有在读的书籍"
            StatsFilter.FINISHED -> "还没有读完的书籍"
            StatsFilter.ALL -> "还没有阅读记录"
        }
        canvas.drawText(empty, (w - small.measureText(empty)) / 2, base + 150 * d, small)
        tiny.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val tip = "打开一本书开始计时"
        canvas.drawText(tip, (w - tiny.measureText(tip)) / 2, base + 168 * d, tiny)
    }

    private fun drawRows(canvas: Canvas, colors: IntArray, d: Float, w: Float, base: Float) {
        if (visibleRows.isEmpty()) return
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
        rect.set(rowPad, y + d, w - rowPad, y + height - 2 * d)
        Ui.drawSurfaceStroke(context, canvas, rect, colors[Ui.C_OUTLINE], first = true, last = true)
        canvas.save()
        canvas.clipRect(rowPad, y + d, w - rowPad, y + height - 2 * d)

        val progress = if (row.percent > 0) "${row.percent}%" else "未读"
        small.textSize = Ui.sp(context, 10f)
        small.color = colors[Ui.C_ON_PRIMARY_CONTAINER]
        val pillWidth = small.measureText(progress) + 12 * d
        val pillHeight = 18 * d
        val pillRight = w - rowPad - 10 * d
        val pillTop = y + 4 * d
        val titleCenter = pillTop + pillHeight / 2
        chip.color = colors[Ui.C_PRIMARY_CONTAINER]
        canvas.drawRoundRect(pillRight - pillWidth, pillTop, pillRight, pillTop + pillHeight, pillHeight / 2, pillHeight / 2, chip)
        canvas.drawText(
            progress, pillRight - pillWidth + 5 * d,
            Ui.baseline(small.ascent(), small.descent(), titleCenter), small,
        )

        var contentLeft = rowPad + 14 * d
        if (row.isGroup) {
            Ui.drawChevron(
                canvas, contentLeft + 4 * d, titleCenter,
                if (row.key in expandedKeys) Ui.CHEVRON_DOWN else Ui.CHEVRON_RIGHT,
                colors[Ui.C_ON_SURFACE_VARIANT], 3.4f * d,
            )
            contentLeft += 12 * d
        }
        val nameWidth = pillRight - pillWidth - contentLeft - 8 * d
        item.textSize = Ui.sp(context, 15f)
        item.color = colors[Ui.C_ON_SURFACE]
        canvas.drawText(
            Ui.ellipsis(item, row.title, nameWidth), contentLeft,
            Ui.baseline(item.ascent(), item.descent(), titleCenter), item,
        )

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

        val track = Ui.withAlpha(colors[Ui.C_OUTLINE], Ui.OUTLINE_STRONG)
        Ui.drawProgressBar(context, canvas, contentLeft, y + 36 * d, w - contentLeft, y + 41 * d, row.percent / 100f, track, colors[Ui.C_PRIMARY])
        canvas.restore()
    }

    private fun drawChild(canvas: Canvas, colors: IntArray, d: Float, w: Float, entry: Entry, y: Float) {
        val child = entry.child ?: return
        val left = rowPad + 14 * d + 12 * d
        val right = w - rowPad - 12 * d
        val height = entry.height
        val centerY = y + height / 2f
        line.color = Ui.withAlpha(colors[Ui.C_OUTLINE], Ui.OUTLINE_DIVIDER)
        canvas.drawLine(rowPad + 16 * d, y + 6 * d, rowPad + 16 * d, y + height - 6 * d, line)
        small.textSize = Ui.sp(context, 10.5f)
        tiny.textSize = Ui.sp(context, 10f)
        val info = "${child.progress.percent.coerceIn(0, 100)}% · ${ReadingDuration.duration(child.seconds)}"
        val infoWidth = tiny.measureText(info)
        tiny.color = colors[Ui.C_ON_SURFACE_VARIANT]
        canvas.drawText(
            info, right - infoWidth,
            Ui.baseline(tiny.ascent(), tiny.descent(), centerY), tiny,
        )
        small.color = colors[Ui.C_ON_SURFACE]
        val nameWidth = right - infoWidth - left - 8 * d
        canvas.drawText(
            Ui.ellipsis(small, SeriesTitle.baseTitle(child.name), nameWidth), left,
            Ui.baseline(small.ascent(), small.descent(), centerY), small,
        )
    }

    private fun entryAt(screenY: Float): Entry? {
        if (screenY < viewportTop || screenY > viewportBottom) return null
        val contentY = screenY - viewportTop + scroll
        return entries.firstOrNull { contentY >= it.top && contentY < it.top + it.height }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                dragged = false
                horizontalSwipe = false
                touchInCard = inDashboard(event.x, event.y)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (!dragged && !horizontalSwipe) {
                    if (touchInCard && abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.2f) {
                        horizontalSwipe = true
                        cancelPendingTap()
                    } else if (abs(dy) > 6 * Ui.unit(context)) {
                        dragged = true
                        cancelPendingTap()
                        scrollByAmount(dy * host.settings.current.touchGain)
                        downY = event.y
                    }
                } else if (dragged && !horizontalSwipe) {
                    scrollByAmount(dy * host.settings.current.touchGain)
                    downY = event.y
                }
            }
            MotionEvent.ACTION_UP -> {
                if (horizontalSwipe) {
                    val dx = event.x - downX
                    if (dx > 0f) model.shiftWeek(-1) else if (dx < 0f) model.shiftWeek(1)
                } else if (!dragged) {
                    if (touchInCard) handleDashboardTap(event.x, event.y)
                    else handleTap(event.x, event.y)
                }
                dragged = false
                horizontalSwipe = false
                touchInCard = false
            }
            MotionEvent.ACTION_CANCEL -> {
                dragged = false
                horizontalSwipe = false
                touchInCard = false
                cancelPendingTap()
            }
        }
        return true
    }

    private fun inDashboard(x: Float, y: Float): Boolean {
        if (width <= 0) return false
        val top = viewportTop - scroll + CARD_TOP * Ui.unit(context)
        val bottom = top + CARD_HEIGHT * Ui.unit(context)
        return x >= cardPad && x <= width - cardPad && y >= top && y <= bottom
    }

    private fun handleDashboardTap(x: Float, y: Float): Boolean {
        if (width <= 0) return false
        val d = Ui.unit(context)
        val top = viewportTop - scroll + CARD_TOP * d
        val summaryY = top + SUMMARY_Y * d
        val chartLeft = chartLeft(d)
        val chartRight = chartRight(width.toFloat(), d)
        val leftArrowX = chartLeft - ARROW_OUTSET * d
        val rightArrowX = chartRight + ARROW_OUTSET * d
        // 热区只覆盖摘要行，垂直方向不再下探到柱图区域。
        if (abs(y - summaryY) <= ARROW_HIT * d) {
            if (abs(x - leftArrowX) <= ARROW_HIT * d) {
                model.shiftWeek(-1)
                Haptics.tick(context)
                return true
            }
            if (abs(x - rightArrowX) <= ARROW_HIT * d) {
                if (weekOffset < 0) {
                    model.shiftWeek(1)
                    Haptics.tick(context)
                }
                return true
            }
        }
        val chartTop = top + 68 * d
        val chartBottom = top + 108 * d
        if (y >= chartTop && y <= chartBottom && x >= chartLeft && x <= chartRight) {
            val slot = (chartRight - chartLeft) / 7f
            val index = ((x - chartLeft) / slot).toInt().coerceIn(0, 6)
            model.selectDay(index)
            Haptics.tick(context)
            return true
        }
        return false
    }

    private fun chartLeft(d: Float): Float = cardPad + CHART_PAD * d

    private fun chartRight(w: Float, d: Float): Float = w - cardPad - CHART_PAD * d

    /**
     * 双击书籍进入详细记录；单击仍保留原动作（合集展开、分卷/单本打开阅读）。
     * 单击延后到双击窗口结束再执行，第二次点按会取消它，不会先开书再进详情。
     */
    private fun handleTap(screenX: Float, screenY: Float) {
        val d = Ui.unit(context)
        if (!filterRect.isEmpty &&
            screenX >= filterRect.left - 6 * d && screenX <= filterRect.right + 6 * d &&
            screenY >= filterRect.top - 6 * d && screenY <= filterRect.bottom + 6 * d
        ) {
            cancelPendingTap()
            lastTapKey = null
            lastTapAt = 0L
            Haptics.tick(context)
            model.cycleFilter()
            return
        }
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
            host.openBookFrom(child.name, -1, 0) { host.setScreen(ReadingStatsView(host)) }
            return
        }
        if (entry.row.isGroup) {
            model.toggle(entry.row.key)
            return
        }
        entry.row.books.firstOrNull()?.let { book ->
            host.openBookFrom(book.name, -1, 0) { host.setScreen(ReadingStatsView(host)) }
        }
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
        const val TITLE_CENTER = 25f
        const val CARD_TOP = 2f
        const val CARD_HEIGHT = 110f
        const val SECTION_BASELINE = 124f
        const val ROWS_TOP = 134f
        const val ROW_HEIGHT = 44f
        const val CHILD_HEIGHT = 32f
        const val BOTTOM_PAD = 26f
        const val SUMMARY_Y = 55f
        const val CHART_PAD = 22f
        const val CHART_BASE = 96f
        const val CHART_HEIGHT = 18f
        const val DAY_LABEL_Y = 107f
        const val ARROW_HIT = 10f
        const val ARROW_OUTSET = 10f
        const val DOUBLE_TAP_MS = 300L
        val METRIC_LABELS = listOf("今日", "本周", "累计")
        val METRIC_WEIGHTS = floatArrayOf(0.30f, 0.43f, 0.27f)
    }
}
