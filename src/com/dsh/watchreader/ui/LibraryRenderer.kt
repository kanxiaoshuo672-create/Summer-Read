package com.dsh.watchreader.ui

import com.dsh.watchreader.Ui
import com.dsh.watchreader.data.ReadingDuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.repository.ShelfBook
import com.dsh.watchreader.ui.library.LibraryGeometry
import com.dsh.watchreader.ui.library.LibraryLayout
import com.dsh.watchreader.ui.library.ShelfLayout
import com.dsh.watchreader.ui.library.ShelfMetrics
import com.dsh.watchreader.viewmodel.BookGroup
import com.dsh.watchreader.viewmodel.ShelfRow
import com.dsh.watchreader.viewmodel.title
import github.summer_moon.dsh.R

/**
 * 书架绘制：只读 RenderState 并画 Canvas，不修改 ViewModel、不做触摸判定。
 *
 * 三种行：普通书卡（72dp，长按进详情操作）、合集头（98dp，保留置顶/解散芯片）、
 * 展开后的分卷（48dp，紧凑、无按钮）。
 */
internal class LibraryRenderer(private val context: android.content.Context) {
    /** 独立书卡之间的留白；绘制时从槽位高度中扣掉。 */
    val cardGap: Float = 7 * Ui.unit(context)
    /** 展开后的合集头与分卷之间使用 M3E Grouped List 的紧凑缝隙。 */
    val groupGap: Float = Ui.cardGroupGap(context)
    /** 卡片本体高度（不含缝隙），布局时按行拼接不同缝隙。 */
    val bookCardHeight: Float = 72 * Ui.unit(context)
    val groupHeight: Float = 98 * Ui.unit(context)
    val childHeight: Float = 48 * Ui.unit(context)
    val bookHeight: Float = bookCardHeight + cardGap
    /** 键盘翻页仍按普通书卡步进。 */
    val rowHeight: Float = bookHeight
    val listTop: Float = 83 * Ui.unit(context)

    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.TITLE_FACE }
    private val item = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.TITLE_FACE }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val action = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val value = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Ui.LABEL_FACE
        tabularNumbers()
    }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pressPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardRect = RectF()
    private val pinRect = RectF()
    private val deleteRect = RectF()
    private val tabRects = Array(TABS.size) { RectF() }
    private val tabLabelWidths = FloatArray(TABS.size)
    private val tabLabels = Array(TABS.size) { if (it == 1) "搜索" else context.getString(TABS[it]) }
    private var tabLabelWidthsUnit = Float.NaN
    private var metaRows: List<ShelfRow>? = null
    private var metaCounts: Map<String, Long>? = null
    private val groupMeta = HashMap<String, String>()
    private val volumeLabels = Array(99) { String.format(java.util.Locale.ROOT, "%02d", it + 1) }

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
        val listBottom: Float,
        val width: Int,
        val height: Int,
        val offsets: FloatArray,
        val expanded: Set<String>,
        val loading: Boolean = false,
        val loadFailed: Boolean = false,
        val pressedIndex: Int = -1,
        val pressedX: Float = 0f,
        val pressedY: Float = 0f,
        val expandKey: String? = null,
        val expandProgress: Float = 1f,
        val pressScale: Float = 1f,
    )

    private fun TextPaint.tabularNumbers() {
        try {
            fontFeatureSettings = "tnum"
        } catch (_: Exception) {
            // 旧设备不支持字体特性时保持默认字形。
        }
    }

    fun setTabScroll(value: Float) {
        tabScroll = value.coerceIn(0f, tabMax)
    }

    fun tabIndexAt(x: Float, y: Float): Int = tabRects.indexOfFirst { it.contains(x, y) }

    fun gapAt(row: ShelfRow, expandKey: String?, expandProgress: Float): Float {
        if (expandKey != null && row.group.key == expandKey) {
            val progress = expandProgress.coerceIn(0f, 1f)
            return if (row.child) {
                (if (row.isLastChild) cardGap else groupGap) * progress
            } else {
                cardGap + (groupGap - cardGap) * progress
            }
        }
        return ShelfLayout.gapFor(row, cardGap, groupGap)
    }

    fun actionBounds(
        index: Int,
        scroll: Int,
        listBottom: Float,
        width: Int,
        height: Int,
        offsets: FloatArray,
        row: ShelfRow? = null,
        gapOverride: Float = Float.NaN,
        unit: Float = 0f,
    ): LibraryLayout.ActionBounds? {
        if (index < 0 || index + 1 >= offsets.size) return null
        val d = if (unit > 0f) unit else Ui.unit(context)
        action.textSize = 10.5f * d
        action.typeface = Ui.LABEL_FACE
        val top = listTop - scroll + offsets[index]
        // 触控行的可点击高度与绘制卡片一致，末尾缝隙不响应点击。
        val gap = when {
            !gapOverride.isNaN() -> gapOverride
            row != null -> ShelfLayout.gapFor(row, cardGap, groupGap)
            else -> cardGap
        }
        val rowHeight = maxOf(0f, offsets[index + 1] - offsets[index] - gap)
        return LibraryLayout.actionBounds(
            width = width,
            d = d,
            rowTop = top,
            rowHeight = rowHeight,
            textAscent = action.fontMetrics.top,
            textDescent = action.fontMetrics.bottom,
            deleteLabelWidth = maxOf(
                action.measureText("确认删除"),
                action.measureText("移出合集"),
                action.measureText("取消合并"),
            ),
            insetAt = { bandTop, bandBottom ->
                LibraryGeometry.bandInset(width, height, listTop, listBottom, bandTop, bandBottom, d)
            },
        )
    }

    fun draw(canvas: Canvas, state: RenderState) {
        val started = System.nanoTime()
        val colors = Ui.palette(context)
        val d = Ui.unit(context)
        if (state.rows !== metaRows || state.wordCounts !== metaCounts) {
            metaRows = state.rows
            metaCounts = state.wordCounts
            groupMeta.clear()
        }
        canvas.drawColor(colors[Ui.C_BG])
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
                canvas.save()
                if (index == state.pressedIndex && state.pressScale < 0.9999f) {
                    val gap = gapAt(row, state.expandKey, state.expandProgress)
                    val centerY = top + (height - gap) / 2f
                    canvas.scale(state.pressScale, state.pressScale, state.width / 2f, centerY)
                }
                when {
                    row.fold -> drawGroup(canvas, state, colors, d, row, index, top, height)
                    row.child -> row.book?.let { drawChild(canvas, state, colors, d, row, it, top, height) }
                    else -> row.book?.let { drawBook(canvas, state, colors, d, it, index, top, height) }
                }
                if (index == state.pressedIndex) drawPress(canvas, state, colors, d, row, index, top, height)
                canvas.restore()
            }
        }
        canvas.restore()
        drawTabs(canvas, colors, d, state)
        Ui.drawScrollBlur(
            canvas, 0f, listTop, state.width.toFloat(), state.listBottom, colors[Ui.C_BG],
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
        title.color = colors[Ui.C_ON_SURFACE]
        title.textSize = Ui.T_TITLE * d
        small.textSize = 10.5f * d
        small.typeface = Ui.LABEL_FACE
        small.color = colors[Ui.C_ON_SURFACE_VARIANT]
        // 与设置、统计页共用同一字号与视觉中心，切页时标题不再上下跳。
        val headingY = Ui.baseline(title.ascent(), title.descent(), 25 * d)
        val summaryY = Ui.baseline(small.ascent(), small.descent(), 44 * d)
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
        val left = 13 * d
        val right = state.width - 13 * d
        val bottom = top + height - cardGap
        card.color = Ui.cardLowColor(context, colors)
        cardRect.set(left, top, right, bottom)
        // 独立书卡始终使用外圆角，不再按组内 5dp 小圆角粘连。
        Ui.drawSurface(context, canvas, cardRect, card, first = true, last = true, d = d)
        Ui.drawSurfaceStroke(
            context, canvas, cardRect, colors[Ui.C_OUTLINE],
            first = true, last = true, d = d,
        )
        val percent = book.progress.percent.coerceIn(0, 100)
        // 72dp 节奏：顶部 14 留白 → 书名 → 8 间距 → 章节 → 10 间距 → 进度条 → 底部留白。
        drawBookHeading(canvas, state, colors, d, top + 22 * d, book, percent)
        drawBookProgress(canvas, state, colors, d, book, percent, top + 48 * d, top + 59 * d)
    }

    private fun fade(color: Int, factor: Float): Int {
        if (factor >= 0.999f) return color
        val alpha = (android.graphics.Color.alpha(color) * factor.coerceIn(0f, 1f)).toInt()
        return Ui.withAlpha(color, alpha)
    }

    /**
     * 按压反馈：普通书卡/分卷叠整卡浅色；合集头只高亮真正按下的芯片，
     * 不再因为按到芯片就让整张合集卡一起变色。
     */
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
        if (row.fold) {
            val bounds = actionBounds(
                index, state.scroll, state.listBottom, state.width, state.height, state.offsets, row,
                gapAt(row, state.expandKey, state.expandProgress), unit = d,
            ) ?: return
            val pressed = when {
                state.pressedX >= bounds.pinLeft && state.pressedX <= bounds.pinRight &&
                    state.pressedY >= bounds.pinTop && state.pressedY <= bounds.pinBottom -> pinRect
                state.pressedX >= bounds.deleteLeft && state.pressedX <= bounds.deleteRight &&
                    state.pressedY >= bounds.deleteTop && state.pressedY <= bounds.deleteBottom -> deleteRect
                else -> return
            }
            pressed.set(
                if (pressed === pinRect) bounds.pinLeft else bounds.deleteLeft,
                bounds.pinTop,
                if (pressed === pinRect) bounds.pinRight else bounds.deleteRight,
                bounds.pinBottom,
            )
            val radius = Ui.buttonRadius(context, pressed.height())
            canvas.drawRoundRect(pressed, radius, radius, pressPaint)
            return
        }
        val inset = 13 * d
        val gap = gapAt(row, state.expandKey, state.expandProgress)
        cardRect.set(inset, top, state.width - inset, top + height - gap)
        Ui.drawSurface(
            context, canvas, cardRect, pressPaint,
            first = !row.child, last = if (row.child) row.isLastChild else true, d = d,
        )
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
        val left = 13 * d
        val right = state.width - 13 * d
        val gap = gapAt(row, state.expandKey, state.expandProgress)
        val bottom = top + height - gap
        val group = row.group
        val expanded = group.key in state.expanded
        val expandT = if (state.expandKey == group.key) {
            state.expandProgress.coerceIn(0f, 1f)
        } else if (expanded) {
            1f
        } else {
            0f
        }
        val outer = Ui.R_CARD * d
        val inner = Ui.R_INNER * d
        val bottomRadius = M3eMotion.lerp(outer, inner, expandT)
        card.color = Ui.cardHighColor(context, colors)
        cardRect.set(left, top, right, bottom)
        Ui.drawSurfaceMorph(canvas, cardRect, card, outer, bottomRadius)
        Ui.drawSurfaceStrokeMorph(
            context, canvas, cardRect, colors[Ui.C_OUTLINE], outer, bottomRadius, d,
        )

        val centerY = top + 20 * d
        // 标题、元信息与进度条共用同一基准内缩，避免圆屏弧边产生台阶状错位。
        val bandLeft = LibraryGeometry.bandInset(
            state.width, state.height, listTop, state.listBottom,
            top + 14 * d, top + 58 * d, d,
        )
        val bandRight = state.width - bandLeft
        val arrowCx = bandLeft + 8 * d
        canvas.save()
        canvas.rotate(90f * expandT, arrowCx, centerY)
        Ui.drawChevron(
            canvas, arrowCx, centerY,
            Ui.CHEVRON_RIGHT,
            colors[Ui.C_ON_SURFACE_VARIANT], 3.4f * d, 1.6f * d,
        )
        canvas.restore()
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
            Ui.baseline(value.ascent(), value.descent(), centerY), value,
        )

        item.textSize = 15f * d
        item.typeface = Ui.TITLE_FACE
        item.color = colors[Ui.C_ON_SURFACE]
        val nameWidth = pillLeft - textLeft - 8 * d
        canvas.drawText(
            Ui.ellipsis(item, group.title, nameWidth), textLeft,
            Ui.baseline(item.ascent(), item.descent(), centerY), item,
        )

        small.textSize = 10.5f * d
        small.typeface = Ui.BODY_FACE
        small.color = Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], 220)
        val meta = groupMeta[group.key] ?: groupMetaText(state, group).also {
            groupMeta[group.key] = it
        }
        val metaY = top + 46 * d
        canvas.drawText(
            Ui.ellipsis(small, meta, state.width - bandLeft * 2 - 8 * d),
            bandLeft, metaY, small,
        )

        // 中英混排的 meta 与进度条之间留 8dp，避免压线。
        val barTop = top + 54 * d
        val barBottom = barTop + 4 * d
        val barLeft = bandLeft
        Ui.drawProgressBar(
            context, canvas, barLeft, barTop, state.width - barLeft, barBottom, group.percent / 100f,
            Ui.withAlpha(colors[Ui.C_OUTLINE], Ui.OUTLINE_STRONG), colors[Ui.C_PRIMARY],
        )

        val bounds = actionBounds(
            index, state.scroll, state.listBottom, state.width, state.height, state.offsets, row,
            gap, unit = d,
        )
        if (bounds != null) {
            pinRect.set(bounds.pinLeft, bounds.pinTop, bounds.pinRight, bounds.pinBottom)
            deleteRect.set(bounds.deleteLeft, bounds.deleteTop, bounds.deleteRight, bounds.deleteBottom)
            drawChip(canvas, colors, d, pinRect, if (group.pinned) "取消置顶" else "置顶", danger = false)
            val label = if (group.manual) "移出合集" else "取消合并"
            drawChip(canvas, colors, d, deleteRect, label, danger = false)
        }
    }

    /** 合集头元信息按行集合/字数缓存重建，动画帧不再遍历 group.books。 */
    private fun groupMetaText(state: RenderState, group: BookGroup): String {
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
        return buildString {
            append(kind).append(" · ").append(group.books.size).append(" 卷 · 已读 ")
                .append(group.readCount).append('/').append(group.books.size)
            if (allKnown) append(" · 共 ").append(Ui.wordCountLabel(totalWords))
        }
    }

    /** 展开后的分卷：与合集头连成一体的 M3E 行，卷序号改为柔和底标。 */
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
        val gap = gapAt(row, state.expandKey, state.expandProgress)
        val cardHeight = height - gap
        if (cardHeight <= 0.5f) return
        val reveal = if (state.expandKey == row.group.key) {
            state.expandProgress.coerceIn(0f, 1f)
        } else {
            1f
        }
        val left = 13 * d
        val right = state.width - 13 * d
        card.color = fade(Ui.cardLowColor(context, colors), reveal)
        cardRect.set(left, top, right, top + cardHeight)
        Ui.drawSurface(
            context, canvas, cardRect, card,
            first = false, last = row.isLastChild, d = d,
        )
        Ui.drawSurfaceStroke(
            context, canvas, cardRect, colors[Ui.C_OUTLINE],
            first = false, last = row.isLastChild,
            d = d, alpha = (Ui.OUTLINE_CARD * reveal).toInt(),
        )
        canvas.save()
        // 过渡态用廉价的矩形裁剪挡住溢出；完全展开后不再逐帧 clipPath。
        if (reveal < 0.999f) canvas.clipRect(cardRect)
        // 内容在展开进度中从下方 6dp 轻移到位，并随卡片一起淡入。
        canvas.translate(0f, 6 * d * (1f - reveal))

        val band = LibraryGeometry.bandInset(
            state.width, state.height, listTop, state.listBottom, top, top + cardHeight, d,
        )
        val contentLeft = maxOf(band, 13 * d) + 12 * d
        val contentRight = state.width - maxOf(band, 13 * d) - 12 * d
        val percent = book.progress.percent.coerceIn(0, 100)
        val volume = (if (row.childIndex >= 0) row.childIndex
            else row.group.books.indexOfFirst { it.name == book.name }) + 1
        val indexLabel = if (volume in 1..volumeLabels.size) {
            volumeLabels[volume - 1]
        } else {
            String.format(java.util.Locale.ROOT, "%02d", volume)
        }

        value.textSize = 9.5f * d
        val badgeHeight = 16 * d
        val badgeWidth = value.measureText(indexLabel) + 8 * d
        val badgeTop = top + 8 * d
        chip.color = Ui.withAlpha(
            colors[Ui.C_ON_SURFACE_VARIANT], (24 * reveal).toInt().coerceIn(0, 255),
        )
        canvas.drawRoundRect(
            contentLeft, badgeTop, contentLeft + badgeWidth, badgeTop + badgeHeight,
            5 * d, 5 * d, chip,
        )
        value.color = fade(
            Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], Ui.TEXT_SECONDARY_ALPHA), reveal,
        )
        canvas.drawText(
            indexLabel, contentLeft + 4 * d,
            Ui.baseline(value.ascent(), value.descent(), badgeTop + badgeHeight / 2f), value,
        )

        val nameTop = top + 17 * d
        val progress = when {
            percent <= 0 -> "未读"
            percent >= 100 -> "已读"
            else -> "$percent%"
        }
        value.textSize = 10f * d
        val progressColor = fade(when {
            percent <= 0 -> Ui.withAlpha(colors[Ui.C_ON_SURFACE_VARIANT], Ui.TEXT_SECONDARY_ALPHA)
            else -> colors[Ui.C_PRIMARY]
        }, reveal)
        value.color = progressColor
        val progressWidth = value.measureText(progress)
        canvas.drawText(
            progress, contentRight - progressWidth,
            Ui.baseline(value.ascent(), value.descent(), nameTop), value,
        )

        item.textSize = 13f * d
        item.typeface = Ui.TITLE_FACE
        // 未读次要色、在读正文色、已读柔和主色，阅读状态权重一眼可分。
        item.color = fade(when {
            percent <= 0 -> colors[Ui.C_ON_SURFACE_VARIANT]
            percent >= 100 -> Ui.withAlpha(colors[Ui.C_PRIMARY], 220)
            else -> colors[Ui.C_ON_SURFACE]
        }, reveal)
        val nameLeft = contentLeft + badgeWidth + 7 * d
        val nameRight = contentRight - progressWidth - 8 * d
        canvas.drawText(
            Ui.ellipsis(item, book.title, (nameRight - nameLeft).coerceAtLeast(1f)),
            nameLeft, Ui.baseline(item.ascent(), item.descent(), nameTop), item,
        )

        val barTop = top + 32 * d
        Ui.drawProgressBar(
            context, canvas, contentLeft, barTop, contentRight, barTop + 2.8f * d,
            if (percent <= 0) 0f else percent / 100f,
            fade(Ui.withAlpha(colors[Ui.C_OUTLINE], Ui.OUTLINE_STRONG), reveal),
            progressColor,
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
        small.textSize = 10f * d
        small.typeface = Ui.BODY_FACE
        small.color = colors[Ui.C_ON_SURFACE_VARIANT]
        val chapterLeft = LibraryGeometry.bandInset(
            state.width, state.height, listTop, state.listBottom,
            chapterY + small.ascent(), chapterY + small.descent(), d,
        )
        var chapterRight = state.width - chapterLeft
        state.wordCounts[book.name]?.let { count ->
            value.textSize = 10f * d
            value.color = Ui.withAlpha(
                colors[Ui.C_ON_SURFACE_VARIANT], Ui.TEXT_SECONDARY_ALPHA,
            )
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
            Ui.withAlpha(colors[Ui.C_OUTLINE], Ui.OUTLINE_STRONG), colors[Ui.C_PRIMARY],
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
        small.textSize = 9.8f * d
        small.typeface = Ui.LABEL_FACE
        value.textSize = 10.5f * d
        value.color = Ui.withAlpha(
            colors[Ui.C_ON_SURFACE_VARIANT], Ui.TEXT_SECONDARY_ALPHA,
        )
        val formatWidth = small.measureText(format)
        val tagWidth = formatWidth + 9 * d
        val half = 7.5f * d
        var left = LibraryGeometry.bandInset(
            state.width, state.height, listTop, state.listBottom, centerY - half, centerY + half, d,
        )
        var right = state.width - left
        val titleText = book.title
        val titleSpace = minOf(item.measureText(titleText), 4 * item.textSize)
        val progress = if (percent == 0) "未读" else "$percent%"
        val progressWidth = value.measureText(progress)
        val gap = 5 * d
        if (right - left >= titleSpace + tagWidth + gap) {
            // 轻量 Tonal Tag：EPUB 走 tertiary、TXT 走 secondary，与右侧进度胶囊
            // 的胶囊形状形成区分，同时不抢书名和阅读进度的焦点。
            val tagFill = if (epub) colors[Ui.C_TERTIARY_CONTAINER] else colors[Ui.C_SECONDARY_CONTAINER]
            val tagInk = if (epub) colors[Ui.C_ON_TERTIARY_CONTAINER] else colors[Ui.C_ON_SECONDARY_CONTAINER]
            chip.color = tagFill
            val tagTop = centerY - 8 * d
            val tagBottom = centerY + 8 * d
            val tagRadius = Ui.R_INNER * d
            canvas.drawRoundRect(left, tagTop, left + tagWidth, tagBottom, tagRadius, tagRadius, chip)
            small.color = tagInk
            canvas.drawText(
                format, left + 4.5f * d,
                Ui.baseline(small.ascent(), small.descent(), centerY), small,
            )
            left += tagWidth + gap
        }
        if (right - left >= titleSpace + progressWidth + gap) {
            canvas.drawText(
                progress, right - progressWidth,
                Ui.baseline(value.ascent(), value.descent(), centerY), value,
            )
            right -= progressWidth + gap
        }
        canvas.drawText(
            Ui.ellipsis(item, titleText, right - left), left,
            Ui.baseline(item.ascent(), item.descent(), centerY), item,
        )
    }

    private fun drawChip(
        canvas: Canvas,
        colors: IntArray,
        d: Float,
        rect: RectF,
        label: String,
        danger: Boolean,
    ) {
        if (rect.isEmpty) return
        chip.color = colors[if (danger) Ui.C_ERROR else Ui.C_SECONDARY_CONTAINER]
        val radius = Ui.buttonRadius(context, rect.height())
        canvas.drawRoundRect(rect, radius, radius, chip)
        action.color = colors[if (danger) Ui.C_ON_ERROR else Ui.C_ON_SECONDARY_CONTAINER]
        val shown = Ui.ellipsis(action, label, (rect.width() - 8 * d).coerceAtLeast(1f))
        canvas.drawText(
            shown, rect.centerX() - action.measureText(shown) / 2f,
            Ui.baseline(action.ascent(), action.descent(), rect.centerY()), action,
        )
    }

    private fun drawEmpty(canvas: Canvas, state: RenderState, colors: IntArray, d: Float) {
        val cx = state.width / 2f
        val step = LibraryGeometry.emptyStep(d, listTop, state.listBottom)
        val filtered = state.query.isNotEmpty()
        small.color = colors[Ui.C_ON_SURFACE]
        small.textSize = 17f * d
        val heading = when {
            state.loading -> "正在加载书架…"
            state.loadFailed -> "书架读取失败"
            filtered -> "没有匹配的书籍"
            else -> "书架还是空的"
        }
        canvas.drawText(heading, cx - small.measureText(heading) / 2f, listTop + 34 * step, small)
        small.textSize = 10.5f * d
        small.color = colors[Ui.C_ON_SURFACE_VARIANT]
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
        small.textSize = 10.5f * d
        if (tabLabelWidthsUnit != d) {
            small.typeface = Ui.LABEL_FACE
            for (index in tabLabelWidths.indices) {
                tabLabelWidths[index] = small.measureText(tabLabels[index])
            }
            tabLabelWidthsUnit = d
        }
        val strip = LibraryLayout.tabStrip(
            width = state.width,
            d = d,
            leftInset = LibraryGeometry.contentInset(state.width, state.height, d),
            labelWidths = tabLabelWidths,
            scroll = tabScroll,
            top = 54 * d,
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
            // 搜索态应高亮「搜索」Tab，而不是仍停在「全部」。
            val selected = if (state.query.isNotEmpty()) index == 1 else index == 0
            chip.color = if (selected) {
                colors[Ui.C_PRIMARY_CONTAINER]
            } else {
                Ui.withAlpha(colors[Ui.C_SURFACE_HIGH], 110)
            }
            val radius = Ui.tabRadius(context, strip.height)
            canvas.drawRoundRect(rect, radius, radius, chip)
            small.typeface = if (selected) Ui.LABEL_FACE else Ui.BODY_FACE
            small.color = colors[if (selected) Ui.C_ON_PRIMARY_CONTAINER else Ui.C_ON_SURFACE]
            canvas.drawText(
                label, rect.centerX() - small.measureText(label) / 2f,
                Ui.baseline(small.ascent(), small.descent(), rect.centerY()), small,
            )
        }
        canvas.restore()
        if (strip.maxScroll > 0.5f) {
            canvas.save()
            canvas.clipRect(tabLeft, strip.top, tabRight, strip.top + strip.height)
            Ui.drawHorizontalFade(
                canvas, tabLeft, strip.top, tabRight, strip.top + strip.height,
                colors[Ui.C_BG], tabScroll > 0.5f, tabScroll < strip.maxScroll - 0.5f, 18 * d,
            )
            canvas.restore()
        }
    }

    fun tabLabel(index: Int): String = if (index == 1) "搜索" else context.getString(TABS[index])

    private fun maxScroll(state: RenderState): Int =
        ShelfMetrics.maxScroll(state.offsets, listTop, state.listBottom, state.height)

    private companion object {
        const val DRAW_LOG_FRAMES = 120
        val TABS = intArrayOf(R.string.all_books, 0, R.string.bookmarks, R.string.statistics, R.string.settings, R.string.import_books)
    }
}
