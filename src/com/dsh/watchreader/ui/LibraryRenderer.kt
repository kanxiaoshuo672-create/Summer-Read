package com.dsh.watchreader.ui

import com.dsh.watchreader.Ui
import com.dsh.watchreader.data.ReadingDuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextPaint
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.repository.ShelfBook
import com.dsh.watchreader.ui.library.LibraryGeometry
import com.dsh.watchreader.ui.library.LibraryLayout
import com.dsh.watchreader.ui.library.ShelfMetrics
import com.dsh.watchreader.viewmodel.ShelfRow
import com.dsh.watchreader.viewmodel.title
import github.summer_moon.dsh.R

/**
 * 书架绘制：只读 RenderState 并画 Canvas，不修改 ViewModel、不做触摸判定。
 *
 * 三种行：普通书卡（98dp）、合集头（98dp，带展开箭头和卷数/已读）、展开后的
 * 分卷（54dp，紧凑、无按钮）。
 */
internal class LibraryRenderer(private val context: android.content.Context) {
    val rowHeight: Float = 98 * Ui.unit(context)
    val childHeight: Float = 54 * Ui.unit(context)
    val listTop: Float = 83 * Ui.unit(context)

    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.TITLE_FACE }
    private val item = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.TITLE_FACE }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val action = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val value = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.LABEL_FACE }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val accent = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arrow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pressPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arrowPath = Path()
    private val cardRect = RectF()
    private val pinRect = RectF()
    private val deleteRect = RectF()
    private val tabRects = Array(TABS.size) { RectF() }
    private val tabLabelWidths = FloatArray(TABS.size)
    private val tabLabels = Array(TABS.size) { if (it == 1) "搜索" else context.getString(TABS[it]) }

    var tabScroll: Float = 0f
        private set
    var tabMax: Float = 0f
        private set
    var tabLeft: Float = 0f
        private set
    var tabRight: Float = 0f
        private set

    /** 最近一帧绘制耗时；只供调试统计，不进入用户界面。 */
    var lastDrawMs: Long = 0L
        private set
    private var drawSamples = 0
    private var drawTotalMs = 0L
    private var drawMaxMs = 0L

    data class RenderState(
        val rows: List<ShelfRow>,
        val allCount: Int,
        val collectionCount: Int,
        val query: String,
        val totalSeconds: Int,
        val wordCounts: Map<String, Long>,
        val scroll: Int,
        val deleteArmed: String?,
        val listBottom: Float,
        val width: Int,
        val height: Int,
        val offsets: FloatArray,
        val expanded: Set<String>,
        val loading: Boolean = false,
        val loadFailed: Boolean = false,
        val pressedIndex: Int = -1,
    )

    fun setTabScroll(value: Float) {
        tabScroll = value.coerceIn(0f, tabMax)
    }

    fun tabIndexAt(x: Float, y: Float): Int = tabRects.indexOfFirst { it.contains(x, y) }

    fun actionBounds(
        index: Int,
        scroll: Int,
        listBottom: Float,
        width: Int,
        height: Int,
        offsets: FloatArray,
    ): LibraryLayout.ActionBounds? {
        if (index < 0 || index + 1 >= offsets.size) return null
        val d = Ui.unit(context)
        action.textSize = Ui.sp(context, 10.5f)
        action.typeface = Ui.LABEL_FACE
        val top = listTop - scroll + offsets[index]
        val rowHeight = offsets[index + 1] - offsets[index]
        return LibraryLayout.actionBounds(
            width = width,
            d = d,
            rowTop = top,
            rowHeight = rowHeight,
            textAscent = action.fontMetrics.top,
            textDescent = action.fontMetrics.bottom,
            deleteLabelWidth = action.measureText("确认删除"),
            insetAt = { bandTop, bandBottom ->
                LibraryGeometry.bandInset(width, height, listTop, listBottom, bandTop, bandBottom, d)
            },
        )
    }

    fun draw(canvas: Canvas, state: RenderState) {
        val started = System.nanoTime()
        val colors = Ui.palette(context)
        val d = Ui.unit(context)
        canvas.drawColor(colors[0])
        drawHeader(canvas, state, colors, d)
        canvas.save()
        canvas.clipRect(0f, listTop, state.width.toFloat(), state.listBottom)
        if (state.rows.isEmpty()) {
            drawEmpty(canvas, state, colors, d)
        } else {
            val visible = ShelfMetrics.visibleRange(
                state.offsets,
                state.scroll,
                listTop,
                state.listBottom,
            )
            for (index in visible) {
                val top = listTop - state.scroll + state.offsets[index]
                val height = state.offsets[index + 1] - state.offsets[index]
                val row = state.rows[index]
                when {
                    row.fold -> drawGroup(canvas, state, colors, d, row, index, top, height)
                    row.child -> row.book?.let { drawChild(canvas, state, colors, d, row, it, top, height) }
                    else -> row.book?.let { drawBook(canvas, state, colors, d, it, index, top, height) }
                }
                if (index == state.pressedIndex) drawPress(canvas, state, colors, d, row, index, top, height)
            }
        }
        canvas.restore()
        drawTabs(canvas, colors, d, state)
        Ui.drawScrollBlur(
            canvas, 0f, listTop, state.width.toFloat(), state.listBottom, colors[0],
            state.scroll.toFloat(), maxScroll(state).toFloat(), Ui.scrollBlurEdge(context),
        )
        recordDraw(started, state)
    }

    /** 每 120 帧汇总一次，避免逐帧日志拖慢绘制。 */
    private fun recordDraw(started: Long, state: RenderState) {
        val millis = (System.nanoTime() - started) / 1_000_000L
        lastDrawMs = millis
        drawSamples++
        drawTotalMs += millis
        drawMaxMs = maxOf(drawMaxMs, millis)
        if (drawSamples < DRAW_LOG_FRAMES) return
        AppLog.d(
            "ShelfPerf",
            "canvas_frames=$drawSamples draw_avg_ms=${drawTotalMs / drawSamples} " +
                "draw_max_ms=$drawMaxMs rows=${state.rows.size}",
        )
        drawSamples = 0
        drawTotalMs = 0L
        drawMaxMs = 0L
    }

    private fun drawHeader(canvas: Canvas, state: RenderState, colors: IntArray, d: Float) {
        title.color = colors[1]
        title.textSize = 19 * d
        small.textSize = 10.5f * d
        small.typeface = Ui.LABEL_FACE
        small.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val headingY = LibraryGeometry.baseline(title.ascent(), title.descent(), 19 * d)
        val summaryY = LibraryGeometry.baseline(small.ascent(), small.descent(), 38 * d)
        val left = maxOf(
            LibraryGeometry.contentInset(state.width, state.height, d),
            LibraryGeometry.roundInset(state.width, state.height, headingY + title.fontMetrics.top, 2 * d),
        )
        val summary = when {
            state.loading && state.allCount == 0 -> "正在加载书架…"
            state.loadFailed && state.allCount == 0 -> "书架加载失败"
            state.query.isEmpty() -> buildString {
                append(state.allCount).append(" 本")
                if (state.collectionCount > 0) append(" · ").append(state.collectionCount).append(" 合集")
                append(" · 累计 ").append(ReadingDuration.short(state.totalSeconds))
            }
            else -> "${state.rows.size}/${state.allCount} 本 · 搜索：${state.query}"
        }
        val summaryInset = maxOf(
            LibraryGeometry.contentInset(state.width, state.height, d),
            LibraryGeometry.roundInset(state.width, state.height, summaryY + small.fontMetrics.top, 2 * d),
        )
        val heading = Ui.ellipsis(title, context.getString(R.string.library), state.width - 2 * left)
        val shown = Ui.ellipsis(small, summary, state.width - 2 * summaryInset)
        canvas.drawText(heading, (state.width - title.measureText(heading)) / 2f, headingY, title)
        canvas.drawText(shown, (state.width - small.measureText(shown)) / 2f, summaryY, small)
    }

    private fun drawBook(
        canvas: Canvas,
        state: RenderState,
        colors: IntArray,
        d: Float,
        book: ShelfBook,
        index: Int,
        top: Float,
        height: Float,
    ) {
        val left = 8 * d
        val right = state.width - 8 * d
        val bottom = top + height
        card.color = colors[Ui.C_SURFACE_LOW]
        cardRect.set(left, top, right, bottom)
        Ui.drawSurface(context, canvas, cardRect, card, index == 0, index == state.rows.lastIndex)
        if (index < state.rows.lastIndex) {
            accent.color = Ui.withAlpha(colors[Ui.C_OUTLINE], Ui.OUTLINE_FAINT)
            canvas.drawRect(left + 16 * d, bottom - maxOf(1f, d * .5f), right - 16 * d, bottom, accent)
        }
        canvas.save()
        canvas.clipRect(left, top, right, bottom)
        val percent = book.progress.percent.coerceIn(0, 100)
        drawBookHeading(canvas, state, colors, d, top + 20 * d, book, percent)
        drawBookProgress(canvas, state, colors, d, book, percent, top + 47 * d, top + 52 * d)
        val bounds = actionBounds(index, state.scroll, state.listBottom, state.width, state.height, state.offsets)
        if (bounds != null) {
            pinRect.set(bounds.pinLeft, bounds.pinTop, bounds.pinRight, bounds.pinBottom)
            deleteRect.set(bounds.deleteLeft, bounds.deleteTop, bounds.deleteRight, bounds.deleteBottom)
            drawChip(canvas, colors, pinRect, if (book.pinned) "取消置顶" else "置顶", danger = false)
            val armed = book.name == state.deleteArmed
            drawChip(canvas, colors, deleteRect, if (armed) "确认删除" else "删除", armed)
        }
        canvas.restore()
    }

    /** 按下行叠一层低透明度主题色，与阅读菜单/开关的按压反馈保持同一种语言。 */
    private fun drawPress(
        canvas: Canvas,
        state: RenderState,
        colors: IntArray,
        d: Float,
        row: ShelfRow,
        index: Int,
        top: Float,
        height: Float,
    ) {
        pressPaint.color = Ui.withAlpha(colors[Ui.C_PRIMARY], 28)
        if (row.child) {
            val radius = Ui.innerCardRadius(context)
            canvas.drawRoundRect(
                16 * d, top + d, state.width - 16 * d, top + height - d,
                radius, radius, pressPaint,
            )
        } else {
            cardRect.set(8 * d, top, state.width - 8 * d, top + height)
            Ui.drawSurface(context, canvas, cardRect, pressPaint, index == 0, index == state.rows.lastIndex)
        }
    }

    /** 合集头：展开箭头、合集名、已读卷数、进度条，以及整组置顶/解散两个动作。 */
    private fun drawGroup(
        canvas: Canvas,
        state: RenderState,
        colors: IntArray,
        d: Float,
        row: ShelfRow,
        index: Int,
        top: Float,
        height: Float,
    ) {
        val left = 8 * d
        val right = state.width - 8 * d
        val bottom = top + height
        card.color = colors[Ui.C_SURFACE_HIGH]
        cardRect.set(left, top, right, bottom)
        Ui.drawSurface(context, canvas, cardRect, card, index == 0, index == state.rows.lastIndex)
        if (index < state.rows.lastIndex) {
            accent.color = Ui.withAlpha(colors[Ui.C_OUTLINE], Ui.OUTLINE_FAINT)
            canvas.drawRect(left + 16 * d, bottom - maxOf(1f, d * .5f), right - 16 * d, bottom, accent)
        }
        canvas.save()
        canvas.clipRect(left, top, right, bottom)

        val group = row.group
        val expanded = group.key in state.expanded
        val centerY = top + 20 * d
        val bandLeft = LibraryGeometry.bandInset(
            state.width, state.height, listTop, state.listBottom,
            centerY - 10 * d, centerY + 10 * d, d,
        )
        val bandRight = state.width - bandLeft
        drawChevron(canvas, bandLeft + 8 * d, centerY, expanded, colors[Ui.C_ON_SURFACE_VARIANT], d)
        val textLeft = bandLeft + 20 * d

        // M3E 的进度胶囊：primaryContainer 底 + onPrimaryContainer 字。
        value.textSize = 10f * d
        value.color = colors[Ui.C_ON_PRIMARY_CONTAINER]
        val progress = if (group.percent > 0) "${group.percent}%" else "未读"
        val progressWidth = value.measureText(progress)
        val pillHeight = 18 * d
        val pillRight = bandRight - 8 * d
        val pillLeft = pillRight - progressWidth - 10 * d
        chip.color = colors[Ui.C_PRIMARY_CONTAINER]
        canvas.drawRoundRect(
            pillLeft, centerY - pillHeight / 2f, pillRight, centerY + pillHeight / 2f,
            pillHeight / 2f, pillHeight / 2f, chip,
        )
        canvas.drawText(
            progress, pillLeft + 5 * d,
            LibraryGeometry.baseline(value.ascent(), value.descent(), centerY), value,
        )

        item.textSize = 15f * d
        item.typeface = Ui.TITLE_FACE
        item.color = colors[Ui.C_ON_SURFACE]
        val nameWidth = pillLeft - textLeft - 8 * d
        canvas.drawText(
            Ui.ellipsis(item, group.title, nameWidth), textLeft,
            LibraryGeometry.baseline(item.ascent(), item.descent(), centerY), item,
        )

        small.textSize = Ui.sp(context, 10.5f)
        small.typeface = Ui.BODY_FACE
        small.color = Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], 220)
        val kind = if (group.manual) "合集" else "自动合并"
        var totalWords = 0L
        var allKnown = group.books.isNotEmpty()
        for (book in group.books) {
            val count = state.wordCounts[book.name]
            if (count == null) {
                allKnown = false
                break
            }
            totalWords += count
        }
        val meta = buildString {
            append(kind).append(" · ").append(group.books.size).append(" 卷 · 已读 ")
                .append(group.readCount).append('/').append(group.books.size)
            if (allKnown) append(" · 共 ").append(Ui.wordCountLabel(totalWords))
        }
        val metaY = top + 46 * d
        val metaLeft = LibraryGeometry.bandInset(
            state.width, state.height, listTop, state.listBottom,
            metaY + small.ascent(), metaY + small.descent(), d,
        )
        canvas.drawText(Ui.ellipsis(small, meta, state.width - metaLeft - bandLeft - 8 * d), metaLeft, metaY, small)

        val barTop = top + 51 * d
        val barBottom = barTop + 4 * d
        val barLeft = LibraryGeometry.bandInset(
            state.width, state.height, listTop, state.listBottom, barTop, barBottom, d,
        )
        Ui.drawProgressBar(
            context, canvas, barLeft, barTop, state.width - barLeft, barBottom, group.percent / 100f,
            Ui.withAlpha(colors[Ui.C_OUTLINE], Ui.OUTLINE_DIVIDER), colors[Ui.C_PRIMARY],
        )

        val bounds = actionBounds(index, state.scroll, state.listBottom, state.width, state.height, state.offsets)
        if (bounds != null) {
            pinRect.set(bounds.pinLeft, bounds.pinTop, bounds.pinRight, bounds.pinBottom)
            deleteRect.set(bounds.deleteLeft, bounds.deleteTop, bounds.deleteRight, bounds.deleteBottom)
            drawChip(canvas, colors, pinRect, if (group.pinned) "取消置顶" else "置顶", danger = false)
            val label = if (group.manual) "移出合集" else "取消合并"
            drawChip(canvas, colors, deleteRect, label, danger = false)
        }
        canvas.restore()
    }

    /** 展开后的分卷：M3E 中圆角行 + 卷序号，点开阅读，长按进书籍详情。 */
    private fun drawChild(
        canvas: Canvas,
        state: RenderState,
        colors: IntArray,
        d: Float,
        row: ShelfRow,
        book: ShelfBook,
        top: Float,
        height: Float,
    ) {
        val left = 16 * d
        val right = state.width - 16 * d
        card.color = colors[Ui.C_SURFACE_LOW]
        cardRect.set(left, top + d, right, top + height - d)
        val radius = 12 * d
        canvas.drawRoundRect(cardRect, radius, radius, card)
        canvas.save()
        canvas.clipRect(cardRect)
        val centerY = top + height / 2f
        val volume = row.group.books.indexOfFirst { it.name == book.name } + 1
        value.textSize = 9.5f * d
        value.color = Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], 200)
        val indexLabel = String.format(java.util.Locale.ROOT, "%02d", volume)
        val indexWidth = value.measureText(indexLabel)
        canvas.drawText(
            indexLabel, left + 12 * d,
            LibraryGeometry.baseline(value.ascent(), value.descent(), centerY), value,
        )

        val percent = book.progress.percent.coerceIn(0, 100)
        value.textSize = 10.5f * d
        value.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val progress = if (percent == 0) "未读" else "$percent%"
        val progressWidth = value.measureText(progress)
        canvas.drawText(
            progress, right - 12 * d - progressWidth,
            LibraryGeometry.baseline(value.ascent(), value.descent(), centerY), value,
        )
        item.textSize = 13.2f * d
        item.typeface = Ui.TITLE_FACE
        item.color = colors[Ui.C_ON_SURFACE]
        val nameLeft = left + 12 * d + indexWidth + 10 * d
        val nameRight = right - 12 * d - progressWidth - 8 * d
        canvas.drawText(
            Ui.ellipsis(item, book.title, nameRight - nameLeft), nameLeft,
            LibraryGeometry.baseline(item.ascent(), item.descent(), centerY), item,
        )
        canvas.restore()
    }

    private fun drawBookProgress(
        canvas: Canvas,
        state: RenderState,
        colors: IntArray,
        d: Float,
        book: ShelfBook,
        percent: Int,
        chapterY: Float,
        barTop: Float,
    ) {
        val chapter = book.progress.title.takeIf { it.trim { ch -> ch <= ' ' }.isNotEmpty() }
            ?: if (percent > 0) "第 ${book.progress.chapter + 1} 章" else "尚未开始阅读"
        small.textSize = Ui.sp(context, 10f)
        small.typeface = Ui.BODY_FACE
        small.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val chapterLeft = LibraryGeometry.bandInset(
            state.width, state.height, listTop, state.listBottom,
            chapterY + small.ascent(), chapterY + small.descent(), d,
        )
        var chapterRight = state.width - chapterLeft
        state.wordCounts[book.name]?.let { count ->
            value.textSize = Ui.sp(context, 9f)
            value.color = Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], 190)
            val label = Ui.wordCountLabel(count)
            val labelWidth = value.measureText(label)
            canvas.drawText(label, chapterRight - labelWidth, chapterY, value)
            chapterRight -= labelWidth + 6 * d
        }
        canvas.drawText(Ui.ellipsis(small, chapter, chapterRight - chapterLeft), chapterLeft, chapterY, small)
        val barBottom = barTop + 4 * d
        val barLeft = LibraryGeometry.bandInset(
            state.width, state.height, listTop, state.listBottom, barTop, barBottom, d,
        )
        Ui.drawProgressBar(
            context, canvas, barLeft, barTop, state.width - barLeft, barBottom, percent / 100f,
            Ui.withAlpha(colors[Ui.C_OUTLINE], Ui.OUTLINE_DIVIDER), colors[Ui.C_PRIMARY],
        )
    }

    private fun drawBookHeading(
        canvas: Canvas,
        state: RenderState,
        colors: IntArray,
        d: Float,
        centerY: Float,
        book: ShelfBook,
        percent: Int,
    ) {
        val epub = book.name.endsWith(".epub", ignoreCase = true)
        val format = if (epub) "EPUB" else "TXT"
        item.textSize = 14.2f * d
        item.color = colors[Ui.C_ON_SURFACE]
        small.textSize = 8.5f * d
        small.typeface = Ui.LABEL_FACE
        value.textSize = 10.5f * d
        value.color = Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], 220)
        val half = maxOf(16 * d, (item.descent() - item.ascent()) / 2f)
        var left = LibraryGeometry.bandInset(
            state.width, state.height, listTop, state.listBottom, centerY - half, centerY + half, d,
        )
        var right = state.width - left
        val titleText = book.title
        val titleSpace = minOf(item.measureText(titleText), 4 * item.textSize)
        val progress = if (percent == 0) "未读" else "$percent%"
        val progressWidth = value.measureText(progress)
        val gap = 5 * d
        val tagWidth = 32 * d
        if (right - left >= titleSpace + tagWidth + gap) {
            chip.color = colors[if (epub) Ui.C_TERTIARY_CONTAINER else Ui.C_SECONDARY_CONTAINER]
            canvas.drawRoundRect(left, centerY - half, left + tagWidth, centerY + half, 10 * d, 10 * d, chip)
            small.color = colors[if (epub) Ui.C_ON_TERTIARY_CONTAINER else Ui.C_ON_SECONDARY_CONTAINER]
            canvas.drawText(
                format, left + (tagWidth - small.measureText(format)) / 2f,
                LibraryGeometry.baseline(small.ascent(), small.descent(), centerY), small,
            )
            left += tagWidth + gap
        }
        if (right - left >= titleSpace + progressWidth + gap) {
            canvas.drawText(
                progress, right - progressWidth,
                LibraryGeometry.baseline(value.ascent(), value.descent(), centerY), value,
            )
            right -= progressWidth + gap
        }
        canvas.drawText(
            Ui.ellipsis(item, titleText, right - left), left,
            LibraryGeometry.baseline(item.ascent(), item.descent(), centerY), item,
        )
    }

    private fun drawChevron(canvas: Canvas, cx: Float, cy: Float, expanded: Boolean, color: Int, d: Float) {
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

    private fun drawChip(canvas: Canvas, colors: IntArray, rect: RectF, label: String, danger: Boolean) {
        if (rect.isEmpty) return
        chip.color = colors[if (danger) Ui.C_ERROR else Ui.C_SECONDARY_CONTAINER]
        val radius = Ui.buttonRadius(context, rect.height())
        canvas.drawRoundRect(rect, radius, radius, chip)
        action.color = colors[if (danger) Ui.C_ON_ERROR else Ui.C_ON_SECONDARY_CONTAINER]
        canvas.drawText(
            label, rect.centerX() - action.measureText(label) / 2f,
            LibraryGeometry.baseline(action.ascent(), action.descent(), rect.centerY()), action,
        )
    }

    private fun drawEmpty(canvas: Canvas, state: RenderState, colors: IntArray, d: Float) {
        val cx = state.width / 2f
        val step = LibraryGeometry.emptyStep(d, listTop, state.listBottom)
        val filtered = state.query.isNotEmpty()
        small.color = colors[1]
        small.textSize = Ui.sp(context, 17f)
        val heading = when {
            state.loading -> "正在加载书架…"
            state.loadFailed -> "书架读取失败"
            filtered -> "没有匹配的书籍"
            else -> "书架还是空的"
        }
        canvas.drawText(heading, cx - small.measureText(heading) / 2f, listTop + 34 * step, small)
        small.textSize = Ui.sp(context, 10.5f)
        small.color = colors[2]
        val description = when {
            state.loading -> "正在读取本地书籍"
            state.loadFailed -> "点下方重试，已保留上次有效数据"
            filtered -> "点下方清除搜索"
            else -> "扫码传书，或从文件夹导入 .txt / .epub"
        }
        val shown = Ui.ellipsis(small, description, state.width - 32 * d)
        canvas.drawText(shown, cx - small.measureText(shown) / 2f, listTop + 54 * step, small)
    }

    private fun drawTabs(canvas: Canvas, colors: IntArray, d: Float, state: RenderState) {
        small.textSize = Ui.sp(context, 10.5f)
        small.typeface = Ui.LABEL_FACE
        for (index in tabLabelWidths.indices) {
            tabLabelWidths[index] = small.measureText(tabLabels[index])
        }
        val strip = LibraryLayout.tabStrip(
            width = state.width,
            d = d,
            leftInset = LibraryGeometry.contentInset(state.width, state.height, d),
            labelWidths = tabLabelWidths,
            scroll = tabScroll,
        )
        tabLeft = strip.left
        tabRight = strip.right
        tabMax = strip.maxScroll
        tabScroll = minOf(tabScroll, tabMax)
        canvas.save()
        canvas.clipRect(tabLeft, strip.top, tabRight, strip.top + strip.height)
        for (index in tabRects.indices) {
            val label = tabLabels[index]
            val rect = tabRects[index]
            val x = strip.x(index, tabScroll)
            rect.set(x, strip.top, x + strip.cell, strip.top + strip.height)
            val selected = index == 0
            chip.color = colors[if (selected) Ui.C_PRIMARY_CONTAINER else Ui.C_SURFACE_HIGH]
            val radius = Ui.tabRadius(context, strip.height)
            canvas.drawRoundRect(rect, radius, radius, chip)
            small.typeface = if (selected) Ui.LABEL_FACE else Ui.BODY_FACE
            small.color = colors[if (selected) Ui.C_ON_PRIMARY_CONTAINER else Ui.C_ON_SURFACE]
            canvas.drawText(
                label, rect.centerX() - small.measureText(label) / 2f,
                LibraryGeometry.baseline(small.ascent(), small.descent(), rect.centerY()), small,
            )
        }
        canvas.restore()
    }

    fun tabLabel(index: Int): String = if (index == 1) "搜索" else context.getString(TABS[index])

    private fun maxScroll(state: RenderState): Int =
        ShelfMetrics.maxScroll(state.offsets, listTop, state.listBottom, state.height)

    private companion object {
        const val DRAW_LOG_FRAMES = 120
        val TABS = intArrayOf(R.string.all_books, 0, R.string.bookmarks, R.string.statistics, R.string.settings, R.string.import_books)
    }
}
