package com.dsh.watchreader.ui

import com.dsh.watchreader.viewmodel.model
import com.dsh.watchreader.Screen
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.Ui
import com.dsh.watchreader.data.ReadingDuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.view.MotionEvent
import com.dsh.watchreader.viewmodel.ReadingRecordViewModel
import kotlin.math.abs
import kotlin.math.max

/**
 * 一本书 / 一个合集的全部阅读记录：时长柱状图、速度折线、每日明细和分卷列表。
 *
 * 从统计页双击书籍进入。视觉沿用 M3E：primaryContainer 主卡、surfaceHigh 图表卡、
 * 20dp 圆角、primary/secondary 角色色，不做纯文字堆叠。
 */
internal open class ReadingRecordView(
    host: ScreenHost,
    val recordTitle: String,
    val recordBooks: List<String>,
) : Screen(host) {
    private val model = screenModel {
        ReadingRecordViewModel(host.catalog, host.stats, recordTitle, recordBooks)
    }

    private val head = textPaint(Ui.T_TITLE, Ui.TITLE_FACE)
    private val heroTitle = textPaint(16.5f, Ui.TITLE_FACE)
    private val heroDuration = textPaint(21f, Ui.TITLE_FACE)
    private val heroMeta = textPaint(10f, Ui.BODY_FACE)
    private val metricLabel = textPaint(10f, Ui.LABEL_FACE)
    private val metricValue = textPaint(15f, Ui.TITLE_FACE)
    private val section = textPaint(11.5f, Ui.LABEL_FACE)
    private val hint = textPaint(10f, Ui.BODY_FACE)
    private val itemTitle = textPaint(12.5f, Ui.LABEL_FACE)
    private val itemText = textPaint(10.5f, Ui.BODY_FACE)
    private val itemSmall = textPaint(10f, Ui.BODY_FACE)
    private val tiny = textPaint(10f, Ui.BODY_FACE)
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val divider = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arrow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arrowPath = Path()
    private val barPath = Path()
    private val speedFillPath = Path()
    private val speedLinePath = Path()
    private val shiftedRect = RectF()

    private val hero = RectF()
    private val metrics = RectF()
    private val chart1 = RectF()
    private val chart2 = RectF()
    private val rowsCard = RectF()
    private val volumeHits = ArrayList<Pair<RectF, ReadingRecordViewModel.Volume>>()

    private var viewportTop = 0f
    private var viewportBottom = 0f
    private var section1Y = 0f
    private var section2Y = 0f
    private var section3Y = 0f
    private var volumeSectionY = 0f
    private var contentHeight = 0f
    private var scroll = 0
    private var downY = 0f
    private var dragged = false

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
        viewportTop = 36 * Ui.unit(context)
        viewportBottom = h - 7 * Ui.unit(context)
        rebuild()
    }

    private fun rebuild() {
        if (width <= 0) return
        val d = Ui.unit(context)
        val state = model.state.value
        val left = UiCard.screenSideInset(d)
        val right = width - left
        // 圆屏顶部标题下方留出呼吸间隙，禁止再对整屏 viewport 求 bandInset。
        var y = 2 * d
        val heroHeight = UiCard.Style.COMPACT_HERO.minHeight * d
        hero.set(left, y, right, y + heroHeight)
        y += heroHeight + 8 * d
        val metricsHeight = UiCard.cardHeight(56f, d, UiCard.Style.REGULAR)
        metrics.set(left, y, right, y + metricsHeight)
        y += metricsHeight + 8 * d

        section1Y = y + 11 * d
        y += 21 * d
        chart1.set(left, y, right, y + 86 * d)
        y += 94 * d

        section2Y = y + 11 * d
        y += 21 * d
        chart2.set(left, y, right, y + 86 * d)
        y += 94 * d

        section3Y = y + 11 * d
        y += 21 * d
        val rowCount = max(1, state.rows.size)
        val rowHeight = UiCard.Style.CHILD.minHeight * d
        rowsCard.set(left, y, right, y + rowCount * rowHeight)
        y += rowCount * rowHeight + 10 * d

        volumeHits.clear()
        if (state.group && state.volumes.isNotEmpty()) {
            volumeSectionY = y + 11 * d
            y += 21 * d
            for (volume in state.volumes) {
                val top = y
                val volumeHeight = UiCard.cardHeight(40f, d, UiCard.Style.CHILD)
                volumeHits += RectF(left, top, right, top + volumeHeight) to volume
                y += volumeHeight
            }
            y += 10 * d
        } else {
            volumeSectionY = -1f
        }
        contentHeight = y + 28 * d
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
        val d = Ui.unit(context)
        val w = width.toFloat()
        canvas.drawColor(background)

        head.color = colors[Ui.C_ON_SURFACE]
        val title = "阅读记录"
        canvas.drawText(
            title, (w - head.measureText(title)) / 2f,
            Ui.baseline(head.ascent(), head.descent(), 25 * d), head,
        )

        canvas.save()
        canvas.clipRect(0f, viewportTop, w, viewportBottom)
        val base = viewportTop - scroll
        drawHero(canvas, colors, d, base)
        drawMetrics(canvas, colors, d, base)
        drawSectionHeader(canvas, colors, d, base + section1Y, "近 7 天", "分钟")
        drawBars(canvas, colors, d, shift(chart1, base))
        drawSectionHeader(canvas, colors, d, base + section2Y, "估算阅读速度", "估算字 / 分钟")
        drawSpeed(canvas, colors, d, shift(chart2, base))
        val dayCount = model.state.value.rows.size
        drawSectionHeader(
            canvas, colors, d, base + section3Y, "每日明细",
            if (dayCount > 0) "共 $dayCount 天" else "暂无",
        )
        drawDailyRows(canvas, colors, d, base)
        if (volumeSectionY >= 0) {
            drawSectionHeader(canvas, colors, d, base + volumeSectionY, "分卷", "点开看单本")
            drawVolumes(canvas, colors, d, base)
        }
        canvas.restore()

        Ui.drawScrollBlur(
            canvas, 0f, viewportTop, w, viewportBottom, background,
            scroll.toFloat(), maxScroll().toFloat(), Ui.scrollBlurEdge(context),
        )
    }

    private fun shift(r: RectF, base: Float): RectF {
        shiftedRect.set(r.left, r.top + base, r.right, r.bottom + base)
        return shiftedRect
    }

    private fun drawHero(canvas: Canvas, colors: IntArray, d: Float, base: Float) {
        val state = model.state.value
        val r = shift(hero, base)
        card.color = colors[Ui.C_PRIMARY_CONTAINER]
        UiCard.draw(
            context, canvas, r, card, colors[Ui.C_OUTLINE], d,
            style = UiCard.Style.COMPACT_HERO,
        )

        val ringRadius = 21 * d
        val cx = r.right - 31 * d
        // 卡高跟随 COMPACT_HERO 最小高度时，内容按原 88dp 构图垂直居中。
        val y0 = r.top + (r.height() - 88 * d) / 2f
        val cy = y0 + 37 * d
        val textLeft = r.left + 14 * d
        val textRight = cx - ringRadius - 6 * d
        val textSpan = (textRight - textLeft).coerceAtLeast(1f)

        heroMeta.color = Ui.withAlpha(colors[Ui.C_ON_PRIMARY_CONTAINER], 200)
        val meta = if (state.group) {
            "${state.bookCount} 卷 · 已读 ${state.readCount} 本"
        } else {
            lastReadLabel(state.lastRead)
        }
        canvas.drawText(Ui.ellipsis(heroMeta, meta, textSpan), textLeft, y0 + 17 * d, heroMeta)

        heroTitle.color = colors[Ui.C_ON_PRIMARY_CONTAINER]
        heroTitle.textSize = Ui.sp(context, 16.5f)
        canvas.drawText(
            Ui.ellipsis(heroTitle, state.title, textSpan),
            textLeft, y0 + 35 * d, heroTitle,
        )

        heroDuration.color = colors[Ui.C_ON_PRIMARY_CONTAINER]
        val duration = ReadingDuration.short(state.totalSeconds)
        var durationSize = 21f
        heroDuration.textSize = Ui.sp(context, durationSize)
        while (durationSize > 12f && heroDuration.measureText(duration) > textSpan) {
            durationSize -= 0.5f
            heroDuration.textSize = Ui.sp(context, durationSize)
        }
        canvas.drawText(
            Ui.ellipsis(heroDuration, duration, textSpan),
            textLeft, y0 + 60 * d, heroDuration,
        )

        heroMeta.textSize = Ui.sp(context, 10f)
        heroMeta.color = Ui.withAlpha(colors[Ui.C_ON_PRIMARY_CONTAINER], 210)
        val speed = state.speed
        val detail = buildString {
            if (state.totalChars > 0) append("共读 ").append(Ui.wordCountLabel(state.totalChars))
            if (speed != null) {
                if (isNotEmpty()) append(" · ")
                append("平均 ").append(speed).append(" 估算字/分")
            } else if (state.missingWords) {
                if (isNotEmpty()) append(" · ")
                append("估算字数统计中")
            }
        }
        canvas.drawText(
            Ui.ellipsis(heroMeta, detail, textSpan),
            textLeft, y0 + 78 * d, heroMeta,
        )

        ring.strokeWidth = 4 * d
        ring.color = Ui.withAlpha(colors[Ui.C_ON_PRIMARY_CONTAINER], 50)
        canvas.drawCircle(cx, cy, ringRadius, ring)
        ring.color = colors[Ui.C_ON_PRIMARY_CONTAINER]
        val sweep = 360f * state.percent.coerceIn(0, 100) / 100f
        if (sweep >= 359.9f) {
            canvas.drawCircle(cx, cy, ringRadius, ring)
        } else if (sweep > 0f) {
            canvas.drawArc(
                cx - ringRadius, cy - ringRadius, cx + ringRadius, cy + ringRadius,
                -90f, sweep, false, ring,
            )
        }
        heroMeta.textSize = Ui.sp(context, 10f)
        heroMeta.color = colors[Ui.C_ON_PRIMARY_CONTAINER]
        val pct = "${state.percent}%"
        canvas.drawText(pct, cx - heroMeta.measureText(pct) / 2f, cy + 3 * d, heroMeta)
        heroMeta.textSize = Ui.sp(context, 10f)
        val read = if (state.group) "总进度" else "进度"
        canvas.drawText(read, cx - heroMeta.measureText(read) / 2f, cy + 15 * d, heroMeta)
    }

    private fun drawMetrics(canvas: Canvas, colors: IntArray, d: Float, base: Float) {
        val state = model.state.value
        val r = shift(metrics, base)
        card.color = colors[Ui.C_SURFACE_HIGH]
        UiCard.draw(context, canvas, r, card, colors[Ui.C_OUTLINE], d)
        val labels = arrayOf("今日", "本周", "速度")
        val values = arrayOf(
            ReadingDuration.short(state.todaySeconds),
            ReadingDuration.short(state.weekSeconds),
            state.speed?.toString() ?: "—",
        )
        val inner = 8 * d
        val column = ((r.width() - inner * 2) / 3f).coerceAtLeast(1f)
        val labelWidth = (column - 4 * d).coerceAtLeast(1f)
        val valueWidth = (column - 6 * d).coerceAtLeast(1f)
        for (index in labels.indices) {
            val cx = r.left + inner + column * (index + 0.5f)
            metricLabel.color = colors[Ui.C_ON_SURFACE_VARIANT]
            metricLabel.textSize = Ui.sp(context, 10f)
            val labelShown = Ui.ellipsis(metricLabel, labels[index], labelWidth)
            canvas.drawText(
                labelShown, cx - metricLabel.measureText(labelShown) / 2f,
                r.top + 18 * d, metricLabel,
            )

            var size = 15f
            metricValue.textSize = Ui.sp(context, size)
            while (size > 10f && metricValue.measureText(values[index]) > valueWidth) {
                size -= 0.5f
                metricValue.textSize = Ui.sp(context, size)
            }
            metricValue.color = if (index == 0) colors[Ui.C_PRIMARY] else colors[Ui.C_ON_SURFACE]
            val valueShown = Ui.ellipsis(metricValue, values[index], valueWidth)
            canvas.drawText(
                valueShown, cx - metricValue.measureText(valueShown) / 2f,
                r.top + 37 * d, metricValue,
            )
            if (index == 2) {
                metricLabel.color = colors[Ui.C_ON_SURFACE_VARIANT]
                metricLabel.textSize = Ui.sp(context, 10f)
                val unit = Ui.ellipsis(metricLabel, "估算字/分", labelWidth)
                canvas.drawText(
                    unit, cx - metricLabel.measureText(unit) / 2f,
                    r.top + 50 * d, metricLabel,
                )
            }
            if (index > 0) {
                divider.color = Ui.withAlpha(colors[Ui.C_OUTLINE], Ui.OUTLINE_DIVIDER)
                divider.strokeWidth = max(1f, d * 0.8f)
                val x = r.left + inner + column * index
                canvas.drawLine(x, r.top + 10 * d, x, r.bottom - 8 * d, divider)
            }
        }
    }

    private fun drawSectionHeader(canvas: Canvas, colors: IntArray, d: Float, baseline: Float, title: String, info: String) {
        section.color = Ui.sectionColor(context, colors)
        section.textSize = Ui.sp(context, 11.5f)
        hint.color = colors[Ui.C_ON_SURFACE_VARIANT]
        hint.textSize = Ui.sp(context, 10f)
        val left = UiCard.screenSideInset(d)
        val right = width - left
        val gap = 8 * d
        val span = (right - left).coerceAtLeast(1f)
        val infoShown = Ui.ellipsis(hint, info, (span * .45f).coerceAtLeast(1f))
        val infoWidth = hint.measureText(infoShown)
        val titleShown = Ui.ellipsis(section, title, (span - infoWidth - gap).coerceAtLeast(1f))
        canvas.drawText(titleShown, left, baseline, section)
        canvas.drawText(infoShown, right - infoWidth, baseline, hint)
    }

    private fun drawBars(canvas: Canvas, colors: IntArray, d: Float, r: RectF) {
        val days = model.state.value.chart
        card.color = colors[Ui.C_SURFACE_HIGH]
        UiCard.draw(context, canvas, r, card, colors[Ui.C_OUTLINE], d)
        if (days.isEmpty() || days.all { it.seconds == 0 }) {
            hint.color = colors[Ui.C_ON_SURFACE_VARIANT]
            hint.textSize = Ui.sp(context, 10f)
            val empty = "这 7 天还没有阅读"
            canvas.drawText(empty, r.centerX() - hint.measureText(empty) / 2f, r.centerY() + 3 * d, hint)
            return
        }
        val plotLeft = r.left + 14 * d
        val plotRight = r.right - 14 * d
        val plotTop = r.top + 16 * d
        val baseY = r.bottom - 17 * d
        var maxSeconds = 0
        var maxIndex = 0
        for (index in days.indices) {
            val seconds = days[index].seconds
            if (seconds > maxSeconds) {
                maxSeconds = seconds
                maxIndex = index
            }
        }
        val maxValue = maxSeconds.coerceAtLeast(1)
        val slot = (plotRight - plotLeft) / days.size
        val barWidth = minOf(11 * d, slot * 0.46f)
        for (index in days.indices) {
            val day = days[index]
            val cx = plotLeft + slot * (index + 0.5f)
            val today = index == days.lastIndex
            val highest = maxSeconds > 0 && index == maxIndex
            if (day.seconds > 0) {
                val height = max(3 * d, (baseY - plotTop) * day.seconds / maxValue)
                bar.color = when {
                    today -> colors[Ui.C_PRIMARY]
                    highest -> Ui.withAlpha(colors[Ui.C_PRIMARY], 190)
                    else -> Ui.withAlpha(colors[Ui.C_SECONDARY], 170)
                }
                drawTopBar(canvas, cx - barWidth / 2, baseY - height, cx + barWidth / 2, baseY, barWidth / 2)
                tiny.color = when {
                    today -> colors[Ui.C_PRIMARY]
                    highest -> Ui.withAlpha(colors[Ui.C_PRIMARY], 200)
                    else -> colors[Ui.C_ON_SURFACE_VARIANT]
                }
                tiny.textSize = Ui.sp(context, 10f)
                val minutes = (day.seconds / 60).coerceAtLeast(1).toString()
                canvas.drawText(minutes, cx - tiny.measureText(minutes) / 2f, baseY - height - 3 * d, tiny)
            }
            hint.color = when {
                today -> colors[Ui.C_PRIMARY]
                highest -> Ui.withAlpha(colors[Ui.C_PRIMARY], 190)
                else -> colors[Ui.C_ON_SURFACE_VARIANT]
            }
            hint.textSize = Ui.sp(context, 10f)
            val label = day.weekday.takeLast(1)
            canvas.drawText(label, cx - hint.measureText(label) / 2f, r.bottom - 5 * d, hint)
        }
        divider.color = Ui.withAlpha(colors[Ui.C_OUTLINE], Ui.OUTLINE_DIVIDER)
        divider.strokeWidth = max(1f, d * 0.8f)
        canvas.drawLine(plotLeft, baseY, plotRight, baseY, divider)
    }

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

    private fun drawSpeed(canvas: Canvas, colors: IntArray, d: Float, r: RectF) {
        val days = model.state.value.chart
        card.color = colors[Ui.C_SURFACE_HIGH]
        UiCard.draw(context, canvas, r, card, colors[Ui.C_OUTLINE], d)
        val peak = days.maxOfOrNull { it.speed ?: 0 } ?: 0
        if (peak <= 0) {
            hint.color = colors[Ui.C_ON_SURFACE_VARIANT]
            hint.textSize = Ui.sp(context, 10f)
            val empty = "读完并统计字数后显示估算速度"
            canvas.drawText(empty, r.centerX() - hint.measureText(empty) / 2f, r.centerY() + 3 * d, hint)
            return
        }
        val plotLeft = r.left + 14 * d
        val plotRight = r.right - 14 * d
        val plotTop = r.top + 16 * d
        val baseY = r.bottom - 17 * d
        val slot = (plotRight - plotLeft) / days.size
        val peakV = peak.coerceAtLeast(1)

        divider.color = Ui.withAlpha(colors[Ui.C_OUTLINE], Ui.OUTLINE_DIVIDER)
        divider.strokeWidth = max(1f, d * 0.8f)
        canvas.drawLine(plotLeft, baseY, plotRight, baseY, divider)
        val midY = (plotTop + baseY) / 2
        canvas.drawLine(plotLeft, midY, plotRight, midY, divider)

        fun x(index: Int) = plotLeft + slot * (index + 0.5f)
        fun y(value: Int) = baseY - (baseY - plotTop) * value / peakV.toFloat()

        speedFillPath.reset()
        speedLinePath.reset()
        var inRun = false
        var runLastX = 0f
        for (index in days.indices) {
            val day = days[index]
            val speed = day.speed
            if (speed != null && day.seconds > 0) {
                val px = x(index)
                val py = y(speed)
                if (!inRun) {
                    speedFillPath.moveTo(px, baseY)
                    speedLinePath.moveTo(px, py)
                    inRun = true
                } else {
                    speedLinePath.lineTo(px, py)
                }
                speedFillPath.lineTo(px, py)
                runLastX = px
            } else if (inRun) {
                speedFillPath.lineTo(runLastX, baseY)
                speedFillPath.close()
                inRun = false
            }
        }
        if (inRun) {
            speedFillPath.lineTo(runLastX, baseY)
            speedFillPath.close()
        }
        bar.shader = null
        bar.color = Ui.withAlpha(colors[Ui.C_PRIMARY], 36)
        canvas.drawPath(speedFillPath, bar)
        line.strokeWidth = 2 * d
        line.color = colors[Ui.C_PRIMARY]
        canvas.drawPath(speedLinePath, line)

        for (index in days.indices) {
            val day = days[index]
            val speed = day.speed ?: continue
            val isToday = index == days.lastIndex
            dot.color = if (isToday) colors[Ui.C_PRIMARY] else colors[Ui.C_SURFACE_HIGH]
            canvas.drawCircle(x(index), y(speed), if (isToday) 3f * d else 2.2f * d, dot)
            if (!isToday) {
                dot.style = Paint.Style.STROKE
                dot.strokeWidth = 1.6f * d
                dot.color = colors[Ui.C_PRIMARY]
                canvas.drawCircle(x(index), y(speed), 2.2f * d, dot)
                dot.style = Paint.Style.FILL
            }
            hint.color = colors[Ui.C_ON_SURFACE_VARIANT]
            hint.textSize = Ui.sp(context, 10f)
            val label = day.weekday.takeLast(1)
            canvas.drawText(label, x(index) - hint.measureText(label) / 2f, r.bottom - 5 * d, hint)
        }
        hint.color = colors[Ui.C_ON_SURFACE_VARIANT]
        hint.textSize = Ui.sp(context, 10f)
        val peakLabel = "峰值 $peak"
        canvas.drawText(peakLabel, r.right - 12 * d - hint.measureText(peakLabel), r.top + 12 * d, hint)
    }

    private fun drawDailyRows(canvas: Canvas, colors: IntArray, d: Float, base: Float) {
        val rows = model.state.value.rows
        if (rows.isEmpty()) {
            val r = shift(rowsCard, base)
            card.color = colors[Ui.C_SURFACE_HIGH]
            UiCard.draw(
                context, canvas, r, card, colors[Ui.C_OUTLINE], d,
                style = UiCard.Style.CHILD,
            )
            hint.color = colors[Ui.C_ON_SURFACE_VARIANT]
            hint.textSize = Ui.sp(context, 10f)
            val empty = "还没有每日阅读记录"
            canvas.drawText(empty, r.centerX() - hint.measureText(empty) / 2f, r.centerY() + 3 * d, hint)
            return
        }
        for (index in rows.indices) {
            val day = rows[index]
            val rowHeight = UiCard.Style.CHILD.minHeight * d
            val top = rowsCard.top + base + index * rowHeight
            if (top + rowHeight < viewportTop || top > viewportBottom) continue
            val r = shiftedRect
            r.set(rowsCard.left, top, rowsCard.right, top + rowHeight)
            card.color = colors[Ui.C_SURFACE_HIGH]
            UiCard.draw(
                context, canvas, r, card, colors[Ui.C_OUTLINE], d,
                style = UiCard.Style.CHILD,
                first = index == 0,
                last = index == rows.lastIndex,
            )

            val left = r.left + 12 * d
            val right = r.right - 12 * d
            itemText.color = colors[Ui.C_ON_SURFACE]
            itemText.textSize = Ui.sp(context, 10.5f)
            val date = "${day.shortDate} ${day.weekday}"
            canvas.drawText(Ui.ellipsis(itemText, date, right - left), left, r.top + 15 * d, itemText)

            itemSmall.color = colors[Ui.C_ON_SURFACE_VARIANT]
            itemSmall.textSize = Ui.sp(context, 10f)
            val minutes = ReadingDuration.short(day.seconds)
            val chars = if (day.chars > 0) " · ${Ui.wordCountLabel(day.chars)}" else ""
            canvas.drawText("$minutes$chars", left, r.top + 29 * d, itemSmall)

            val speed = day.speed
            itemText.textSize = Ui.sp(context, 10f)
            itemText.color = if (speed != null) colors[Ui.C_PRIMARY] else colors[Ui.C_ON_SURFACE_VARIANT]
            val label = if (speed != null) "$speed 估算字/分" else "— 估算字/分"
            canvas.drawText(label, right - itemText.measureText(label), r.top + 15 * d, itemText)

            if (index < rows.lastIndex) {
                divider.color = Ui.withAlpha(colors[Ui.C_OUTLINE], Ui.OUTLINE_DIVIDER)
                divider.strokeWidth = max(1f, d * 0.7f)
                canvas.drawLine(left, r.bottom, right, r.bottom, divider)
            }
        }
    }

    private fun drawVolumes(canvas: Canvas, colors: IntArray, d: Float, base: Float) {
        val volumes = model.state.value.volumes
        for (index in volumes.indices) {
            val volume = volumes[index]
            val r = shift(volumeHits[index].first, base)
            card.color = colors[Ui.C_SURFACE_HIGH]
            UiCard.draw(
                context, canvas, r, card, colors[Ui.C_OUTLINE], d,
                style = UiCard.Style.CHILD,
                first = index == 0,
                last = index == volumes.lastIndex,
            )
            val left = r.left + 12 * d
            val right = r.right - 12 * d
            itemTitle.color = colors[Ui.C_ON_SURFACE]
            itemTitle.textSize = Ui.sp(context, 12.5f)
            canvas.drawText(Ui.ellipsis(itemTitle, volume.title, right - left - 16 * d), left, r.top + 17 * d, itemTitle)
            itemSmall.color = colors[Ui.C_ON_SURFACE_VARIANT]
            itemSmall.textSize = Ui.sp(context, 10f)
            val speed = volume.speed?.toString() ?: "—"
            val meta = "${volume.percent}% · ${ReadingDuration.short(volume.seconds)} · $speed 估算字/分"
            canvas.drawText(Ui.ellipsis(itemSmall, meta, right - left - 16 * d), left, r.top + 31 * d, itemSmall)
            drawChevron(canvas, r.right - 13 * d, r.centerY(), colors[Ui.C_ON_SURFACE_VARIANT], d)
        }
    }

    private fun drawChevron(canvas: Canvas, cx: Float, cy: Float, color: Int, d: Float) {
        arrow.color = color
        arrow.style = Paint.Style.STROKE
        arrow.strokeWidth = 1.5f * d
        arrow.strokeCap = Paint.Cap.ROUND
        arrowPath.reset()
        arrowPath.moveTo(cx - 2 * d, cy - 4 * d)
        arrowPath.lineTo(cx + 2 * d, cy)
        arrowPath.lineTo(cx - 2 * d, cy + 4 * d)
        canvas.drawPath(arrowPath, arrow)
    }

    private fun lastReadLabel(ms: Long): String {
        if (ms <= 0) return "还没有阅读记录"
        return try {
            val date = java.time.Instant.ofEpochMilli(ms)
                .atZone(java.time.ZoneId.systemDefault()).toLocalDate()
            val today = java.time.LocalDate.now()
            when (date) {
                today -> "今天读过"
                today.minusDays(1) -> "昨天读过"
                else -> "${date.monthValue}-${date.dayOfMonth} 读过"
            }
        } catch (_: Exception) {
            "最近读过"
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = event.y
                dragged = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = event.y - downY
                if (!dragged && abs(dy) > 6 * Ui.unit(context)) dragged = true
                if (dragged) {
                    scrollByAmount(dy * host.settings.current.touchGain)
                    downY = event.y
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!dragged) handleTap(event.y)
                dragged = false
            }
            MotionEvent.ACTION_CANCEL -> dragged = false
        }
        return true
    }

    private fun handleTap(screenY: Float) {
        if (screenY < viewportTop || screenY > viewportBottom) return
        val contentY = screenY - viewportTop + scroll
        val volume = volumeHits.firstOrNull { contentY >= it.first.top && contentY < it.first.bottom }?.second
        if (volume != null) {
            Haptics.tick(context)
            host.setScreen(ReadingRecordView(host, volume.title, listOf(volume.name)))
        }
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
        host.setScreen(ReadingStatsView(host))
        return true
    }
}
