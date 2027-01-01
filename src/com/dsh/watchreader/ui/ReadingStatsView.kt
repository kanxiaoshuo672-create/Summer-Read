package com.dsh.watchreader.ui

import com.dsh.watchreader.viewmodel.model
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.data.ReadingDays
import com.dsh.watchreader.data.ReadingDuration
import com.dsh.watchreader.data.SeriesTitle
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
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
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val filterBg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val filterRect = RectF()
    private val barPath = Path()
    private val rect = RectF()
    private val contentRect = RectF()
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
    private val cardPad = UiCard.Style.REGULAR.padH * Ui.unit(context)
    private val rowPad = UiCard.Style.REGULAR.padH * Ui.unit(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val rowLayout = ReadingStatsLayout()
    private val entries get() = rowLayout.entries
    private val contentHeight get() = rowLayout.contentHeight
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
    private var expandAnimator: ValueAnimator? = null
    private var expandAnimKey: String? = null
    private var expandProgress = 1f
    private var pendingCollapseKey: String? = null
    private var sectionRows: List<StatsRow>? = null
    private var sectionFilter: StatsFilter? = null
    private var sectionBookCount = 0
    private var metricUnit = Float.NaN
    private val metricSeconds = IntArray(3) { Int.MIN_VALUE }
    private val metricValues = arrayOfNulls<String>(3)
    private val metricSizes = FloatArray(3) { -1f }
    private val metricWidths = FloatArray(3)
    private val metricColumnWidths = FloatArray(3) { Float.NaN }
    private val metricLabelInputs = arrayOfNulls<String>(3)
    private val metricLabelColumns = FloatArray(3) { Float.NaN }
    private val metricLabelTexts = arrayOfNulls<String>(3)
    private val metricLabelWidths = FloatArray(3)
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
            prepareSectionCount()
            rebuild()
            invalidate()
        }
    }
    /** 筛选项/行数据变化时统计一次；抽屉绘制不再遍历全部行。 */
    private fun prepareSectionCount() {
        if (rows !== sectionRows || filter != sectionFilter) {
            sectionRows = rows
            sectionFilter = filter
            sectionBookCount = StatsGroups.countBooks(rows, filter)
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
    /** 展开状态或行集合/宽度变化后重建 Entry；动画帧只原地更新位置。 */
    private fun rebuild() {
        if (width <= 0) return
        rowLayout.prepare(visibleRows, expandedKeys, width, Ui.unit(context), expandAnimKey, expandProgress)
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
            scroll.toFloat(), max.toFloat(), 20f * d,
        )
        if (max > 10 * d && scroll < max - 1) {
            Ui.drawChevron(
                canvas, w / 2, viewportBottom - 8 * d, Ui.CHEVRON_DOWN,
                Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], 150),
                3.4f * d, 1.6f * d,
            )
        }
    }
    private fun drawDashboard(canvas: Canvas, colors: IntArray, d: Float, w: Float, base: Float) {
        val top = base + ReadingStatsGeometry.CARD_TOP * d
        val left = cardPad
        val right = w - cardPad
        val bottom = top + ReadingStatsGeometry.CARD_HEIGHT * d
        card.color = colors[Ui.C_SURFACE_HIGH]
        rect.set(left, top, right, bottom)
        UiCard.draw(
            context, canvas, rect, card, colors[Ui.C_OUTLINE], d,
            style = UiCard.Style.HERO,
        )
        if (metricUnit != d) {
            metricUnit = d
            for (index in metricSizes.indices) {
                metricSizes[index] = -1f
                metricColumnWidths[index] = Float.NaN
                metricValues[index] = null
                metricLabelInputs[index] = null
                metricLabelColumns[index] = Float.NaN
                metricLabelTexts[index] = null
                metricSeconds[index] = Int.MIN_VALUE
            }
        }
        metricLabel.textSize = 10f * d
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
            if (metricLabelInputs[index] != label || metricLabelColumns[index] != columnWidth) {
                metricLabelInputs[index] = label
                metricLabelColumns[index] = columnWidth
                val shownLabel = Ui.ellipsis(metricLabel, label, columnWidth - 4 * d)
                metricLabelTexts[index] = shownLabel
                metricLabelWidths[index] = metricLabel.measureText(shownLabel)
            }
            val shownLabel = metricLabelTexts[index] ?: ""
            canvas.drawText(
                shownLabel, cx - metricLabelWidths[index] / 2, top + 14 * d, metricLabel,
            )
            val valueSeconds = when (index) {
                0 -> todaySeconds
                1 -> weekTotal
                else -> totalSeconds
            }
            if (metricSeconds[index] != valueSeconds) {
                metricSeconds[index] = valueSeconds
                metricValues[index] = ReadingDuration.short(valueSeconds)
                metricSizes[index] = -1f
                metricColumnWidths[index] = Float.NaN
            }
            val value = metricValues[index] ?: ""
            if (metricSizes[index] < 0f || metricColumnWidths[index] != columnWidth) {
                var size = if (index == 0) 20f else 14.5f
                val maxTextWidth = columnWidth - 6 * d
                metricValue.textSize = size * d
                while (size > 10f && metricValue.measureText(value) > maxTextWidth) {
                    size -= 0.5f
                    metricValue.textSize = size * d
                }
                metricSizes[index] = size
                metricColumnWidths[index] = columnWidth
                metricWidths[index] = metricValue.measureText(value)
            }
            metricValue.textSize = metricSizes[index] * d
            metricValue.color = colors[if (index == 0) Ui.C_PRIMARY else Ui.C_ON_SURFACE]
            canvas.drawText(value, cx - metricWidths[index] / 2, top + 38 * d, metricValue)
            columnLeft += columnWidth
        }
        // 三列只靠字号/色彩拉开层级，不再用竖线切割仪表盘。
        line.color = Ui.withAlpha(colors[Ui.C_OUTLINE], 44)
        canvas.drawLine(innerLeft + 12 * d, top + 45 * d, innerRight - 12 * d, top + 45 * d, line)
        val week = weekSeconds
        if (week.isEmpty()) return
        val chartLeft = chartLeft(d)
        val chartRight = chartRight(w, d)
        val chartBase = top + ReadingStatsGeometry.CHART_BASE * d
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
        val leftArrowX = chartLeft - ReadingStatsGeometry.ARROW_OUTSET * d
        val rightArrowX = chartRight + ReadingStatsGeometry.ARROW_OUTSET * d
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
                canvas, cx - barWidth / 2, chartBase - ReadingStatsGeometry.CHART_HEIGHT * d,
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
                val height = maxOf(3 * d, ReadingStatsGeometry.CHART_HEIGHT * d * seconds / maxValue)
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
            canvas.drawText(label, cx - dayLabel.measureText(label) / 2, top + ReadingStatsGeometry.DAY_LABEL_Y * d, dayLabel)
        }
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
        small.textSize = 10.5f * d
        small.color = if (selected != null) colors[Ui.C_PRIMARY] else colors[Ui.C_ON_SURFACE_VARIANT]
        val maxWidth = (chartRight - chartLeft - 28 * d).coerceAtLeast(0f)
        val shown = Ui.ellipsis(small, summary, maxWidth)
        canvas.drawText(
            shown, (chartLeft + chartRight) / 2f - small.measureText(shown) / 2f,
            Ui.baseline(small.ascent(), small.descent(), centerY), small,
        )
    }

    /** 周切换与书架共用同一套描边圆头 chevron 尺寸与方向。 */
    private fun drawWeekChevron(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        left: Boolean,
        color: Int,
        d: Float,
    ) {
        Ui.drawChevron(
            canvas, cx, cy,
            if (left) Ui.CHEVRON_LEFT else Ui.CHEVRON_RIGHT,
            color, 3.4f * d, 1.6f * d,
        )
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
        val y = base + ReadingStatsGeometry.SECTION_BASELINE * d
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
        val count = sectionBookCount
        val height = 19 * d
        val padH = 10 * d
        val right = w - rowPad - 8 * d
        val available = (right - headingX - section.measureText(heading) - 8 * d).coerceAtLeast(0f)
        small.textSize = 10f * d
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
    private fun fade(color: Int, factor: Float): Int {
        if (factor >= 0.999f) return color
        val alpha = (android.graphics.Color.alpha(color) * factor.coerceIn(0f, 1f)).toInt()
        return Ui.withAlpha(color, alpha)
    }
    private fun drawGroupOrBook(
        canvas: Canvas,
        colors: IntArray,
        d: Float,
        w: Float,
        entry: StatsEntry,
        y: Float,
    ) {
        val row = entry.row
        val height = entry.height
        val right = w - cardPad
        val left = cardPad
        val expanded = row.isGroup && row.key in expandedKeys
        val expandT = if (row.isGroup && expandAnimKey == row.key) {
            expandProgress.coerceIn(0f, 1f)
        } else if (expanded) {
            1f
        } else {
            0f
        }
        card.color = Ui.cardHighColor(context, colors)
        rect.set(left, y, right, y + height)
        UiCard.draw(
            context, canvas, rect, card, colors[Ui.C_OUTLINE], d,
            style = UiCard.Style.REGULAR,
            first = entry.first,
            last = entry.last,
            expandT = if (row.isGroup) expandT else null,
        )
        UiCard.contentBounds(rect, contentRect, d, UiCard.Style.REGULAR)

        val progress = entry.rowProgress ?: ""
        small.textSize = 10f * d
        small.color = colors[Ui.C_ON_PRIMARY_CONTAINER]
        val pillWidth = small.measureText(progress) + 12 * d
        val pillHeight = 18 * d
        val pillRight = contentRect.right
        val pillTop = y + 3 * d
        val titleCenter = pillTop + pillHeight / 2
        chip.color = colors[Ui.C_PRIMARY_CONTAINER]
        canvas.drawRoundRect(
            pillRight - pillWidth, pillTop, pillRight, pillTop + pillHeight,
            pillHeight / 2, pillHeight / 2, chip,
        )
        canvas.drawText(
            progress, pillRight - pillWidth + 6 * d,
            Ui.baseline(small.ascent(), small.descent(), titleCenter), small,
        )

        var contentLeft = contentRect.left
        if (row.isGroup) {
            val cx = contentLeft + 4 * d
            canvas.save()
            canvas.rotate(90f * expandT, cx, titleCenter)
            Ui.drawChevron(
                canvas, cx, titleCenter, Ui.CHEVRON_RIGHT,
                colors[Ui.C_ON_SURFACE_VARIANT], 3.4f * d, 1.6f * d,
            )
            canvas.restore()
            contentLeft += 12 * d
        }
        val nameWidth = pillRight - pillWidth - contentLeft - 8 * d
        item.textSize = 15f * d
        item.color = colors[Ui.C_ON_SURFACE]
        canvas.drawText(
            Ui.ellipsis(item, row.title, nameWidth), contentLeft,
            Ui.baseline(item.ascent(), item.descent(), titleCenter), item,
        )

        small.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val meta = entry.rowMeta ?: ""
        small.textSize = 10.5f * d
        canvas.drawText(
            Ui.ellipsis(small, meta, contentRect.right - contentLeft),
            contentLeft, y + 31 * d, small,
        )

        val track = Ui.withAlpha(colors[Ui.C_OUTLINE], Ui.OUTLINE_STRONG)
        Ui.drawProgressBar(
            context, canvas, contentLeft, contentRect.bottom - 5 * d,
            contentRect.right, contentRect.bottom,
            row.percent / 100f, track, colors[Ui.C_PRIMARY],
        )
    }
    private fun drawChild(canvas: Canvas, colors: IntArray, d: Float, w: Float, entry: StatsEntry, y: Float) {
        val child = entry.child ?: return
        val height = entry.height
        if (height <= 0.5f) return
        val reveal = if (expandAnimKey == entry.row.key) {
            expandProgress.coerceIn(0f, 1f)
        } else {
            1f
        }
        val left = rowPad
        val right = w - rowPad
        card.color = fade(Ui.cardLowColor(context, colors), reveal)
        rect.set(left, y, right, y + height)
        UiCard.draw(
            context, canvas, rect, card, colors[Ui.C_OUTLINE], d,
            style = UiCard.Style.CHILD,
            first = entry.first,
            last = entry.last,
            expandT = reveal,
            alphaFactor = reveal,
        )
        canvas.save()
        // 展开/收起过渡用矩形裁剪防溢出；完全展开后不再逐帧 clipPath。
        if (reveal < 0.999f) canvas.clipRect(rect)
        canvas.translate(0f, 6 * d * (1f - reveal))

        val centerY = y + height / 2f
        UiCard.contentBounds(rect, contentRect, d, UiCard.Style.CHILD)
        val contentLeft = contentRect.left
        val contentRight = contentRect.right
        small.textSize = 10.5f * d
        tiny.textSize = 10f * d
        val info = entry.childInfo ?: ""
        val infoWidth = tiny.measureText(info)
        tiny.color = fade(colors[Ui.C_ON_SURFACE_VARIANT], reveal)
        canvas.drawText(
            info, contentRight - infoWidth,
            Ui.baseline(tiny.ascent(), tiny.descent(), centerY), tiny,
        )
        small.color = fade(colors[Ui.C_ON_SURFACE], reveal)
        val nameWidth = contentRight - infoWidth - contentLeft - 8 * d
        if (nameWidth > 0f) {
            canvas.drawText(
                Ui.ellipsis(small, entry.childTitle ?: SeriesTitle.baseTitle(child.name), nameWidth),
                contentLeft,
                Ui.baseline(small.ascent(), small.descent(), centerY), small,
            )
        }
        canvas.restore()
    }
    private fun entryAt(screenY: Float): StatsEntry? {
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
        val d = Ui.unit(context)
        val top = viewportTop - scroll + ReadingStatsGeometry.CARD_TOP * d
        val bottom = top + ReadingStatsGeometry.CARD_HEIGHT * d
        return x >= cardPad && x <= width - cardPad && y >= top && y <= bottom
    }
    private fun handleDashboardTap(x: Float, y: Float): Boolean {
        if (width <= 0) return false
        val d = Ui.unit(context)
        val top = viewportTop - scroll + ReadingStatsGeometry.CARD_TOP * d
        val summaryY = top + SUMMARY_Y * d
        val chartLeft = chartLeft(d)
        val chartRight = chartRight(width.toFloat(), d)
        val leftArrowX = chartLeft - ReadingStatsGeometry.ARROW_OUTSET * d
        val rightArrowX = chartRight + ReadingStatsGeometry.ARROW_OUTSET * d
        // 热区只覆盖摘要行，垂直方向不再下探到柱图区域。
        if (abs(y - summaryY) <= ReadingStatsGeometry.ARROW_HIT * d) {
            if (abs(x - leftArrowX) <= ReadingStatsGeometry.ARROW_HIT * d) {
                model.shiftWeek(-1)
                Haptics.tick(context)
                return true
            }
            if (abs(x - rightArrowX) <= ReadingStatsGeometry.ARROW_HIT * d) {
                if (weekOffset < 0) {
                    model.shiftWeek(1)
                    Haptics.tick(context)
                }
                return true
            }
        }
        val chartTop = top + (ReadingStatsGeometry.CHART_BASE - ReadingStatsGeometry.CHART_HEIGHT) * d
        val chartBottom = top + (ReadingStatsGeometry.CHART_BASE + 4f) * d
        if (y >= chartTop && y <= chartBottom && x >= chartLeft && x <= chartRight) {
            val slot = (chartRight - chartLeft) / 7f
            val index = ((x - chartLeft) / slot).toInt().coerceIn(0, 6)
            model.selectDay(index)
            Haptics.tick(context)
            return true
        }
        return false
    }
    private fun chartLeft(d: Float): Float = cardPad + ReadingStatsGeometry.CHART_PAD * d
    private fun chartRight(w: Float, d: Float): Float = w - cardPad - ReadingStatsGeometry.CHART_PAD * d

    /**
     * 书籍卡片（单本、合集头与分卷）统一走双击窗口：单击延后到窗口结束再执行
     * （合集展开/收起，单本/分卷打开阅读），双击直接进入详细阅读记录。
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
    private fun performSingleTap(entry: StatsEntry) {
        val child = entry.child
        Haptics.tick(context)
        if (child != null) {
            host.openBookFrom(child.name, -1, 0) { host.setScreen(ReadingStatsView(host)) }
            return
        }
        if (entry.row.isGroup) {
            toggleGroup(entry.row.key)
            return
        }
        entry.row.books.firstOrNull()?.let { book ->
            host.openBookFrom(book.name, -1, 0) { host.setScreen(ReadingStatsView(host)) }
        }
    }
    private fun toggleGroup(key: String) {
        if (expandAnimator != null) return
        val wasExpanded = key in expandedKeys
        if (!M3eMotion.enabled()) {
            model.toggle(key)
            rebuild()
            invalidate()
            return
        }
        if (wasExpanded) {
            startExpandAnimation(key, 1f, 0f, collapse = true)
        } else {
            // 先写入 0 进度，避免 rows 更新首帧闪出完整分卷高度。
            expandAnimKey = key
            expandProgress = 0f
            model.toggle(key)
            startExpandAnimation(key, 0f, 1f, collapse = false)
        }
    }
    private fun startExpandAnimation(key: String, from: Float, to: Float, collapse: Boolean) {
        expandAnimator?.let { expandAnimator = null; it.cancel() }
        expandAnimKey = key
        expandProgress = from
        pendingCollapseKey = if (collapse) key else null
        if (!M3eMotion.enabled()) {
            finishExpandAnimation()
            return
        }
        val animator = ValueAnimator.ofFloat(from, to).apply {
            duration = M3eMotion.EXPAND_MS
            interpolator = M3eMotion.EMPHASIZED_INTERPOLATOR
            addUpdateListener {
                expandProgress = it.animatedValue as Float
                rowLayout.updateExpand(expandAnimKey, expandProgress)
                postInvalidateOnAnimation()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (expandAnimator !== animation) return
                    expandAnimator = null
                    finishExpandAnimation()
                }
            })
        }
        expandAnimator = animator
        animator.start()
    }
    private fun finishExpandAnimation() {
        val animator = expandAnimator
        expandAnimator = null
        animator?.cancel()
        val collapseKey = pendingCollapseKey
        pendingCollapseKey = null
        expandAnimKey = null
        expandProgress = 1f
        if (collapseKey != null) {
            model.toggle(collapseKey)
        } else {
            rowLayout.updateExpand(expandAnimKey, expandProgress)
        }
        rebuild()
        invalidate()
    }
    private fun cancelExpandAnimation() {
        val animator = expandAnimator
        expandAnimator = null
        animator?.cancel()
        expandAnimKey = null
        expandProgress = 1f
        pendingCollapseKey = null
        rowLayout.updateExpand(expandAnimKey, expandProgress)
    }
    private fun openRecord(entry: StatsEntry) {
        val child = entry.child
        if (child != null) {
            host.setScreen(ReadingRecordView(host, SeriesTitle.baseTitle(child.name), listOf(child.name)))
            return
        }
        val row = entry.row
        host.setScreen(ReadingRecordView(host, row.title, row.books.map { it.name }))
    }
    private fun entryKey(entry: StatsEntry): String =
        entry.child?.let { "c:${it.name}" } ?: "r:${entry.row.key}"
    private fun cancelPendingTap() {
        pendingTap?.let { tapHandler.removeCallbacks(it) }
        pendingTap = null
    }
    override fun onDetachedFromWindow() {
        cancelPendingTap()
        tapHandler.removeCallbacksAndMessages(null)
        cancelExpandAnimation()
        super.onDetachedFromWindow()
    }
    private fun scrollByAmount(amount: Float) {
        scroll = (scroll - amount).toInt().coerceIn(0, maxScroll())
        invalidate()
    }
    override fun tracksListFling() = true
    override fun listFlingScroll() = scroll.toFloat()
    override fun listFlingMaxScroll() = maxScroll()
    override fun setListFlingScroll(value: Int) {
        scroll = value.coerceIn(0, maxScroll())
    }

    private val crownScroll = CrownScrollAccelerator()

    override fun handleRotary(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_SCROLL) return false
        var value = event.getAxisValue(MotionEvent.AXIS_SCROLL)
        if (value == 0f) value = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (value == 0f || !value.isFinite()) return false
        scrollByAmount(Ui.dp(context, crownScroll.stepDp(host.settings.current.crownScrollDp(value), event.eventTime)))
        return true
    }
    override fun onBack(): Boolean {
        host.showLibrary()
        return true
    }
    private companion object {
        const val TITLE_CENTER = 25f
        const val SUMMARY_Y = 55f
        const val DOUBLE_TAP_MS = 300L
        val METRIC_LABELS = listOf("今日", "本周", "累计")
        val METRIC_WEIGHTS = floatArrayOf(0.30f, 0.43f, 0.27f)
    }
}
