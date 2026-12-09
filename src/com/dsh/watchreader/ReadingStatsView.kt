package com.dsh.watchreader

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.view.MotionEvent
import com.dsh.watchreader.viewmodel.ReadingStatsViewModel
import kotlin.math.abs

/** 阅读统计：今日、本周和累计时长，每日柱状图以及按书籍的阅读记录。 */
open class ReadingStatsView(activity: MainActivity) : Screen(activity) {
    private val model = screenModel { ReadingStatsViewModel(activity.repository.catalog, activity.repository.stats) }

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
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = Ui.unit(act) }
    private val scrim = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chevron = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * Ui.unit(act)
        strokeCap = Paint.Cap.ROUND
    }
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private val rows get() = model.state.value.rows
    private val weekSeconds get() = model.state.value.week
    private val todayIndex get() = model.state.value.todayIndex
    private val todaySeconds get() = model.state.value.today
    private val weekTotal get() = model.state.value.weekTotal
    private val totalSeconds get() = model.state.value.total
    private val cardPad = 36 * Ui.unit(act)
    private val rowPad = 34 * Ui.unit(act)
    private var viewportTop = 0f
    private var viewportBottom = 0f
    private var scroll = 0
    private var downY = 0f
    private var dragged = false

    private fun textPaint(size: Float, face: Typeface) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.sp(act, size)
        typeface = face
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        model.refresh()
        renderState(model.state) {
            scroll = scroll.coerceIn(0, maxScroll())
            invalidate()
        }
    }

    override fun onResume() = model.refresh()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val d = Ui.unit(act)
        viewportTop = 30 * d
        viewportBottom = h - 7 * d
        scroll = scroll.coerceIn(0, maxScroll())
    }

    private fun maxScroll(): Int {
        val visible = viewportBottom - viewportTop
        if (visible <= 0) return 0
        val d = Ui.unit(act)
        return ((ROWS_TOP + rows.size * ROW_HEIGHT + BOTTOM_PAD) * d - visible).toInt().coerceAtLeast(0)
    }

    override fun onDraw(canvas: Canvas) {
        val colors = Ui.palette(act)
        val background = colors[Ui.C_BG]
        canvas.drawColor(background)
        val d = Ui.unit(act)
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

        val transparent = background and 0x00FFFFFF
        if (scroll > 0) {
            val bottom = viewportTop + 16 * d
            scrim.shader = LinearGradient(0f, viewportTop, 0f, bottom, background, transparent, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, viewportTop, w, bottom, scrim)
        }
        val max = maxScroll()
        if (max > 10 * d && scroll < max - 1) {
            val top = viewportBottom - 20 * d
            scrim.shader = LinearGradient(0f, top, 0f, viewportBottom, transparent, background, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, top, w, viewportBottom, scrim)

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
        val radius = Ui.cardRadius(act)
        card.color = colors[Ui.C_SURFACE_HIGH]
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, card)
        canvas.save()
        canvas.clipRect(left, top, right, bottom)

        val innerLeft = left + 8 * d
        val innerRight = right - 8 * d
        val columnWidth = (innerRight - innerLeft) / 3
        val values = arrayOf(ReadingDuration.short(todaySeconds), ReadingDuration.short(weekTotal), ReadingDuration.short(totalSeconds))
        for ((index, label) in METRIC_LABELS.withIndex()) {
            val cx = innerLeft + columnWidth * (index + 0.5f)
            metricLabel.color = colors[Ui.C_ON_SURFACE_VARIANT]
            canvas.drawText(label, cx - metricLabel.measureText(label) / 2, top + 14 * d, metricLabel)

            val value = values[index]
            var size = if (index == 0) 20f else 14.5f
            metricValue.textSize = Ui.sp(act, size)
            while (size > 10 && metricValue.measureText(value) > columnWidth - 6 * d) {
                size -= 0.5f
                metricValue.textSize = Ui.sp(act, size)
            }
            metricValue.color = colors[if (index == 0) Ui.C_PRIMARY else Ui.C_ON_SURFACE]
            canvas.drawText(value, cx - metricValue.measureText(value) / 2, top + 38 * d, metricValue)

            if (index < METRIC_LABELS.lastIndex) {
                line.color = colors[Ui.C_OUTLINE]
                line.alpha = 70
                val x = innerLeft + columnWidth * (index + 1)
                canvas.drawLine(x, top + 10 * d, x, top + 40 * d, line)
            }
        }
        line.color = colors[Ui.C_OUTLINE]
        line.alpha = 60
        canvas.drawLine(innerLeft + 12 * d, top + 44 * d, innerRight - 12 * d, top + 44 * d, line)

        val chartLeft = innerLeft + 14 * d
        val chartRight = innerRight - 14 * d
        val barBase = top + 63 * d
        val max = (weekSeconds.maxOrNull() ?: 0).coerceAtLeast(1)
        val slot = (chartRight - chartLeft) / weekSeconds.size
        val barWidth = minOf(11 * d, slot * 0.55f)
        for ((index, seconds) in weekSeconds.withIndex()) {
            val cx = chartLeft + slot * (index + 0.5f)
            val today = index == todayIndex
            if (seconds > 0) {
                val height = maxOf(2 * d, 16 * d * seconds / max)
                bar.color = colors[if (today) Ui.C_PRIMARY else Ui.C_SECONDARY]
                bar.alpha = if (today) 255 else 95
                rect.set(cx - barWidth / 2, barBase - height, cx + barWidth / 2, barBase)
                canvas.drawRoundRect(rect, 2 * d, 2 * d, bar)
            }
            dayLabel.color = colors[if (today) Ui.C_PRIMARY else Ui.C_ON_SURFACE_VARIANT]
            dayLabel.typeface = if (today) Ui.LABEL_FACE else Ui.BODY_FACE
            val label = ReadingDays.weekLabel(index)
            canvas.drawText(label, cx - dayLabel.measureText(label) / 2, top + 77 * d, dayLabel)
        }
        canvas.restore()
    }

    private fun drawSection(canvas: Canvas, colors: IntArray, d: Float, w: Float, base: Float) {
        val y = base + SECTION_BASELINE * d
        val heading = "按书籍"
        section.color = Ui.sectionColor(act, colors)
        canvas.drawText(heading, rowPad + 8 * d, y, section)
        val read = rows.count { it.seconds > 0 }
        val info = "共 ${rows.size} 本 · 已读 $read 本"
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
        val rowHeight = ROW_HEIGHT * d
        val radius = Ui.cardRadius(act)
        for ((index, row) in rows.withIndex()) {
            val y = base + ROWS_TOP * d + index * rowHeight
            if (y + rowHeight < viewportTop || y + 31 * d > viewportBottom - 2 * d) continue
            card.color = Ui.cardHighColor(act, colors)
            canvas.drawRoundRect(rowPad, y + d, w - rowPad, y + rowHeight - 2 * d, radius, radius, card)
            canvas.save()
            canvas.clipRect(rowPad, y + d, w - rowPad, y + rowHeight - 2 * d)

            val progress = if (row.progress.percent > 0) "${row.progress.percent}%" else "未读"
            small.color = colors[Ui.C_ON_PRIMARY_CONTAINER]
            val pillWidth = small.measureText(progress) + 10 * d
            val pillHeight = 16 * d
            val pillRight = w - rowPad - 10 * d
            val pillTop = y + 7 * d
            chip.color = colors[Ui.C_PRIMARY_CONTAINER]
            canvas.drawRoundRect(pillRight - pillWidth, pillTop, pillRight, pillTop + pillHeight, pillHeight / 2, pillHeight / 2, chip)
            canvas.drawText(progress, pillRight - pillWidth + 5 * d, pillTop + pillHeight * 0.7f, small)

            val contentLeft = rowPad + 14 * d
            val nameWidth = pillRight - pillWidth - contentLeft - 8 * d
            item.color = colors[Ui.C_ON_SURFACE]
            canvas.drawText(Ui.ellipsis(item, row.name, nameWidth), contentLeft, y + 17 * d, item)
            small.color = colors[Ui.C_ON_SURFACE_VARIANT]
            small.textSize = Ui.sp(act, 10f)
            canvas.drawText(ReadingDuration.duration(row.seconds), contentLeft, y + 32 * d, small)

            val track = Ui.withAlpha(colors[Ui.C_OUTLINE], 70)
            Ui.drawProgressBar(act, canvas, contentLeft, y + 36 * d, w - contentLeft, y + 41 * d, row.progress.percent / 100f, track, colors[Ui.C_PRIMARY])
            small.textSize = Ui.sp(act, 10.5f)
            canvas.restore()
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
                if (!dragged && abs(dy) > 6 * Ui.unit(act)) dragged = true
                if (dragged) {
                    scrollByAmount(dy * act.settings.current.touchGain)
                    downY = event.y
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragged = false
        }
        return true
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
        scrollByAmount(Ui.dp(act, act.settings.current.crownScrollDp(value)))
        return true
    }

    override fun onBack(): Boolean {
        act.showLibrary()
        return true
    }

    private companion object {
        const val CARD_TOP = 2f
        const val CARD_HEIGHT = 80f
        const val SECTION_BASELINE = 94f
        const val ROWS_TOP = 104f
        const val ROW_HEIGHT = 44f
        const val BOTTOM_PAD = 26f
        val METRIC_LABELS = listOf("今日", "本周", "累计")
    }
}
